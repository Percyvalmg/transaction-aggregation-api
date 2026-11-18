package com.percyvalmasuku.txagg.mocks.admin;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET|PUT|DELETE /admin/sources/{source}/faults}: reads, replaces and resets the faults
 * injected into one source's data path. The other sources are untouched.
 *
 * <p>A test and demonstration control over synthetic data, held in memory. Unauthenticated: the
 * mock runs only inside the compose network and on the local host. A refusal names the rule that
 * was broken, never the value sent.
 */
@RestController
public class FaultController {

    static final int MAX_LATENCY_MS = 60_000;
    static final int MAX_FAIL_NEXT = 1000;

    private static final Logger log = LoggerFactory.getLogger(FaultController.class);
    private static final String PATH = "/admin/sources/{source}/faults";
    private static final String LATENCY_MS = "latencyMs";
    private static final String HANG = "hang";
    private static final String ERROR_RATE = "errorRate";
    private static final String FAIL_NEXT = "failNext";
    private static final Set<String> FIELDS = Set.of(LATENCY_MS, HANG, ERROR_RATE, FAIL_NEXT);
    private static final String SOURCES = Arrays.stream(Source.values())
            .map(Source::name)
            .collect(Collectors.joining(", "));

    private final SourceFaults faults;

    public FaultController(SourceFaults faults) {
        this.faults = faults;
    }

    /** The settings of one source, as read and as written. */
    public record FaultSettings(int latencyMs, boolean hang, BigDecimal errorRate, int failNext) {

        static FaultSettings of(SourceFaults.Settings settings) {
            return new FaultSettings(
                    settings.latencyMs(), settings.hang(), settings.errorRate(), settings.failNext());
        }
    }

    @GetMapping(path = PATH, produces = "application/json")
    public ResponseEntity<Object> read(@PathVariable("source") String name) {
        Source source = parseSource(name);
        if (source == null) {
            return refuseSource();
        }
        return ResponseEntity.ok(FaultSettings.of(faults.get(source)));
    }

    /** Replaces every setting of the source; a field left out is normal. */
    // No "consumes": a body not sent as JSON then reaches FaultErrorHandler and gets a reason, not a bare 415.
    @PutMapping(path = PATH, produces = "application/json")
    public ResponseEntity<Object> replace(@PathVariable("source") String name, @RequestBody JsonNode body) {
        Source source = parseSource(name);
        if (source == null) {
            return refuseSource();
        }
        String refusal = refusal(body);
        if (refusal != null) {
            return EmitController.refuse(refusal);
        }
        JsonNode latency = body.get(LATENCY_MS);
        JsonNode hang = body.get(HANG);
        JsonNode errorRate = body.get(ERROR_RATE);
        JsonNode failNext = body.get(FAIL_NEXT);

        SourceFaults.Settings settings = new SourceFaults.Settings(
                latency == null ? 0 : latency.intValue(),
                hang != null && hang.booleanValue(),
                errorRate == null ? BigDecimal.ZERO : errorRate.decimalValue(),
                failNext == null ? 0 : failNext.intValue());
        faults.replace(source, settings);
        log.info("Faults set source={} latencyMs={} hang={} errorRate={} failNext={}", source,
                settings.latencyMs(), settings.hang(), settings.errorRate(), settings.failNext());
        return ResponseEntity.ok(FaultSettings.of(settings));
    }

    /** Back to normal; releases the source's hung requests. */
    @DeleteMapping(path = PATH, produces = "application/json")
    public ResponseEntity<Object> reset(@PathVariable("source") String name) {
        Source source = parseSource(name);
        if (source == null) {
            return refuseSource();
        }
        faults.reset(source);
        log.info("Faults reset source={}", source);
        return ResponseEntity.ok(FaultSettings.of(faults.get(source)));
    }

    /** The rule the body breaks, or null when it is a valid set of settings. */
    private static String refusal(JsonNode body) {
        if (body == null || !body.isObject()) {
            return "body must be a JSON object";
        }
        if (!FIELDS.containsAll(body.propertyNames())) {
            return "body may hold only latencyMs, hang, errorRate and failNext";
        }
        JsonNode latency = body.get(LATENCY_MS);
        if (latency != null && !intInRange(latency, MAX_LATENCY_MS)) {
            return "latencyMs must be an integer from 0 to " + MAX_LATENCY_MS;
        }
        JsonNode hang = body.get(HANG);
        if (hang != null && !hang.isBoolean()) {
            return "hang must be true or false";
        }
        JsonNode errorRate = body.get(ERROR_RATE);
        if (errorRate != null && !rateInRange(errorRate)) {
            return "errorRate must be a number from 0 to 1";
        }
        JsonNode failNext = body.get(FAIL_NEXT);
        if (failNext != null && !intInRange(failNext, MAX_FAIL_NEXT)) {
            return "failNext must be an integer from 0 to " + MAX_FAIL_NEXT;
        }
        return null;
    }

    private static boolean intInRange(JsonNode node, int max) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 0 && node.intValue() <= max;
    }

    private static boolean rateInRange(JsonNode node) {
        if (!node.isNumber()) {
            return false;
        }
        try {
            BigDecimal rate = node.decimalValue();
            return rate.signum() >= 0 && rate.compareTo(BigDecimal.ONE) <= 0;
        } catch (RuntimeException _) {
            // Not a finite number, such as an exponent past the double range.
            return false;
        }
    }

    private static Source parseSource(String name) {
        return Arrays.stream(Source.values())
                .filter(source -> source.name().equals(name))
                .findFirst()
                .orElse(null);
    }

    private static ResponseEntity<Object> refuseSource() {
        return EmitController.refuse("source must be one of " + SOURCES);
    }
}
