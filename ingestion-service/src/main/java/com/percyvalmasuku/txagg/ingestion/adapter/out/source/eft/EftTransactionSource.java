package com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft;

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
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code EFT} source over HTTP ({@code sources/eft.openapi.yaml}), with its own client and its
 * own connect and response timeouts.
 *
 * <p>The cursor is the source's {@code next} token, verbatim and never parsed: it is sent back as
 * {@code after}. A batch with no items means the customer is caught up, and the cursor stays where
 * it is.
 *
 * <p>Records are read one JSON node at a time and only mapped here; every validity rule is applied
 * by {@link CanonicalCandidate#normalise}. A record with a missing or wrong-typed field therefore
 * becomes a candidate that is rejected, never a failed page. A non-2xx status, an unreadable body,
 * a body without an {@code items} array, a batch with items but no {@code next}, or a timeout fails
 * the fetch, with a message that names neither the URL nor the body.
 *
 * <p>An I/O error, a timeout or a 5xx is transient: the fetch is retried and counts towards the
 * circuit breaker. Anything else throws {@link NonTransientSourceException}, which neither does.
 */
public class EftTransactionSource implements TransactionSource, AutoCloseable {

    /**
     * The name of this adapter's own retry, circuit breaker and bulkhead, configured under
     * {@code resilience4j.*} in {@code application.yaml}.
     */
    public static final String RESILIENCE_INSTANCE = "eft";

    /** Records per requested batch: the most the description allows. */
    public static final int LIMIT = 100;

    /** The zone of {@code valueDateTime}, which carries no offset. */
    public static final ZoneId SOURCE_ZONE = ZoneId.of("Africa/Johannesburg");

    private final HttpClient httpClient;
    private final RestClient restClient;

    /** With a plain {@link RestClient}: no observation of its requests. */
    public EftTransactionSource(EftSourceSettings settings) {
        this(settings, RestClient.builder());
    }

    /**
     * @param restClient the builder the adapter's client starts from, such as Spring Boot's, whose
     *     requests are observed (a client span per page); it is cloned, never changed
     */
    public EftTransactionSource(EftSourceSettings settings, RestClient.Builder restClient) {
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
        return Source.EFT;
    }

    @Override
    @Retry(name = RESILIENCE_INSTANCE)
    @CircuitBreaker(name = RESILIENCE_INSTANCE)
    @Bulkhead(name = RESILIENCE_INSTANCE)
    public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(cursor, "cursor");

        JsonNode body = fetch(customerId, cursor);
        JsonNode items = body.get("items");
        if (items == null || !items.isArray()) {
            throw new NonTransientSourceException("the EFT source returned a body without an items array");
        }
        if (items.isEmpty()) {
            return SourcePage.empty();
        }
        JsonNode next = body.get("next");
        if (next == null || !next.isString() || next.stringValue().isBlank()) {
            throw new NonTransientSourceException("the EFT source returned items without a next token");
        }
        List<CanonicalCandidate> candidates = items.valueStream().map(EftTransactionSource::map).toList();
        return SourcePage.of(candidates, next.stringValue());
    }

    private JsonNode fetch(UUID customerId, Optional<String> after) {
        byte[] body;
        try {
            body = restClient.get()
                    .uri(uri -> {
                        uri.path("/eft/customers/{customerId}/payments").queryParam("limit", LIMIT);
                        if (after.isEmpty()) {
                            return uri.build(customerId);
                        }
                        // As a variable, the token is encoded as a value: sent back exactly as given.
                        return uri.queryParam("after", "{after}").build(customerId, after.get());
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    // Any non-2xx fails the fetch, redirects included: a 5xx as transient, any other as
                    // non-transient; the message names the status only, never the URL or the body.
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw SourceFailures.forStatus("the EFT source", response.getStatusCode().value());
                    })
                    .body(byte[].class);
        } catch (RestClientException e) {
            throw SourceFailures.unreachable("the EFT source", e);
        }
        if (body == null || body.length == 0) {
            throw new NonTransientSourceException("the EFT source returned no body");
        }
        try {
            JsonNode root = JsonMapper.shared().readTree(body);
            if (root == null || !root.isObject()) {
                throw new NonTransientSourceException("the EFT source returned a body that is not a JSON object");
            }
            return root;
        } catch (JacksonException _) {
            // Its message may quote the body.
            throw new NonTransientSourceException("the EFT source returned an unreadable body");
        }
    }

    /** One {@code EftPayment} as a candidate; nothing is checked here. */
    static CanonicalCandidate map(JsonNode payment) {
        return new CanonicalCandidate(
                string(payment.get("paymentId")),
                string(payment.get("amount")),
                string(payment.get("currency")),
                direction(payment.get("debitCreditIndicator")),
                string(payment.get("valueDateTime")),
                SOURCE_ZONE,
                description(string(payment.get("counterpartyName")), string(payment.get("reference"))),
                null,
                null);
    }

    /** The text of a string node; null when absent or of another type. */
    private static String string(JsonNode node) {
        return node != null && node.isString() ? node.stringValue() : null;
    }

    private static Direction direction(JsonNode node) {
        String indicator = string(node);
        if ("DR".equals(indicator)) {
            return Direction.DEBIT;
        }
        if ("CR".equals(indicator)) {
            return Direction.CREDIT;
        }
        return null;
    }

    /**
     * {@code <counterpartyName> | <reference>}; when either is missing or blank, the other alone;
     * null when neither has text.
     */
    static String description(String counterpartyName, String reference) {
        boolean hasCounterparty = counterpartyName != null && !counterpartyName.isBlank();
        boolean hasReference = reference != null && !reference.isBlank();
        if (hasCounterparty && hasReference) {
            return counterpartyName + " | " + reference;
        }
        if (hasCounterparty) {
            return counterpartyName;
        }
        return hasReference ? reference : null;
    }

    @Override
    public void close() {
        httpClient.close();
    }
}
