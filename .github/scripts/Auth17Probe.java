import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;

// Temporary receiver: return headers to the private test caller, without storing or logging them.
public final class Auth17Probe {
    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
        server.createContext("/", exchange -> {
            for (String header : List.of("X-Account-Id", "X-Internal-Token", "X-BFF-Internal-Key")) {
                List<String> values = exchange.getRequestHeaders().getOrDefault(header, List.of());
                exchange.getResponseHeaders().set("Probe-" + header + "-Count", String.valueOf(values.size()));
                if (values.size() == 1) {
                    exchange.getResponseHeaders().set("Probe-" + header, values.get(0));
                }
            }
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
    }
}
