package com.percyvalmasuku.txagg.ingestion;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The service context, without the demo profile, on the shared database. Test classes that extend
 * it share one context; each test starts with no cursor, no transaction
 * and no outbox row.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
abstract class SharedDatabaseContext {

    static final IngestionDatabase DATABASE = IngestionDatabase.shared();

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    @BeforeEach
    void emptyTheStore() {
        jdbc.sql("truncate outbox, canonical_transaction, source_cursor restart identity").update();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
