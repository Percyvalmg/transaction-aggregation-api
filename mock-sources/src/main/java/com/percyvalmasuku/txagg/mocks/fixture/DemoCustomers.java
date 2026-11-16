package com.percyvalmasuku.txagg.mocks.fixture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The demo customers, read from the fixture in {@code contracts}: the only place their ids are
 * defined. The mock holds data for these customers only.
 */
@Component
public class DemoCustomers {

    /** Classpath location of the fixture inside the {@code contracts} jar. */
    public static final String FIXTURE = "fixtures/demo-customers.json";

    private final List<UUID> ids;

    public DemoCustomers() {
        this(load());
    }

    DemoCustomers(List<UUID> ids) {
        this.ids = List.copyOf(ids);
    }

    /** The demo customer ids, in fixture order. */
    public List<UUID> ids() {
        return ids;
    }

    public boolean contains(UUID customerId) {
        return ids.contains(customerId);
    }

    /** Reads the customer ids of the fixture. */
    public static List<UUID> load() {
        try (InputStream in = DemoCustomers.class.getClassLoader().getResourceAsStream(FIXTURE)) {
            if (in == null) {
                throw new IllegalStateException(FIXTURE + " is not on the classpath");
            }
            JsonNode customers = JsonMapper.shared().readTree(in).path("customers");
            List<UUID> ids = new ArrayList<>();
            for (JsonNode customer : customers) {
                ids.add(UUID.fromString(customer.path("customerId").asString()));
            }
            if (ids.isEmpty()) {
                throw new IllegalStateException(FIXTURE + " lists no customer");
            }
            return List.copyOf(ids);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
