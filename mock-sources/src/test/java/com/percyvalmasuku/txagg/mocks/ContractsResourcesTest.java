package com.percyvalmasuku.txagg.mocks;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The {@code contracts} jar puts the four descriptions and the fixture on the classpath. */
class ContractsResourcesTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "sources/card.openapi.yaml",
        "sources/eft.openapi.yaml",
        "sources/cash-voucher.openapi.yaml",
        "sources/pos.openapi.yaml",
        "fixtures/demo-customers.json"
    })
    void isOnTheClasspath(String resource) {
        assertThat(getClass().getClassLoader().getResource(resource)).as(resource).isNotNull();
    }
}
