package com.percyvalmasuku.txagg.ingestion.adapter.out.source.pos;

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
import java.net.http.HttpClient;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * The {@code POS} source over HTTP ({@code sources/pos.openapi.yaml}), with its own client and its
 * own connect and response timeouts.
 *
 * <p>The cursor is the {@code saleId} of the last sale read, sent back as {@code startingAfter}; no
 * cursor means no {@code startingAfter}, so the merchant's first sale. The {@code Link} header is
 * not followed: the next fetch from the cursor is the next page, and an empty array means the
 * merchant is caught up, so the cursor stays where it is. Storing a sale id rather than the link
 * keeps the cursor free of the source's host.
 *
 * <p>{@code signedAmount} is a signed decimal string: {@code -X} is a debit of {@code X}, {@code X}
 * a credit of {@code X}, from the merchant's (the customer's) point of view, so settlement credits
 * are income. Sales are read one JSON node at a time and only mapped here; every validity rule is
 * applied by {@link CanonicalCandidate#normalise}, so a sale with a missing or wrong-typed field
 * becomes a candidate that is rejected, never a failed page. A non-2xx status (including the
 * {@code 400} for a {@code startingAfter} the source does not know), an unreadable body, a body
 * that is not a JSON array, a non-empty page whose last sale has no string {@code saleId}, or a
 * timeout fails the fetch, with a message that names neither the URL, the body nor any id.
 *
 * <p>An I/O error, a timeout or a 5xx is transient: the fetch is retried and counts towards the
 * circuit breaker. Anything else throws {@link NonTransientSourceException}, which neither does.
 */
public class PosTransactionSource implements TransactionSource, AutoCloseable {

    /**
     * The name of this adapter's own retry, circuit breaker and bulkhead, configured under
     * {@code resilience4j.*} in {@code application.yaml}.
     */
    public static final String RESILIENCE_INSTANCE = "pos";

    /** Sales per requested page: the most the description allows. */
    public static final int PAGE_LIMIT = 100;

    /** A signed decimal: optional leading minus, digits, optional fraction. */
    private static final Pattern SIGNED_DECIMAL = Pattern.compile("^(-?)(\\d+(?:\\.\\d+)?)$");

    private static final JsonMapper MAPPER = JsonMapper.shared();

    private final HttpClient httpClient;
    private final RestClient restClient;

    /** With a plain {@link RestClient}: no observation of its requests. */
    public PosTransactionSource(PosSourceSettings settings) {
        this(settings, RestClient.builder());
    }

    /**
     * @param restClient the builder the adapter's client starts from, such as Spring Boot's, whose
     *     requests are observed (a client span per page); it is cloned, never changed
     */
    public PosTransactionSource(PosSourceSettings settings, RestClient.Builder restClient) {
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
        return Source.POS;
    }

    @Override
    @Retry(name = RESILIENCE_INSTANCE)
    @CircuitBreaker(name = RESILIENCE_INSTANCE)
    @Bulkhead(name = RESILIENCE_INSTANCE)
    public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(cursor, "cursor");
        if (cursor.isPresent() && cursor.get().isEmpty()) {
            throw new NonTransientSourceException("the POS cursor is empty");
        }

        JsonNode sales = fetch(customerId, cursor);
        if (sales.isEmpty()) {
            return SourcePage.empty();
        }
        String lastSaleId = string(sales.get(sales.size() - 1).get("saleId"));
        if (lastSaleId == null || lastSaleId.isEmpty()) {
            throw new NonTransientSourceException("the POS source returned a page whose last sale has no saleId");
        }
        List<CanonicalCandidate> candidates = sales.valueStream().map(PosTransactionSource::map).toList();
        return SourcePage.of(candidates, lastSaleId);
    }

    private JsonNode fetch(UUID customerId, Optional<String> startingAfter) {
        byte[] body;
        try {
            body = restClient.get()
                    .uri(uri -> {
                        Map<String, Object> variables = new HashMap<>();
                        variables.put("merchantId", customerId);
                        uri.path("/pos/merchants/{merchantId}/sales").queryParam("pageLimit", PAGE_LIMIT);
                        startingAfter.ifPresent(saleId -> {
                            // A template variable, so the sale id is encoded strictly.
                            uri.queryParam("startingAfter", "{startingAfter}");
                            variables.put("startingAfter", saleId);
                        });
                        return uri.build(variables);
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    // Any non-2xx fails the fetch, redirects included: a 5xx as transient, any other as
                    // non-transient; the message names the status only, never the URL or the body.
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw SourceFailures.forStatus("the POS source", response.getStatusCode().value());
                    })
                    .body(byte[].class);
        } catch (RestClientException e) {
            throw SourceFailures.unreachable("the POS source", e);
        }
        if (body == null || body.length == 0) {
            throw new NonTransientSourceException("the POS source returned no body");
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            if (root == null || !root.isArray()) {
                throw new NonTransientSourceException("the POS source returned a body that is not a JSON array");
            }
            return root;
        } catch (JacksonException _) {
            // Its message may quote the body.
            throw new NonTransientSourceException("the POS source returned an unreadable body");
        }
    }

    /** One {@code PosSale} as a candidate; nothing is checked here. */
    static CanonicalCandidate map(JsonNode sale) {
        String signedAmount = string(sale.get("signedAmount"));
        Matcher matcher = signedAmount == null ? null : SIGNED_DECIMAL.matcher(signedAmount);
        boolean readable = matcher != null && matcher.matches();
        return new CanonicalCandidate(
                string(sale.get("saleId")),
                readable ? matcher.group(2) : null,
                string(sale.get("currency")),
                readable ? direction(matcher.group(1)) : null,
                string(sale.get("timestamp")),
                null,
                description(string(sale.get("itemSummary"))),
                null,
                null);
    }

    /** A leading minus is money out; none is money in. */
    private static Direction direction(String sign) {
        return sign.isEmpty() ? Direction.CREDIT : Direction.DEBIT;
    }

    /** The item summary as given; null when missing or blank. */
    private static String description(String itemSummary) {
        return itemSummary == null || itemSummary.isBlank() ? null : itemSummary;
    }

    /** The text of a string node; null when absent or of another type. */
    private static String string(JsonNode node) {
        return node != null && node.isString() ? node.stringValue() : null;
    }

    @Override
    public void close() {
        httpClient.close();
    }
}
