package com.percyvalmasuku.txagg.query.adapter.in.rest;

import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.accept.InvalidApiVersionException;
import org.springframework.web.accept.MissingApiVersionException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Every exception that reaches MVC, Spring's own included, becomes a problem with a listed
 * {@link ProblemCode}. Spring's default bodies would repeat request values in their detail; these
 * never do.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(InvalidParameterException.class)
    ResponseEntity<Object> invalidParameter(InvalidParameterException ex, WebRequest request) {
        return problem(ProblemCode.INVALID_PARAMETER, ex.parameter(), HttpHeaders.EMPTY, request);
    }

    @ExceptionHandler(UnknownCategoryException.class)
    ResponseEntity<Object> unknownCategory(UnknownCategoryException ex, WebRequest request) {
        return problem(ProblemCode.UNKNOWN_CATEGORY, null, HttpHeaders.EMPTY, request);
    }

    /** Anything else is a failure of the service; security exceptions go back to Spring Security. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> unexpected(Exception ex, WebRequest request) {
        if (ex instanceof AccessDeniedException denied) {
            throw denied;
        }
        if (ex instanceof AuthenticationException unauthenticated) {
            throw unauthenticated;
        }
        logFailure(ex);
        return problem(codeForUnexpected(ex), null, HttpHeaders.EMPTY, request);
    }

    /** A database out of reach is an outage the client may retry, not a failure of the service. */
    static ProblemCode codeForUnexpected(Exception ex) {
        return ex instanceof DataAccessResourceFailureException || ex instanceof TransientDataAccessException
                ? ProblemCode.SERVICE_UNAVAILABLE
                : ProblemCode.INTERNAL_ERROR;
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode,
            WebRequest request) {
        ProblemCode code = codeFor(ex, statusCode);
        if (code.status().is5xxServerError()) {
            logFailure(ex);
        }
        return problem(code, code == ProblemCode.INVALID_PARAMETER ? parameterOf(ex) : null, headers, request);
    }

    /**
     * The name of the query parameter Spring refused, as the controller declares it: never a value
     * sent. Null when Spring does not say which.
     */
    static @Nullable String parameterOf(Exception ex) {
        if (ex instanceof TypeMismatchException mismatch) {
            return mismatch.getPropertyName();
        }
        if (ex instanceof MissingServletRequestParameterException missing) {
            return missing.getParameterName();
        }
        return null;
    }

    static ProblemCode codeFor(Exception ex, HttpStatusCode statusCode) {
        if (ex instanceof InvalidApiVersionException || ex instanceof MissingApiVersionException) {
            return ProblemCode.UNSUPPORTED_API_VERSION;
        }
        if (ex instanceof TypeMismatchException
                || ex instanceof MissingServletRequestParameterException
                || ex instanceof HandlerMethodValidationException) {
            return ProblemCode.INVALID_PARAMETER;
        }
        return ProblemCode.forStatus(statusCode.value());
    }

    private static @Nullable ResponseEntity<Object> problem(
            ProblemCode code, @Nullable String parameter, HttpHeaders headers, WebRequest request) {
        if (request instanceof ServletWebRequest servlet) {
            HttpServletResponse response = servlet.getResponse();
            if (response != null && response.isCommitted()) {
                return null;
            }
        }
        ProblemDetail body = Problems.of(code, parameter);
        return ResponseEntity.status(code.status()).headers(headers).body(body);
    }

    /**
     * The exception class and that of its root cause only: messages of Spring's exceptions may carry
     * request values.
     */
    private static void logFailure(Exception ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        log.atError()
                .setMessage("Request failed")
                .addKeyValue("exception", ex.getClass().getName())
                .addKeyValue("rootCause", root.getClass().getName())
                .log();
    }
}
