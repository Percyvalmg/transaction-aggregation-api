package com.percyvalmasuku.txagg.categoriser.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The strategy chain with the MCC and keyword strategies, without containers (FR15, FR16, AD-7). */
class CategorisationChainTest {

    private static final int VERSION = 7;
    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static final CategoryCode TELECOMS = new CategoryCode("TELECOMS_AND_INTERNET");
    private static final CategoryCode PROFESSIONAL = new CategoryCode("PROFESSIONAL_SERVICES");
    private static final CategoryCode RENT = new CategoryCode("RENT_AND_PREMISES");
    private static final CategoryCode FEES = new CategoryCode("BANK_FEES_AND_INTEREST");

    private static final MccStrategy MCC = new MccStrategy(Map.of("4814", TELECOMS, "0742", PROFESSIONAL));
    private static final KeywordStrategy KEYWORDS = new KeywordStrategy(List.of(
            new KeywordRule("rent", RENT, 10),
            new KeywordRule("rental", RENT, 20),
            new KeywordRule("fee", FEES, 30)));

    private final CategorisationChain chain = new CategorisationChain(List.of(KEYWORDS, MCC), VERSION);

    @ParameterizedTest(name = "mcc {0}, \"{1}\" -> {2} by {3}")
    @CsvSource(nullValues = "null", value = {
        "4814, Lekker Telecoms,                     TELECOMS_AND_INTERNET,  MCC",
        "0742, Paws Vet Clinic,                     PROFESSIONAL_SERVICES,  MCC",
        "742,  Paws Vet Clinic,                     UNCATEGORISED,          FALLBACK",
        "5945, Monthly rent,                        UNCATEGORISED,          FALLBACK",
        "null, Mzansi Property | Monthly RENT,      RENT_AND_PREMISES,      KEYWORD",
        "'',   Monthly rent,                        RENT_AND_PREMISES,      KEYWORD",
        "null, Parent company,                      UNCATEGORISED,          FALLBACK",
        "null, Terminal rental fee,                 BANK_FEES_AND_INTEREST, KEYWORD",
        "null, Refund - returned item,              UNCATEGORISED,          FALLBACK",
        "null, null,                                UNCATEGORISED,          FALLBACK"
    })
    void decidesByMccOrKeywordElseFallsBack(String mcc, String description, String category, String strategy) {
        Categorisation result = chain.categorise(new TransactionToCategorise(CUSTOMER, mcc, description));

        assertThat(result).isEqualTo(
                new Categorisation(new CategoryCode(category), new StrategyId(strategy), VERSION));
    }

    @Test
    void anMccWithoutMappingNeverConsultsTheKeywordRules() {
        List<TransactionToCategorise> keywordMatches = new ArrayList<>();
        CategorisationStrategy keywordSpy = new CategorisationStrategy() {
            @Override
            public int order() {
                return StrategyOrder.KEYWORD;
            }

            @Override
            public Optional<CategoryMatch> categorise(TransactionToCategorise transaction) {
                Optional<CategoryMatch> match = KEYWORDS.categorise(transaction);
                match.ifPresent(found -> keywordMatches.add(transaction));
                return match;
            }
        };
        CategorisationChain spied = new CategorisationChain(List.of(MCC, keywordSpy), VERSION);

        Categorisation result = spied.categorise(new TransactionToCategorise(CUSTOMER, "5945", "rent fee"));

        assertThat(result.strategyId()).isEqualTo(StrategyId.FALLBACK);
        assertThat(keywordMatches).as("a keyword rule matched").isEmpty();
    }

    @Test
    void asksTheStrategiesInAscendingOrderWithTheFallbackLast() {
        assertThat(chain.strategies()).extracting(CategorisationStrategy::order)
                .containsExactly(StrategyOrder.MCC, StrategyOrder.KEYWORD, StrategyOrder.FALLBACK);
        assertThat(chain.strategies().getLast()).isInstanceOf(FallbackStrategy.class);
        assertThat(StrategyOrder.PER_CUSTOMER_MERCHANT_RULES)
                .as("the reserved per-customer slot comes ahead of the global rules")
                .isLessThan(StrategyOrder.MCC)
                .isLessThan(StrategyOrder.KEYWORD);
    }

    @Test
    void anAdditionalStrategyTakesPartWithoutAnyChange() {
        CategoryCode transfers = new CategoryCode("TRANSFERS");
        CategorisationStrategy perCustomer = new CategorisationStrategy() {
            @Override
            public int order() {
                return StrategyOrder.PER_CUSTOMER_MERCHANT_RULES;
            }

            @Override
            public Optional<CategoryMatch> categorise(TransactionToCategorise transaction) {
                return CUSTOMER.equals(transaction.customerId())
                        ? Optional.of(new CategoryMatch(transfers, new StrategyId("CUSTOMER_RULE")))
                        : Optional.empty();
            }
        };
        CategorisationChain extended = new CategorisationChain(List.of(MCC, KEYWORDS, perCustomer), VERSION);
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000002");

        assertThat(extended.categorise(new TransactionToCategorise(CUSTOMER, "4814", "x")))
                .isEqualTo(new Categorisation(transfers, new StrategyId("CUSTOMER_RULE"), VERSION));
        assertThat(extended.categorise(new TransactionToCategorise(other, "4814", "x")).categoryCode())
                .isEqualTo(TELECOMS);
    }

    @Test
    void withNoStrategyEveryTransactionIsUncategorised() {
        Categorisation result = new CategorisationChain(List.of(), 1)
                .categorise(new TransactionToCategorise(CUSTOMER, null, "anything"));

        assertThat(result).isEqualTo(new Categorisation(CategoryCode.UNCATEGORISED, StrategyId.FALLBACK, 1));
    }

    @Test
    void refusesTwoStrategiesInOneSlotOrOneInTheFallbackSlot() {
        List<CategorisationStrategy> twoMcc = List.of(MCC, new MccStrategy(Map.of()));
        List<CategorisationStrategy> secondFallback = List.of(new FallbackStrategy());

        assertThatThrownBy(() -> new CategorisationChain(twoMcc, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategorisationChain(secondFallback, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategorisationChain(List.of(), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theRulesCanReadNoSourceAndNoCustomerType() {
        assertThat(Arrays.stream(TransactionToCategorise.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactly("customerId", "mcc", "description");
    }

    @Test
    void refusesAmbiguousOrMalformedRules() {
        List<KeywordRule> samePriority = List.of(new KeywordRule("rent", RENT, 1), new KeywordRule("lease", RENT, 1));
        Map<String, CategoryCode> numericMcc = Map.of("742", PROFESSIONAL);

        assertThatThrownBy(() -> new KeywordStrategy(samePriority)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MccStrategy(numericMcc)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategoryCode("Rent")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StrategyId("mcc")).isInstanceOf(IllegalArgumentException.class);
    }
}
