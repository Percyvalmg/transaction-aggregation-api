package com.percyvalmasuku.txagg.e2e;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The demo customer fixture of {@code contracts}, the only definition of the demo customer ids. */
final class DemoFixture {

    static final String RESOURCE = "fixtures/demo-customers.json";

    private DemoFixture() {}

    /** The fixture's customer ids, lower case. */
    static Set<String> customerIds() {
        Set<String> ids = new TreeSet<>();
        for (JsonNode customer : customers()) {
            ids.add(customer.path("customerId").asString().toLowerCase());
        }
        return ids;
    }

    /** The fixture's display names, such as {@code Demo Spaza Shop}. */
    static Set<String> displayNames() {
        Set<String> names = new TreeSet<>();
        for (JsonNode customer : customers()) {
            names.add(customer.path("displayName").asString());
        }
        return names;
    }

    private static JsonNode customers() {
        try (InputStream in = DemoFixture.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is not on the classpath (contracts jar)");
            }
            return JsonMapper.shared().readTree(in).path("customers");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
