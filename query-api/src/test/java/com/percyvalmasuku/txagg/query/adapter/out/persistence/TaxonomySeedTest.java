package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Reading the taxonomy file and the repeatable migration's identity; the seeding itself is in an IT. */
class TaxonomySeedTest {

    @Test
    void readsTheContractsFileInOrder() {
        TaxonomySeed seed = new TaxonomySeed();

        assertThat(seed.groups()).hasSize(7);
        assertThat(seed.groups().getFirst().code()).isEqualTo("INCOME");
        assertThat(seed.groups().getFirst().categories().getFirst())
                .isEqualTo(new TaxonomySeed.Category("SALES_REVENUE", "Sales revenue", false));
        assertThat(seed.groups().stream().mapToInt(group -> group.categories().size()).sum()).isEqualTo(20);
    }

    @Test
    void isARepeatableMigrationNamedTaxonomy() {
        TaxonomySeed seed = new TaxonomySeed();

        assertThat(seed.getVersion()).isNull();
        assertThat(seed.getDescription()).isEqualTo("taxonomy");
        assertThat(seed.canExecuteInTransaction()).isTrue();
    }

    @Test
    void itsChecksumFollowsTheFileSoAChangedFileRunsItAgain() {
        String file = file("\"Income\"");

        assertThat(seed(file).getChecksum()).isEqualTo(seed(file).getChecksum());
        assertThat(seed(file("\"Revenue\"")).getChecksum()).isNotEqualTo(seed(file).getChecksum());
        assertThat(new TaxonomySeed().getChecksum()).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}",
        "{\"groups\": []}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\"}]}",
        "{\"groups\": [{\"code\": \"G\", \"categories\": []}]}",
        "{\"groups\": [{\"code\": 1, \"name\": \"G\", \"categories\": []}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\", \"categories\": [{\"code\": \"C\", \"name\": \"C\"}]}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\", \"categories\":"
                + " [{\"code\": \"C\", \"name\": \"C\", \"excludedFromSpend\": \"false\"}]}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\", \"categories\": []}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\", \"categories\": {\"code\": \"C\"}}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"\\t\\n\", \"categories\":"
                + " [{\"code\": \"C\", \"name\": \"C\", \"excludedFromSpend\": false}]}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\", \"categories\":"
                + " [{\"code\": \"C\", \"name\": \"C\", \"excludedFromSpend\": false},"
                + " {\"code\": \"C\", \"name\": \"D\", \"excludedFromSpend\": false}]}]}",
        "{\"groups\": [{\"code\": \"G\", \"name\": \"G\", \"categories\":"
                + " [{\"code\": \"C\", \"name\": \"C\", \"excludedFromSpend\": false}]},"
                + " {\"code\": \"G\", \"name\": \"H\", \"categories\":"
                + " [{\"code\": \"D\", \"name\": \"D\", \"excludedFromSpend\": false}]}]}"
    })
    void aMissingMistypedBlankEmptyOrRepeatedEntryFailsInsteadOfDefaulting(String file) {
        TaxonomySeed seed = seed(file);

        assertThatThrownBy(seed::groups).isInstanceOf(RuntimeException.class);
    }

    private static String file(String groupName) {
        return "{\"groups\": [{\"code\": \"INCOME\", \"name\": " + groupName + ", \"categories\":"
                + " [{\"code\": \"SALES_REVENUE\", \"name\": \"Sales revenue\", \"excludedFromSpend\": false}]}]}";
    }

    private static TaxonomySeed seed(String file) {
        return new TaxonomySeed(file.getBytes(StandardCharsets.UTF_8));
    }
}
