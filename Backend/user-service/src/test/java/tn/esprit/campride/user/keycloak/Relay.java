package tn.esprit.campride.user.keycloak;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The network between the application and Keycloak, on a port that stays the same: tokens obtained through it carry
 * it as issuer, so Keycloak can become unreachable and come back without a restart or a change of address. It also
 * counts the downloads of the signing keys.
 */
final class Relay implements AutoCloseable {

    private enum Mode { UP, DOWN, SILENT }

    private final String targetHost;
    private final int targetPort;
    private final int port;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final AtomicInteger keyDownloads = new AtomicInteger();
    private volatile Mode mode = Mode.UP;
    private volatile long discoveryDelay; // milliseconds
    private volatile boolean keysSilent;
    private ServerSocket server;

    Relay(String targetHost, int targetPort) {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.server = listen(0);
        this.port = server.getLocalPort();
        accept(server);
    }

    String issuer() {
        return "http://127.0.0.1:" + port + "/realms/campride";
    }

    int keyDownloads() {
        return keyDownloads.get();
    }

    /** Connections are refused, and those already open are cut. */
    synchronized void down() {
        mode = Mode.DOWN;
        closeQuietly(server);
        cut();
    }

    /** Connections are accepted and never answered, like a hung server or a network that drops packets. */
    synchronized void silent() {
        mode = Mode.SILENT;
        cut();
    }

    /** The discovery document is answered late, and the signing keys never. */
    synchronized void slowDiscoverySilentKeys(long delayMillis) {
        cut();
        discoveryDelay = delayMillis;
        keysSilent = true;
    }

    synchronized void up() {
        cut();
        discoveryDelay = 0;
        keysSilent = false;
        mode = Mode.UP;
        if (server.isClosed()) {
            server = listen(port);
            accept(server);
        }
    }

    @Override
    public synchronized void close() {
        down();
    }

    private static ServerSocket listen(int port) {
        try {
            ServerSocket socket = new ServerSocket();
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
            return socket;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void accept(ServerSocket listening) {
        daemon(() -> {
            while (!listening.isClosed()) {
                try {
                    Socket client = listening.accept();
                    sockets.add(client);
                    if (mode == Mode.UP) {
                        Socket target = new Socket(targetHost, targetPort);
                        sockets.add(target);
                        daemon(() -> pump(client, target, true));
                        daemon(() -> pump(target, client, false));
                    } else if (mode == Mode.DOWN) {
                        closeQuietly(client);
                    }
                } catch (IOException e) {
                    // closed by down(), or the client gave up
                }
            }
        });
    }

    private void pump(Socket from, Socket to, boolean requests) {
        byte[] buffer = new byte[8192];
        try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                String head = requests ? new String(buffer, 0, read, StandardCharsets.ISO_8859_1) : "";
                if (head.startsWith("GET /realms/campride/protocol/openid-connect/certs")) {
                    keyDownloads.incrementAndGet();
                    if (keysSilent) {
                        continue; // swallowed
                    }
                }
                if (head.startsWith("GET /realms/campride/.well-known/openid-configuration")) {
                    Thread.sleep(discoveryDelay);
                }
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException e) {
            // either side closed
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private void cut() {
        sockets.forEach(Relay::closeQuietly);
        sockets.clear();
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception e) {
            // nothing left to do with it
        }
    }

    private static void daemon(Runnable task) {
        Thread thread = new Thread(task, "keycloak-relay");
        thread.setDaemon(true);
        thread.start();
    }
}
