package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.ingestion.application.SyncCoolingDownException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.accept.InvalidApiVersionException;
import org.springframework.web.accept.MissingApiVersionException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();
    private final ServletWebRequest request =
            new ServletWebRequest(new MockHttpServletRequest("GET", "/syncs"), new MockHttpServletResponse());

    @Test
    void versionExceptionsAreUnsupportedApiVersion() {
        assertThat(ApiExceptionHandler.codeFor(new InvalidApiVersionException("2"), HttpStatus.BAD_REQUEST))
                .isEqualTo(ProblemCode.UNSUPPORTED_API_VERSION);
        assertThat(ApiExceptionHandler.codeFor(new MissingApiVersionException(), HttpStatus.BAD_REQUEST))
                .isEqualTo(ProblemCode.UNSUPPORTED_API_VERSION);
    }

    @Test
    void aTypeMismatchIsAnInvalidParameter() {
        assertThat(ApiExceptionHandler.codeFor(new TypeMismatchException("x", Integer.class), HttpStatus.BAD_REQUEST))
                .isEqualTo(ProblemCode.INVALID_PARAMETER);
    }

    @ParameterizedTest
    @CsvSource({"415, UNSUPPORTED_MEDIA_TYPE", "503, SERVICE_UNAVAILABLE", "405, METHOD_NOT_ALLOWED",
        "406, NOT_ACCEPTABLE", "404, NOT_FOUND", "413, BAD_REQUEST", "418, BAD_REQUEST", "400, BAD_REQUEST",
        "500, INTERNAL_ERROR", "502, INTERNAL_ERROR", "504, INTERNAL_ERROR"})
    void otherExceptionsAreMappedByStatus(int status, ProblemCode code) {
        assertThat(ApiExceptionHandler.codeFor(
                        new ResponseStatusException(HttpStatusCode.valueOf(status)), HttpStatusCode.valueOf(status)))
                .isEqualTo(code);
    }

    @Test
    void springsOwnExceptionsGetTheFixedBodyOfTheirCode() throws Exception {
        ResponseEntity<Object> response = handler.handleException(
                new HttpMediaTypeNotSupportedException(MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)),
                request);

        assertFixedProblem(response, ProblemCode.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    void anUnexpectedExceptionIsAnInternalErrorWithTheFixedDetail() {
        ResponseEntity<Object> response = handler.unexpected(new IllegalStateException("secret value 42"), request);

        assertFixedProblem(response, ProblemCode.INTERNAL_ERROR);
        assertThat(((ProblemDetail) response.getBody()).getDetail()).doesNotContain("secret");
    }

    @Test
    void aDatabaseOutageIsServiceUnavailable() {
        assertFixedProblem(handler.unexpected(new CannotGetJdbcConnectionException("down"), request),
                ProblemCode.SERVICE_UNAVAILABLE);
        assertFixedProblem(handler.unexpected(new DataAccessResourceFailureException("down"), request),
                ProblemCode.SERVICE_UNAVAILABLE);
        assertFixedProblem(handler.unexpected(new QueryTimeoutException("slow"), request),
                ProblemCode.SERVICE_UNAVAILABLE);
    }

    @ParameterizedTest
    @CsvSource({"PT49.8S, 50", "PT50S, 50", "PT0.001S, 1", "PT59.000000001S, 60"})
    void insideTheCooldownTheAnswerIsTooManyRequestsWithRetryAfterInWholeSecondsRoundedUp(
            Duration remaining, String retryAfter) {
        ResponseEntity<Object> response = handler.coolingDown(new SyncCoolingDownException(remaining), request);

        assertFixedProblem(response, ProblemCode.TOO_MANY_REQUESTS);
        assertThat(response.getStatusCode().value()).isEqualTo(429);
        assertThat(response.getHeaders().get(HttpHeaders.RETRY_AFTER)).containsExactly(retryAfter);
    }

    @Test
    void aCooldownThatHasRunOutCannotBeReported() {
        assertThatThrownBy(() -> new SyncCoolingDownException(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertFixedProblem(ResponseEntity<Object> response, ProblemCode code) {
        assertThat(response.getStatusCode().value()).isEqualTo(code.status().value());
        ProblemDetail body = (ProblemDetail) response.getBody();
        assertThat(body.getType()).isEqualTo(URI.create(code.type()));
        assertThat(body.getTitle()).isEqualTo(code.title());
        assertThat(body.getDetail()).isEqualTo(code.detail());
    }
}
