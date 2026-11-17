package com.percyvalmasuku.txagg.mocks.admin;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /admin/customers}: the customers the mock holds records for, in any source. Read-only;
 * the end-to-end suite compares it with the fixture, the realm and the ingestion registry.
 * Unauthenticated: the mock runs only inside the compose network and on the local host.
 */
@RestController
public class CustomersController {

    private final List<SourceEmitter> sources;

    public CustomersController(List<SourceEmitter> sources) {
        this.sources = List.copyOf(sources);
    }

    /** Customer ids as lower-case UUID strings, sorted, each once. */
    public record CustomersResponse(List<String> customers) {}

    @GetMapping(path = "/admin/customers", produces = "application/json")
    public CustomersResponse customers() {
        List<String> ids = sources.stream()
                .map(SourceEmitter::customers)
                .flatMap(Collection::stream)
                .map(UUID::toString)
                .distinct()
                .sorted()
                .toList();
        return new CustomersResponse(ids);
    }
}
