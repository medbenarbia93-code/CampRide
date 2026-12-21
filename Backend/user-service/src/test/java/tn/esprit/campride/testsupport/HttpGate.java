package tn.esprit.campride.testsupport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

/**
 * A relay in front of the disposable Keycloak that lets a test stop a client at a chosen request, change the world, and
 * let it go on: deterministic, no sleeping. It speaks just enough HTTP/1.1 (one request per connection), copies the Host
 * header untouched so that Keycloak computes its issuer from the relay's own address, and records every request.
 */
public final class HttpGate implements AutoCloseable {

    private final ServerSocket server;
    private final String upstreamHost;
    private final int upstreamPort;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "http-gate");
        thread.setDaemon(true);
        return thread;
    });
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile BiConsumer<String, String> before = (method, path) -> { };
    private volatile java.util.function.BiPredicate<String, String> dropAnswer = (method, path) -> false;

    public HttpGate(String upstreamHost, int upstreamPort) throws IOException {
        this.upstreamHost = upstreamHost;
        this.upstreamPort = upstreamPort;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        executor.execute(this::accept);
    }

    public int port() {
        return server.getLocalPort();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    public List<String> requests() {
        return List.copyOf(requests);
    }

    /** Called with the method and the path of each request, before it is forwarded; it may block. */
    public void before(BiConsumer<String, String> hook) {
        this.before = hook;
    }

    /**
     * For the requests it accepts, the relay forwards the request, lets Keycloak act, and then closes the connection
     * without relaying the answer: the client cannot know whether its request had any effect.
     */
    public void dropAnswerWhen(java.util.function.BiPredicate<String, String> predicate) {
        this.dropAnswer = predicate;
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                executor.execute(() -> serve(client));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket client) {
        try (client; Socket upstream = new Socket(upstreamHost, upstreamPort)) {
            InputStream in = client.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int matched = 0;
            while (matched < 4) {
                int b = in.read();
                if (b < 0) {
                    return;
                }
                head.write(b);
                matched = (b == '\r' && (matched == 0 || matched == 2)) ? matched + 1
                        : (b == '\n' && (matched == 1 || matched == 3)) ? matched + 1 : (b == '\r' ? 1 : 0);
            }
            String[] lines = head.toString(StandardCharsets.ISO_8859_1).split("\r\n");
            String[] requestLine = lines[0].split(" ");
            int length = 0;
            List<String> forwarded = new ArrayList<>();
            forwarded.add(lines[0]);
            for (int i = 1; i < lines.length; i++) {
                String lower = lines[i].toLowerCase();
                if (lower.startsWith("content-length:")) {
                    length = Integer.parseInt(lines[i].substring(15).trim());
                }
                if (lower.isEmpty() || lower.startsWith("connection:") || lower.startsWith("upgrade:")
                        || lower.startsWith("http2-settings:") || lower.startsWith("keep-alive:")) {
                    continue;
                }
                forwarded.add(lines[i]);
            }
            forwarded.add("Connection: close");
            byte[] body = in.readNBytes(length);
            requests.add(requestLine[0] + " " + requestLine[1]);
            before.accept(requestLine[0], requestLine[1]);

            OutputStream toUpstream = upstream.getOutputStream();
            toUpstream.write((String.join("\r\n", forwarded) + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            toUpstream.write(body);
            toUpstream.flush();
            if (dropAnswer.test(requestLine[0], requestLine[1])) {
                upstream.getInputStream().readAllBytes(); // Keycloak has answered; nobody will hear it
                return;
            }
            upstream.getInputStream().transferTo(client.getOutputStream());
            client.getOutputStream().flush();
        } catch (IOException | RuntimeException e) {
            // a client that went away, or a relay that is closing
        }
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException e) {
            // closing
        }
        executor.shutdownNow();
    }
}
