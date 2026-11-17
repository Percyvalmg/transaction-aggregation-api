package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A refused or failed token request names the status only, never the password or a token. */
class KeycloakTest {

    private static final String PASSWORD = "s3cret-not-to-leak";

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void wrongPasswordFailsWithTheStatusAndNoSecret() throws IOException {
        String baseUrl = serve(401, "{\"error\":\"invalid_grant\",\"echo\":\"" + PASSWORD + "\"}");

        assertThatThrownBy(() -> Keycloak.passwordGrant(baseUrl, "txagg", "txagg-cli", "demo-spaza", PASSWORD))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("answered 401")
                .hasMessageNotContaining(PASSWORD);
    }

    @Test
    void responseWithoutATokenFailsWithNoSecret() throws IOException {
        String baseUrl = serve(200, "{\"token_type\":\"Bearer\"}");

        assertThatThrownBy(() -> Keycloak.passwordGrant(baseUrl, "txagg", "txagg-cli", "demo-spaza", PASSWORD))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("holds no access_token")
                .hasMessageNotContaining(PASSWORD);
    }

    @Test
    void unreachableKeycloakFailsWithNoSecret() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String baseUrl = "http://127.0.0.1:" + closedPort;

        assertThatThrownBy(() -> Keycloak.passwordGrant(baseUrl, "txagg", "txagg-cli", "demo-spaza", PASSWORD))
                .isInstanceOf(UncheckedIOException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(PASSWORD));
    }

    private String serve(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
