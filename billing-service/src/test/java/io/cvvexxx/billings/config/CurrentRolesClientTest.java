package io.cvvexxx.billings.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CurrentRolesClientTest {

    @Test
    void checksCurrentRolesWithTheOriginalTokenOnEachRequest() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicBoolean admin = new AtomicBoolean(true);
        server.createContext("/internal/auth/current-roles", exchange -> {
            try (exchange) {
                if (!"Bearer test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                String json = admin.get() ? "[\"USER\",\"ADMIN\"]" : "[\"USER\"]";
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var client = new CurrentRolesClient("http://127.0.0.1:" + server.getAddress().getPort());
        try {
            assertThat(client.getRoles("test-token")).containsExactlyInAnyOrder("USER", "ADMIN");
            admin.set(false);
            assertThat(client.getRoles("test-token")).containsExactly("USER");
        } finally {
            server.stop(0);
        }
        assertThatThrownBy(() -> client.getRoles("test-token")).isInstanceOf(RoleLookupUnavailableException.class);
    }
}
