package com.percyvalmasuku.txagg.ingestion.adapter.out.persistence.demo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registers the demo customers of the {@code contracts} fixture, the only place their ids are
 * defined. This package is a Flyway location only under the {@code demo} Spring profile
 * ({@code application-demo.yaml}); without it the registry stays empty.
 *
 * <p>Repeatable, so it never takes a version number from the core migrations. Its checksum is the
 * fixture's, so it runs again when the fixture changes; existing rows are kept.
 */
public class R__Seed_demo_customers extends BaseJavaMigration {

    /** Classpath location of the fixture inside the {@code contracts} jar. */
    static final String FIXTURE = "fixtures/demo-customers.json";

    @Override
    public Integer getChecksum() {
        CRC32 crc = new CRC32();
        crc.update(fixture());
        return (int) crc.getValue();
    }

    @Override
    public void migrate(Context context) throws Exception {
        try (PreparedStatement insert = context.getConnection().prepareStatement(
                "insert into customer_registry (customer_id) values (?) on conflict do nothing")) {
            for (UUID customerId : customerIds(fixture())) {
                insert.setObject(1, customerId);
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    static List<UUID> customerIds(byte[] fixture) {
        JsonNode customers = JsonMapper.shared().readTree(fixture).path("customers");
        List<UUID> ids = new ArrayList<>();
        for (JsonNode customer : customers) {
            ids.add(UUID.fromString(customer.path("customerId").asString()));
        }
        if (ids.isEmpty()) {
            throw new IllegalStateException(FIXTURE + " lists no customer");
        }
        return ids;
    }

    private static byte[] fixture() {
        try (InputStream in = R__Seed_demo_customers.class.getClassLoader().getResourceAsStream(FIXTURE)) {
            if (in == null) {
                throw new IllegalStateException(FIXTURE + " is not on the classpath");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
