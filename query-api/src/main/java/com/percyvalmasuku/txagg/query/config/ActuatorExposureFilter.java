package com.percyvalmasuku.txagg.query.config;

import com.percyvalmasuku.txagg.query.adapter.in.rest.ProblemCode;
import com.percyvalmasuku.txagg.query.adapter.in.rest.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Exposing the {@code health} endpoint also serves {@code /actuator/health} and its component
 * paths. This filter answers a {@code not-found} problem for every Actuator path except the liveness and readiness probes.
 *
 * <p>It decides on the path the dispatcher matches: each segment decoded and without its
 * {@code ;parameters}. The raw request URI would let {@code /%61ctuator/health} and
 * {@code /actuator;x=1/health} through. It runs before Spring Security, so a hidden path is not
 * found whether or not a token is sent.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ActuatorExposureFilter extends OncePerRequestFilter {

    private static final String ACTUATOR = "actuator";
    private static final Set<List<String>> ALLOWED = Set.of(
            List.of(ACTUATOR, "health", "liveness"), List.of(ACTUATOR, "health", "readiness"));

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        List<PathContainer.Element> elements = RequestPath.parse(
                        request.getRequestURI(), request.getContextPath())
                .pathWithinApplication()
                .elements();
        List<String> segments = elements.stream()
                .filter(PathContainer.PathSegment.class::isInstance)
                .map(element -> ((PathContainer.PathSegment) element).valueToMatch())
                .toList();
        boolean actuator = !segments.isEmpty() && segments.getFirst().equals(ACTUATOR);
        // A probe path is exactly separator, segment, three times: no doubled or trailing slash.
        boolean probe = ALLOWED.contains(segments) && elements.size() == 2 * segments.size();
        if (actuator && !probe) {
            Problems.write(response, ProblemCode.NOT_FOUND);
            return;
        }
        chain.doFilter(request, response);
    }
}
