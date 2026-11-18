package com.percyvalmasuku.txagg.mocks.admin;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies a source's faults ({@link SourceFaults}) to that source's data path only:
 * {@code /card/}, {@code /eft/}, {@code /cash-vouchers/} and {@code /pos/}. The admin endpoints,
 * Actuator and the other sources are untouched.
 *
 * <p>For each request: the added latency, then, while the source is hung, a wait until the hang is
 * cleared or reset (at most five minutes), then a failure when {@code failNext} is above zero
 * (which counts it down) or, failing that, with probability {@code errorRate}. A failure is
 * {@code 503 {"error":"injected_failure"}}.
 *
 * <p>The source is chosen on the path the dispatcher matches, as {@code ActuatorExposureFilter}
 * does, and this filter runs after it.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class FaultInjectionFilter extends OncePerRequestFilter {

    static final String FAILURE_BODY = "{\"error\":\"injected_failure\"}";

    private static final Map<String, Source> DATA_PATHS = Map.of(
            "card", Source.CARD,
            "eft", Source.EFT,
            "cash-vouchers", Source.CASH_VOUCHER,
            "pos", Source.POS);

    private final SourceFaults faults;

    public FaultInjectionFilter(SourceFaults faults) {
        this.faults = faults;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Source source = sourceOf(request);
        if (source != null && fails(source)) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(FAILURE_BODY);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean fails(Source source) {
        try {
            return faults.apply(source);
        } catch (InterruptedException _) {
            // The server is stopping: the request is not served.
            Thread.currentThread().interrupt();
            return true;
        }
    }

    /** The source whose data path the request is on; null for any other path. */
    private static Source sourceOf(HttpServletRequest request) {
        List<String> segments = RequestPath.parse(request.getRequestURI(), request.getContextPath())
                .pathWithinApplication()
                .elements()
                .stream()
                .filter(PathContainer.PathSegment.class::isInstance)
                .map(element -> ((PathContainer.PathSegment) element).valueToMatch())
                .toList();
        if (segments.size() < 2) {
            return null;
        }
        return DATA_PATHS.get(segments.getFirst());
    }
}
