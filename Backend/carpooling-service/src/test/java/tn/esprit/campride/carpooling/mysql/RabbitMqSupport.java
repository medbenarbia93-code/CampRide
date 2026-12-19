package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A disposable RabbitMQ (same image as docker-compose.yml) plus a plain, test-side AMQP client used to declare the
 * consumer queues of the tests, read what the broker actually delivered and inspect the broker through its management
 * API. The broker's AMQP and management ports are bound to fixed host ports chosen at start-up, so the broker can
 * really be stopped and started again (a restart would otherwise remap the ports). Everything here is test code; the
 * application under test never sees it and talks to the broker through its own production RabbitTemplate.
 */
final class RabbitMqSupport implements AutoCloseable {

    static final String IMAGE = "rabbitmq:3.13-management"; // docker-compose.yml
    static final ObjectMapper JSON = new ObjectMapper();

    final RabbitMQContainer container;
    final String host;
    final int amqpPort = freePort();
    final int managementPort = freePort();

    private final CachingConnectionFactory clientFactory;
    final RabbitAdmin admin;
    final RabbitTemplate client;
    private final List<String> queues = new ArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    RabbitMqSupport() {
        container = new RabbitMQContainer(DockerImageName.parse(IMAGE))
                .withExposedPorts(5672, 15672)
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindPort(amqpPort), new ExposedPort(5672)),
                        new PortBinding(Ports.Binding.bindPort(managementPort), new ExposedPort(15672))));
        container.start(); // removed by Testcontainers' reaper when the JVM exits, whatever happens
        host = container.getHost();
        clientFactory = new CachingConnectionFactory(host, amqpPort);
        admin = new RabbitAdmin(clientFactory);
        client = new RabbitTemplate(clientFactory);
    }

    private static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- consumer queues

    /** A temporary, non-durable queue bound to the production exchange with the given routing keys. */
    Queue consumerQueue(String exchange, String... routingKeys) {
        Queue q = new Queue("it-consumer-" + UUID.randomUUID(), false, false, false);
        admin.declareQueue(q);
        queues.add(q.getName());
        for (String rk : routingKeys) {
            bind(q, exchange, rk);
        }
        return q;
    }

    void bind(Queue q, String exchange, String routingKey) {
        Binding b = BindingBuilder.bind(q).to(new TopicExchange(exchange, true, false)).with(routingKey);
        admin.declareBinding(b);
    }

    /** Re-declares a queue the broker lost (non-durable queues do not survive a broker restart). */
    void redeclare(Queue q, String exchange, String... routingKeys) {
        admin.declareQueue(q);
        for (String rk : routingKeys) {
            bind(q, exchange, rk);
        }
    }

    void deleteQueues() {
        for (String q : queues) {
            try {
                admin.deleteQueue(q);
            } catch (RuntimeException ignored) {
                // the broker may be down or the queue gone: nothing left to clean
            }
        }
        queues.clear();
    }

    /** Waits (bounded by the broker, not by a sleep) for one message; null after the timeout. */
    Message receive(Queue q, Duration timeout) {
        return client.receive(q.getName(), timeout.toMillis());
    }

    /** Ready messages in a queue, as the broker reports them right now (a passive declare, exact). */
    int depth(Queue q) {
        var info = admin.getQueueInfo(q.getName());
        return info == null ? -1 : info.getMessageCount();
    }

    // ---------------------------------------------------------------- acknowledgements, connections (rabbitmqctl)

    record QueueState(int ready, int unacknowledged, int consumers) {
    }

    /** Live counts from the broker itself (the management API's statistics lag by several seconds). */
    QueueState queueState(String queue) {
        String out = rabbitmqctl("-q", "list_queues", "name", "messages_ready", "messages_unacknowledged",
                "consumers", "--no-table-headers");
        for (String line : out.split("\\R")) {
            String[] cols = line.trim().split("\\s+");
            if (cols.length == 4 && cols[0].equals(queue)) {
                return new QueueState(Integer.parseInt(cols[1]), Integer.parseInt(cols[2]), Integer.parseInt(cols[3]));
            }
        }
        throw new IllegalStateException("queue not listed: " + queue + " in " + out);
    }

    /** The broker force-closes every client connection, so unacknowledged deliveries are requeued. */
    void closeAllConnections() {
        rabbitmqctl("close_all_connections", "closed by integration test");
    }

    private String rabbitmqctl(String... args) {
        List<String> command = new ArrayList<>(List.of("rabbitmqctl"));
        command.addAll(List.of(args));
        try {
            var result = container.execInContainer(command.toArray(new String[0]));
            assertThat(result.getExitCode()).as(command + " : " + result.getStderr()).isZero();
            return result.getStdout();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- management API

    /** GET on the management API with the throw-away broker's default account; null on 404. */
    JsonNode management(String path) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + host + ":" + managementPort + path))
                    .header("Authorization", "Basic " + Base64.getEncoder()
                            .encodeToString("guest:guest".getBytes(StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return null;
            }
            assertThat(response.statusCode()).as("management API " + path).isEqualTo(200);
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Polls the management API until the path exists (or no longer exists), at most {@code seconds}. */
    JsonNode awaitManagement(String path, boolean exists, int seconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        JsonNode node;
        do {
            node = management(path);
            if ((node != null) == exists) {
                return node;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
        } while (System.nanoTime() < deadline);
        assertThat(node != null).as("management " + path + " exists").isEqualTo(exists);
        return node;
    }

    // ---------------------------------------------------------------- real broker outage

    /** Really stops the broker process (docker stop) and waits until nothing accepts connections any more. */
    void stopBroker() {
        container.getDockerClient().stopContainerCmd(container.getContainerId()).withTimeout(10).exec();
        awaitReachable(false, 60);
    }

    /** Starts the same container again (same ports, same disk: durable entities survive) and waits for AMQP. */
    void startBroker() {
        container.getDockerClient().startContainerCmd(container.getContainerId()).exec();
        awaitReachable(true, 120);
        clientFactory.resetConnection(); // the test client's own connection died with the broker
    }

    boolean reachable() {
        com.rabbitmq.client.ConnectionFactory f = new com.rabbitmq.client.ConnectionFactory();
        f.setHost(host);
        f.setPort(amqpPort);
        f.setConnectionTimeout(2000);
        f.setHandshakeTimeout(2000);
        try (com.rabbitmq.client.Connection c = f.newConnection()) {
            return c.isOpen();
        } catch (Exception e) {
            return false;
        }
    }

    private void awaitReachable(boolean expected, int seconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (reachable() == expected) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
        }
        assertThat(reachable()).as("broker reachable").isEqualTo(expected);
    }

    @Override
    public void close() {
        try {
            deleteQueues();
        } finally {
            try {
                clientFactory.destroy();
            } finally {
                container.stop();
            }
        }
    }
}
