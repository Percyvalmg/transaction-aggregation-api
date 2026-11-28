package com.percyvalmasuku.txagg.ingestion.adapter.out.source.card;

import com.percyvalmasuku.txagg.ingestion.adapter.out.source.NonTransientSourceException;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.SourceFailures;
import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code CARD} source over HTTP ({@code sources/card.openapi.yaml}), with its own client and
 * its own connect and response timeouts.
 *
 * <p>The cursor is {@code <page>:<position>}, as the port describes: the page is fetched with a
 * fixed {@link #PAGE_SIZE} and its first {@code position} records are dropped. Changing the page
 * size would make stored cursors point at other records, so it is a constant.
 *
 * <p>Records are read one JSON node at a time and only mapped here; every validity rule is applied
 * by {@link CanonicalCandidate#normalise}. A record with a missing or wrong-typed field therefore
 * becomes a candidate that is rejected, never a failed page. A non-2xx status, an unreadable body,
 * a timeout or an unreadable cursor fails the fetch.
 *
 * <p>An I/O error, a timeout or a 5xx is transient: the fetch is retried and counts towards the
 * circuit breaker. Anything else throws {@link NonTransientSourceException}, which neither does.
 */
public class CardTransactionSource implements TransactionSource, AutoCloseable {

    /**
     * The name of this adapter's own retry, circuit breaker and bulkhead, configured under
     * {@code resilience4j.*} in {@code application.yaml}.
     */
    public static final String RESILIENCE_INSTANCE = "card";

    /** Records per requested page: half the maximum the description allows. Never change it. */
    public static final int PAGE_SIZE = 100;

    private static final Pattern CURSOR = Pattern.compile("^(\\d{1,9}):(\\d{1,9})$");
    private static final Pattern MASKED_CARD = Pattern.compile("^XXXX-XXXX-XXXX-(\\d{4})$");

    private final HttpClient httpClient;
    private final RestClient restClient;

    /** With a plain {@link RestClient}: no observation of its requests. */
    public CardTransactionSource(CardSourceSettings settings) {
        this(settings, RestClient.builder());
    }

    /**
     * @param restClient the builder the adapter's client starts from, such as Spring Boot's, whose
     *     requests are observed (a client span per page); it is cloned, never changed
     */
    public CardTransactionSource(CardSourceSettings settings, RestClient.Builder restClient) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(restClient, "restClient");
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(settings.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(settings.responseTimeout());
        this.restClient = restClient.clone()
                .baseUrl(settings.baseUrl().toString())
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public Source source() {
        return Source.CARD;
    }

    @Override
    @Retry(name = RESILIENCE_INSTANCE)
    @CircuitBreaker(name = RESILIENCE_INSTANCE)
    @Bulkhead(name = RESILIENCE_INSTANCE)
    public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
        Objects.requireNonNull(customerId, "customerId");
        Position from = cursor.map(Position::parse).orElse(Position.START);

        List<JsonNode> content = fetch(customerId, from.page());
        if (content.size() > PAGE_SIZE) {
            throw new NonTransientSourceException("the card source returned more records than the page size");
        }
        if (content.size() <= from.position()) {
            return SourcePage.empty();
        }
        Position next = content.size() == PAGE_SIZE
                ? new Position(from.page() + 1, 0)
                : new Position(from.page(), content.size());
        List<CanonicalCandidate> candidates = content.subList(from.position(), content.size()).stream()
                .map(CardTransactionSource::map)
                .toList();
        return SourcePage.of(candidates, next.toString());
    }

    private List<JsonNode> fetch(UUID customerId, int page) {
        byte[] body;
        try {
            body = restClient.get()
                    .uri(uri -> uri.path("/card/transactions")
                            .queryParam("customerId", customerId)
                            .queryParam("page", page)
                            .queryParam("size", PAGE_SIZE)
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    // Any non-2xx fails the fetch, redirects included: a 5xx as transient, any other as
                    // non-transient; the message names the status only, never the URL or the body.
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw SourceFailures.forStatus("the card source", response.getStatusCode().value());
                    })
                    .body(byte[].class);
        } catch (RestClientException e) {
            throw SourceFailures.unreachable("the card source", e);
        }
        if (body == null || body.length == 0) {
            throw new NonTransientSourceException("the card source returned no body");
        }
        JsonNode content;
        try {
            content = JsonMapper.shared().readTree(body).path("content");
        } catch (JacksonException _) {
            // Its message may quote the body.
            throw new NonTransientSourceException("the card source returned an unreadable body");
        }
        if (!content.isArray()) {
            throw new NonTransientSourceException("the card source returned a body without a content array");
        }
        List<JsonNode> records = new ArrayList<>(content.size());
        content.forEach(records::add);
        return records;
    }

    /** One {@code CardTransaction} as a candidate; nothing is checked here. */
    static CanonicalCandidate map(JsonNode cardRecord) {
        String currency = string(cardRecord.get("currency"));
        return new CanonicalCandidate(
                string(cardRecord.get("transactionId")),
                amount(cardRecord.get("amountMinor"), currency),
                currency,
                direction(cardRecord.get("type")),
                string(cardRecord.get("transactedAt")),
                null,
                string(cardRecord.get("merchantName")),
                asGiven(cardRecord.get("mcc")),
                maskedCardRef(cardRecord.get("maskedCard")));
    }

    /** The text of a string node; null when absent or of another type. */
    private static String string(JsonNode node) {
        return node != null && node.isString() ? node.stringValue() : null;
    }

    /**
     * The text of a string node; null when absent; any other type as its JSON text, which the
     * candidate's checks refuse.
     */
    private static String asGiven(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        return node.isString() ? node.stringValue() : node.toString();
    }

    /**
     * Integer minor units as decimal text in major units, scaled by the currency's default fraction
     * digits. An unknown currency scales by 0, so the candidate is refused for its currency rather
     * than for its amount.
     */
    private static String amount(JsonNode node, String currency) {
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        return new BigDecimal(node.bigIntegerValue(), fractionDigits(currency)).toPlainString();
    }

    private static int fractionDigits(String currency) {
        if (currency == null) {
            return 0;
        }
        try {
            return Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        } catch (IllegalArgumentException _) {
            return 0;
        }
    }

    private static Direction direction(JsonNode node) {
        String type = string(node);
        if ("PURCHASE".equals(type)) {
            return Direction.DEBIT;
        }
        if ("REFUND".equals(type)) {
            return Direction.CREDIT;
        }
        return null;
    }

    /** {@code XXXX-XXXX-XXXX-1234} becomes {@code ****1234}; anything else is passed on to be refused. */
    private static String maskedCardRef(JsonNode node) {
        String given = asGiven(node);
        if (given == null) {
            return null;
        }
        Matcher masked = MASKED_CARD.matcher(given);
        return masked.matches() ? "****" + masked.group(1) : given;
    }

    @Override
    public void close() {
        httpClient.close();
    }

    /** A cursor: the page to fetch and how many of its records were already read. */
    record Position(int page, int position) {

        static final Position START = new Position(0, 0);

        static Position parse(String cursor) {
            Matcher matcher = CURSOR.matcher(cursor);
            if (!matcher.matches()) {
                throw new NonTransientSourceException("unreadable card cursor");
            }
            int position = Integer.parseInt(matcher.group(2));
            if (position >= PAGE_SIZE) {
                throw new NonTransientSourceException("unreadable card cursor");
            }
            return new Position(Integer.parseInt(matcher.group(1)), position);
        }

        @Override
        public String toString() {
            return page + ":" + position;
        }
    }
}
