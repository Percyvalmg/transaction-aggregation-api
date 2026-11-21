package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class TransactionControllerTest {

    private static final UUID ID = UUID.fromString("0f6c1e2a-3b4d-4e5f-8a9b-0c1d2e3f4a5b");

    @Test
    void aCanonicalUuidIsAnId() {
        assertThat(TransactionController.parseId(ID.toString())).hasValue(ID);
    }

    @Test
    void anUpperCaseUuidIsTheSameId() {
        assertThat(TransactionController.parseId(ID.toString().toUpperCase(Locale.ROOT))).hasValue(ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "1-1-1-1-1", " 0f6c1e2a-3b4d-4e5f-8a9b-0c1d2e3f4a5b",
        "0f6c1e2a-3b4d-4e5f-8a9b-0c1d2e3f4a5b0", "0f6c1e2a3b4d4e5f8a9b0c1d2e3f4a5b",
        "{0f6c1e2a-3b4d-4e5f-8a9b-0c1d2e3f4a5b}", "0f6c1e2a-3b4d-4e5f-8a9b-0c1d2e3f4a5g"})
    void anythingElseIsNotAnId(String value) {
        assertThat(TransactionController.parseId(value)).isEmpty();
    }

    @Test
    void theCategoryCodeIsANonBlankStringMemberAndOtherMembersAreIgnored() {
        assertThat(TransactionController.categoryCode(
                        JsonMapper.shared().readTree("{\"categoryCode\":\"INSURANCE\",\"customerId\":\"x\"}")))
                .hasValue("INSURANCE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"categoryCode\":\"\"}", "{\"categoryCode\":\" \"}", "{\"categoryCode\":1}",
        "{\"categoryCode\":true}", "{\"categoryCode\":null}", "{\"categoryCode\":{}}", "[]", "\"INSURANCE\"",
        "null"})
    void anythingElseHasNoCategoryCode(String body) {
        assertThat(TransactionController.categoryCode(JsonMapper.shared().readTree(body))).isEmpty();
        assertThat(TransactionController.categoryCode(null)).isEmpty();
    }
}
