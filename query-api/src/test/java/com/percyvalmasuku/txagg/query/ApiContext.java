package com.percyvalmasuku.txagg.query;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The whole service on a random port over a test database, for tests that call it over HTTP. Kafka
 * is not used: its address only satisfies the placeholder, nothing is declared and the listener
 * does not start.
 */
final class ApiContext implements AutoCloseable {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final ConfigurableApplicationContext context;
    private final int port;

    private ApiContext(Map<String, Object> overrides) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("txagg.kafka.bootstrap-servers", "localhost:9");
        properties.put("txagg.registry.url", "http://localhost:9");
        properties.put("spring.kafka.admin.auto-create", false);
        properties.put("spring.kafka.listener.auto-startup", false);
        properties.put("logging.level.org.apache.kafka", "OFF");
        properties.put("server.port", 0);
        properties.putAll(overrides);
        context = new SpringApplicationBuilder(QueryApiApplication.class).run(QueryDatabase.arguments(properties));
        port = Integer.parseInt(context.getEnvironment().getRequiredProperty("local.server.port"));
    }

    /** Starts the service with {@code properties} (database, tokens) over the defaults above. */
    static ApiContext start(Map<String, Object> properties) {
        return new ApiContext(properties);
    }

    /** A bean of the running service, such as the use case that writes the read model. */
    <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    URI uri(String pathAndQuery) {
        return URI.create("http://localhost:" + port + pathAndQuery);
    }

    /** A GET of {@code pathAndQuery}, with headers given as name, value, name, value … */
    HttpResponse<String> get(String pathAndQuery, String... headers) throws Exception {
        return send(HttpRequest.newBuilder(uri(pathAndQuery)).GET(), headers);
    }

    HttpResponse<String> send(HttpRequest.Builder request, String... headers) throws Exception {
        request.timeout(Duration.ofSeconds(15));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Override
    public void close() {
        context.close();
    }
}
