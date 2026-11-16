package com.percyvalmasuku.txagg.ingestion.adapter.out.source.card;

import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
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
 */
public class CardTransactionSource implements TransactionSource, AutoCloseable {

    /** Records per requested page: half the maximum the description allows. Never change it. */
    public static final int PAGE_SIZE = 100;

    private static final Pattern CURSOR = Pattern.compile("^([0-9]{1,9}):([0-9]{1,9})$");
    private static final Pattern MASKED_CARD = Pattern.compile("^XXXX-XXXX-XXXX-([0-9]{4})$");

    private final HttpClient httpClient;
    private final RestClient restClient;

    public CardTransactionSource(CardSourceSettings settings) {
        Objects.requireNonNull(settings, "settings");
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(settings.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(settings.responseTimeout());
        this.restClient = RestClient.builder()
                .baseUrl(settings.baseUrl().toString())
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public Source source() {
        return Source.CARD;
    }

    @Override
    public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
        Objects.requireNonNull(customerId, "customerId");
        Position from = cursor.map(Position::parse).orElse(Position.START);

        List<JsonNode> content = fetch(customerId, from.page());
        if (content.size() > PAGE_SIZE) {
            throw new IllegalStateException("the card source returned more records than the page size");
        }
        if (content.size() <= from.position()) {
            return SourcePage.empty();
        }
        Position next = content.size() == PAGE_SIZE
                ? new Position(from.page() + 1, 0)
                : new Position(from.page(), content.size());
        List<CanonicalCandidate> candidates = new ArrayList<>(content.size() - from.position());
        for (JsonNode record : content.subList(from.position(), content.size())) {
            candidates.add(map(record));
        }
        return SourcePage.of(candidates, next.toString());
    }

    private List<JsonNode> fetch(UUID customerId, int page) {
        byte[] body = restClient.get()
                .uri(uri -> uri.path("/card/transactions")
                        .queryParam("customerId", customerId)
                        .queryParam("page", page)
                        .queryParam("size", PAGE_SIZE)
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                // Any non-2xx fails the fetch, redirects included; the message names the status
                // only, never the URL or the body.
                .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                    throw new IllegalStateException(
                            "the card source answered " + response.getStatusCode().value());
                })
                .body(byte[].class);
        if (body == null || body.length == 0) {
            throw new IllegalStateException("the card source returned no body");
        }
        JsonNode content = JsonMapper.shared().readTree(body).path("content");
        if (!content.isArray()) {
            throw new IllegalStateException("the card source returned a body without a content array");
        }
        List<JsonNode> records = new ArrayList<>(content.size());
        content.forEach(records::add);
        return records;
    }

    /** One {@code CardTransaction} as a candidate; nothing is checked here. */
    static CanonicalCandidate map(JsonNode record) {
        String currency = string(record.get("currency"));
        return new CanonicalCandidate(
                string(record.get("transactionId")),
                amount(record.get("amountMinor"), currency),
                currency,
                direction(record.get("type")),
                string(record.get("transactedAt")),
                null,
                string(record.get("merchantName")),
                asGiven(record.get("mcc")),
                maskedCardRef(record.get("maskedCard")));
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
        } catch (IllegalArgumentException e) {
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
                throw new IllegalArgumentException("unreadable card cursor");
            }
            int position = Integer.parseInt(matcher.group(2));
            if (position >= PAGE_SIZE) {
                throw new IllegalArgumentException("unreadable card cursor");
            }
            return new Position(Integer.parseInt(matcher.group(1)), position);
        }

        @Override
        public String toString() {
            return page + ":" + position;
        }
    }
}
