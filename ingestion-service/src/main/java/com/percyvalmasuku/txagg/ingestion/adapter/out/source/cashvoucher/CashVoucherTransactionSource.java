package com.percyvalmasuku.txagg.ingestion.adapter.out.source.cashvoucher;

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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code CASH_VOUCHER} source over HTTP ({@code sources/cash-voucher.openapi.yaml}), with its
 * own client and its own connect and response timeouts.
 *
 * <p>The cursor is the source's {@code lastSeq} as decimal text, sent back as {@code sinceSeq}; no
 * cursor means {@code sinceSeq=0}. The sequence runs across every customer of the source, so a
 * customer's cursor skips the numbers of other customers' events. A response with no event means
 * the customer is caught up, and the cursor stays where it is.
 *
 * <p>{@code value} is a JSON number: it is read as an exact decimal, never through a
 * {@code double}. Events are read one JSON node at a time and only mapped here; every validity rule
 * is applied by {@link CanonicalCandidate#normalise}, so an event with a missing or wrong-typed
 * field becomes a candidate that is rejected, never a failed page. A cursor that is not a
 * non-negative integer, a non-2xx status, an unreadable body, a body without an {@code events}
 * array, events with a {@code lastSeq} that is missing, not an integer or not past the cursor, or a
 * timeout fails the fetch, with a message that names neither the URL nor the body.
 *
 * <p>An I/O error, a timeout or a 5xx is transient: the fetch is retried and counts towards the
 * circuit breaker. Anything else throws {@link NonTransientSourceException}, which neither does.
 */
public class CashVoucherTransactionSource implements TransactionSource, AutoCloseable {

    /**
     * The name of this adapter's own retry, circuit breaker and bulkhead, configured under
     * {@code resilience4j.*} in {@code application.yaml}.
     */
    public static final String RESILIENCE_INSTANCE = "cash-voucher";

    /** Events per requested batch: the most the description allows. */
    public static final int MAX = 500;

    public static final String LABEL_ISSUED = "Cash voucher purchase";
    public static final String LABEL_REDEEMED = "Cash voucher redemption";

    /**
     * Most integer digits, and most decimal places, of a {@code value} written out; far past what
     * normalisation accepts, so only absurd numbers stop here.
     */
    private static final int MAX_DECIMAL_DIGITS = 20;

    private static final Pattern SEQ = Pattern.compile("^\\d{1,19}$");

    /** Floats as exact decimals with their trailing zeros, so {@code 500.00} stays {@code 500.00}. */
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .configure(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS, true)
            .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
            .build();

    private final HttpClient httpClient;
    private final RestClient restClient;

    /** With a plain {@link RestClient}: no observation of its requests. */
    public CashVoucherTransactionSource(CashVoucherSourceSettings settings) {
        this(settings, RestClient.builder());
    }

    /**
     * @param restClient the builder the adapter's client starts from, such as Spring Boot's, whose
     *     requests are observed (a client span per page); it is cloned, never changed
     */
    public CashVoucherTransactionSource(CashVoucherSourceSettings settings, RestClient.Builder restClient) {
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
        return Source.CASH_VOUCHER;
    }

    @Override
    @Retry(name = RESILIENCE_INSTANCE)
    @CircuitBreaker(name = RESILIENCE_INSTANCE)
    @Bulkhead(name = RESILIENCE_INSTANCE)
    public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(cursor, "cursor");

        long sinceSeq = cursor.map(CashVoucherTransactionSource::sinceSeq).orElse(0L);
        JsonNode body = fetch(customerId, sinceSeq);
        JsonNode events = body.get("events");
        if (events == null || !events.isArray()) {
            throw new NonTransientSourceException("the cash-voucher source returned a body without an events array");
        }
        if (events.isEmpty()) {
            return SourcePage.empty();
        }
        JsonNode lastSeq = body.get("lastSeq");
        if (lastSeq == null || !lastSeq.isIntegralNumber() || !lastSeq.canConvertToLong()) {
            throw new NonTransientSourceException("the cash-voucher source returned events without an integer lastSeq");
        }
        if (lastSeq.longValue() <= sinceSeq) {
            throw new NonTransientSourceException("the cash-voucher source returned a lastSeq that does not advance");
        }
        List<CanonicalCandidate> candidates = events.valueStream().map(CashVoucherTransactionSource::map).toList();
        return SourcePage.of(candidates, Long.toString(lastSeq.longValue()));
    }

    /** The cursor as {@code sinceSeq}; a cursor this adapter never issues fails the fetch. */
    private static long sinceSeq(String cursor) {
        if (SEQ.matcher(cursor).matches()) {
            try {
                return Long.parseLong(cursor);
            } catch (NumberFormatException _) {
                // Past Long.MAX_VALUE: refused below.
            }
        }
        throw new NonTransientSourceException("the cash-voucher cursor is not a non-negative integer");
    }

    private JsonNode fetch(UUID customerId, long sinceSeq) {
        byte[] body;
        try {
            body = restClient.get()
                    .uri(uri -> uri.path("/cash-vouchers/events")
                            .queryParam("accountRef", customerId)
                            .queryParam("sinceSeq", sinceSeq)
                            .queryParam("max", MAX)
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    // Any non-2xx fails the fetch, redirects included: a 5xx as transient, any other as
                    // non-transient; the message names the status only, never the URL or the body.
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw SourceFailures.forStatus("the cash-voucher source", response.getStatusCode().value());
                    })
                    .body(byte[].class);
        } catch (RestClientException e) {
            throw SourceFailures.unreachable("the cash-voucher source", e);
        }
        if (body == null || body.length == 0) {
            throw new NonTransientSourceException("the cash-voucher source returned no body");
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            if (root == null || !root.isObject()) {
                throw new NonTransientSourceException("the cash-voucher source returned a body that is not a JSON object");
            }
            return root;
        } catch (JacksonException _) {
            // Its message may quote the body.
            throw new NonTransientSourceException("the cash-voucher source returned an unreadable body");
        }
    }

    /** One {@code CashVoucherEvent} as a candidate; nothing is checked here. */
    static CanonicalCandidate map(JsonNode event) {
        String eventType = string(event.get("eventType"));
        return new CanonicalCandidate(
                string(event.get("voucherEventId")),
                decimal(event.get("value")),
                string(event.get("currencyCode")),
                direction(eventType),
                epochMillis(event.get("occurredAtEpochMs")),
                null,
                description(eventType, string(event.get("outlet"))),
                null,
                null);
    }

    /** The text of a string node; null when absent or of another type. */
    private static String string(JsonNode node) {
        return node != null && node.isString() ? node.stringValue() : null;
    }

    /**
     * The exact decimal text of a number node; null when absent, of another type, or of a
     * magnitude or scale no amount has (such as {@code 1e999999999}), whose plain text would take
     * gigabytes to write out.
     */
    private static String decimal(JsonNode node) {
        if (node == null || !node.isNumber()) {
            return null;
        }
        BigDecimal value = node.decimalValue();
        if (value.scale() > MAX_DECIMAL_DIGITS || value.precision() - value.scale() > MAX_DECIMAL_DIGITS) {
            return null;
        }
        return value.toPlainString();
    }

    /** An integral number node as decimal text; null otherwise. */
    private static String epochMillis(JsonNode node) {
        return node != null && node.isIntegralNumber() ? node.bigIntegerValue().toString() : null;
    }

    /** {@code ISSUED} is money out, {@code REDEEMED} money in; anything else has no direction. */
    private static Direction direction(String eventType) {
        if ("ISSUED".equals(eventType)) {
            return Direction.DEBIT;
        }
        if ("REDEEMED".equals(eventType)) {
            return Direction.CREDIT;
        }
        return null;
    }

    /**
     * {@code <label> | <outlet>}, the label naming a voucher purchase or redemption; the label
     * alone when the outlet is missing or blank; the outlet alone for an unknown event type; null
     * when neither applies.
     */
    static String description(String eventType, String outlet) {
        String label = switch (eventType == null ? "" : eventType) {
            case "ISSUED" -> LABEL_ISSUED;
            case "REDEEMED" -> LABEL_REDEEMED;
            default -> null;
        };
        boolean hasOutlet = outlet != null && !outlet.isBlank();
        if (label != null && hasOutlet) {
            return label + " | " + outlet;
        }
        if (label != null) {
            return label;
        }
        return hasOutlet ? outlet : null;
    }

    @Override
    public void close() {
        httpClient.close();
    }
}
