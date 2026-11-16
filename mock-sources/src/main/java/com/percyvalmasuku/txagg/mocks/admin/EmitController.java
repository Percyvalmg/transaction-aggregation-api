package com.percyvalmasuku.txagg.mocks.admin;

import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /admin/emit}: appends new synthetic records for a demo customer at the end of a
 * source's arrival order, optionally with a past transaction time to stand for a late arrival.
 * Unauthenticated: the mock runs only inside the compose network and on the local host.
 */
@RestController
public class EmitController {

    static final int MAX_COUNT = 1000;

    private static final Logger log = LoggerFactory.getLogger(EmitController.class);
    private static final Pattern UUID_FORM = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final String SOURCES = Arrays.stream(Source.values())
            .map(Source::name)
            .collect(Collectors.joining(", "));

    private final Map<Source, SourceEmitter> emitters = new EnumMap<>(Source.class);
    private final DemoCustomers customers;
    private final Clock clock;

    public EmitController(List<SourceEmitter> emitters, DemoCustomers customers, Clock clock) {
        emitters.forEach(emitter -> this.emitters.put(emitter.source(), emitter));
        this.customers = customers;
        this.clock = clock;
    }

    /**
     * @param source one of the four source names
     * @param customerId a demo customer id
     * @param count records to append, 1 to 1000
     * @param transactedAt optional ISO 8601 instant; absent means now
     */
    public record EmitRequest(String source, String customerId, Integer count, String transactedAt) {}

    public record EmitResponse(Source source, UUID customerId, List<String> transactionIds) {}

    public record EmitRefusal(String reason) {}

    @PostMapping(path = "/admin/emit", consumes = "application/json", produces = "application/json")
    public ResponseEntity<?> emit(@RequestBody EmitRequest request) {
        Source source = parseSource(request.source());
        if (source == null) {
            return refuse("source must be one of " + SOURCES);
        }
        SourceEmitter emitter = emitters.get(source);
        if (emitter == null) {
            return refuse("source is not implemented by this mock yet");
        }
        if (request.customerId() == null || !UUID_FORM.matcher(request.customerId()).matches()) {
            return refuse("customerId must be a UUID");
        }
        UUID customerId = UUID.fromString(request.customerId());
        if (!customers.contains(customerId)) {
            return refuse("customerId is not a demo customer of the fixture");
        }
        if (request.count() == null || request.count() < 1 || request.count() > MAX_COUNT) {
            return refuse("count must be an integer from 1 to " + MAX_COUNT);
        }
        Instant transactedAt;
        if (request.transactedAt() == null) {
            transactedAt = clock.instant();
        } else {
            try {
                transactedAt = Instant.parse(request.transactedAt());
            } catch (DateTimeParseException e) {
                return refuse("transactedAt must be an ISO 8601 instant");
            }
        }

        List<String> ids = emitter.emit(customerId, request.count(), transactedAt);
        log.info("Emitted source={} customerId={} transactionIds={}", source, customerId, ids);
        return ResponseEntity.ok(new EmitResponse(source, customerId, ids));
    }

    private static Source parseSource(String name) {
        if (name == null) {
            return null;
        }
        return Arrays.stream(Source.values())
                .filter(source -> source.name().equals(name))
                .findFirst()
                .orElse(null);
    }

    static ResponseEntity<EmitRefusal> refuse(String reason) {
        return ResponseEntity.badRequest().body(new EmitRefusal(reason));
    }
}
