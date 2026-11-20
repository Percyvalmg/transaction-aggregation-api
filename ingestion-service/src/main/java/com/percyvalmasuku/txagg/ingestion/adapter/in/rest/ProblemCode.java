package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import org.springframework.http.HttpStatus;

/**
 * Every problem type {@code ingestion-service} answers with: those of {@code query-api}, listed in
 * {@code docs/problem-types.md}, and {@link #TOO_MANY_REQUESTS}, which only a sync answers with and
 * which Story 6.3 lists there when the document covers both services.
 * The title and detail are fixed per code: neither ever repeats a value the caller sent.
 */
public enum ProblemCode {
    BAD_REQUEST("bad-request", HttpStatus.BAD_REQUEST, "Bad request",
            "The request is malformed; see the API description for its form."),
    INVALID_PARAMETER("invalid-parameter", HttpStatus.BAD_REQUEST, "Invalid parameter",
            "A query parameter is malformed or out of range; see the API description for its allowed values."),
    UNSUPPORTED_API_VERSION("unsupported-api-version", HttpStatus.BAD_REQUEST, "Unsupported API version",
            "The API-Version header names a version this API does not serve; omit it or send a supported one."),
    UNAUTHENTICATED("unauthenticated", HttpStatus.UNAUTHORIZED, "Unauthenticated",
            "A valid bearer token is required."),
    FORBIDDEN("forbidden", HttpStatus.FORBIDDEN, "Forbidden",
            "The token does not grant access to this resource."),
    NOT_FOUND("not-found", HttpStatus.NOT_FOUND, "Not found",
            "No resource is found at this address."),
    METHOD_NOT_ALLOWED("method-not-allowed", HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed",
            "The resource does not support this HTTP method."),
    NOT_ACCEPTABLE("not-acceptable", HttpStatus.NOT_ACCEPTABLE, "Not acceptable",
            "The resource cannot be represented in any media type the request accepts."),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type",
            "The request body has a media type the resource does not accept."),
    TOO_MANY_REQUESTS("too-many-requests", HttpStatus.TOO_MANY_REQUESTS, "Too many requests",
            "Too many requests in a short time; try again after the number of seconds in the Retry-After header."),
    SERVICE_UNAVAILABLE("service-unavailable", HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable",
            "The service cannot answer now; try again later."),
    INTERNAL_ERROR("internal-error", HttpStatus.INTERNAL_SERVER_ERROR, "Internal error",
            "The service failed to answer the request.");

    /** The prefix of every problem {@code type}. */
    public static final String TYPE_PREFIX = "urn:txagg:problem:";

    private final String code;
    private final HttpStatus status;
    private final String title;
    private final String detail;

    ProblemCode(String code, HttpStatus status, String title, String detail) {
        this.code = code;
        this.status = status;
        this.title = title;
        this.detail = detail;
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    public String detail() {
        return detail;
    }

    /** {@code urn:txagg:problem:<code>}. */
    public String type() {
        return TYPE_PREFIX + code;
    }

    /**
     * The code for a status Spring chose: the one listed for it, otherwise {@link #BAD_REQUEST} for
     * a client error and {@link #INTERNAL_ERROR} for anything else.
     */
    public static ProblemCode forStatus(int status) {
        return switch (status) {
            case 401 -> UNAUTHENTICATED;
            case 403 -> FORBIDDEN;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 406 -> NOT_ACCEPTABLE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            case 503 -> SERVICE_UNAVAILABLE;
            default -> status >= 400 && status < 500 ? BAD_REQUEST : INTERNAL_ERROR;
        };
    }
}
