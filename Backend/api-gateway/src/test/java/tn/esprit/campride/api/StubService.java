package tn.esprit.campride.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * A downstream service reduced to what the Gateway tests observe: it records every request it receives and answers
 * a JSON body naming itself. {@code X-Stub-Status} makes it answer another status (to prove pass-through).
 */
final class StubService {

    record Received(String method, String uri, Map<String, String> headers, String body) {
        String header(String name) {
            return headers.get(name.toLowerCase());
        }
    }

    final String name;
    private final DisposableServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();

    StubService(String name) {
        this.name = name;
        this.server = HttpServer.create().host("localhost").port(0).handle((req, res) -> req.receive().aggregate().asString()
                .defaultIfEmpty("").flatMap(body -> {
                    Map<String, String> headers = new java.util.HashMap<>();
                    req.requestHeaders().forEach(e -> headers.put(e.getKey().toLowerCase(), e.getValue()));
                    received.add(new Received(req.method().name(), req.uri(), headers, body));
                    String forced = headers.get("x-stub-status");
                    res.status(forced == null ? 200 : Integer.parseInt(forced));
                    res.header("Content-Type", "application/json");
                    if (headers.containsKey("x-stub-cors")) { // a downstream that adds its own CORS header
                        res.header("Access-Control-Allow-Origin", "*");
                    }
                    return res.sendString(Mono.just("{\"service\":\"" + name + "\",\"method\":\"" + req.method().name()
                            + "\"}")).then();
                })).bindNow();
    }

    int port() {
        return server.port();
    }

    List<Received> received() {
        return new ArrayList<>(received);
    }

    Received last() {
        return received.get(received.size() - 1);
    }

    void reset() {
        received.clear();
    }

    void stop() {
        server.disposeNow();
    }
}
