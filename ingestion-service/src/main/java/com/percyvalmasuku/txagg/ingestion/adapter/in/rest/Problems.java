package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import tools.jackson.databind.json.JsonMapper;

/**
 * RFC 9457 problem bodies, built from a {@link ProblemCode} only: in MVC as a {@link ProblemDetail},
 * and written straight to the response by filters that run before MVC (security, Actuator exposure).
 */
public final class Problems {

    private Problems() {}

    /** The problem of {@code code}, for MVC to render as {@code application/problem+json}. */
    public static ProblemDetail of(ProblemCode code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(code.status(), code.detail());
        problem.setType(URI.create(code.type()));
        problem.setTitle(code.title());
        return problem;
    }

    /** Writes the problem of {@code code} as the whole response, status and content type included. */
    public static void write(HttpServletResponse response, ProblemCode code) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(code.status().value());
        response.setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", code.type());
        body.put("title", code.title());
        body.put("status", code.status().value());
        body.put("detail", code.detail());
        response.getOutputStream().write(JsonMapper.shared().writeValueAsBytes(body));
        response.flushBuffer();
    }
}
