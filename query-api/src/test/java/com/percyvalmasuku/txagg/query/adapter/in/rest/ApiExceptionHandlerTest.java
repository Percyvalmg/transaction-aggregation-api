package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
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
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();
    private final ServletWebRequest request =
            new ServletWebRequest(new MockHttpServletRequest("GET", "/transactions"), new MockHttpServletResponse());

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

    @Test
    void anInvalidParameterProblemNamesTheParameterAndNothingElseOfTheRequest() {
        ResponseEntity<Object> response = handler.invalidParameter(new InvalidParameterException("minAmount"), request);

        assertFixedProblem(response, ProblemCode.INVALID_PARAMETER);
        assertThat(((ProblemDetail) response.getBody()).getProperties())
                .containsExactly(Map.entry("parameter", "minAmount"));
    }

    @Test
    void anUnknownCategoryIsUnprocessableWithNoExtraMember() {
        ResponseEntity<Object> response = handler.unknownCategory(new UnknownCategoryException(), request);

        assertFixedProblem(response, ProblemCode.UNKNOWN_CATEGORY);
        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(((ProblemDetail) response.getBody()).getProperties()).isNullOrEmpty();
    }

    @Test
    void springsTypeMismatchOfAParameterNamesItWithoutItsValue() throws Exception {
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException(
                "s3cr3t", Integer.class, "limit", null, new NumberFormatException("s3cr3t"));

        ResponseEntity<Object> response = handler.handleException(mismatch, request);

        assertFixedProblem(response, ProblemCode.INVALID_PARAMETER);
        ProblemDetail body = (ProblemDetail) response.getBody();
        assertThat(body.getProperties()).containsExactly(Map.entry("parameter", "limit"));
        assertThat(body.toString()).doesNotContain("s3cr3t");
    }

    @Test
    void parameterOfNamesWhatSpringSaysAndOtherwiseNothing() {
        assertThat(ApiExceptionHandler.parameterOf(new MissingServletRequestParameterException("cursor", "String")))
                .isEqualTo("cursor");
        assertThat(ApiExceptionHandler.parameterOf(new IllegalStateException("x"))).isNull();
    }

    @Test
    void otherProblemsHaveNoParameterMember() {
        ResponseEntity<Object> response = handler.unexpected(new IllegalStateException("boom"), request);

        assertThat(((ProblemDetail) response.getBody()).getProperties()).isNullOrEmpty();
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

    private static void assertFixedProblem(ResponseEntity<Object> response, ProblemCode code) {
        assertThat(response.getStatusCode().value()).isEqualTo(code.status().value());
        ProblemDetail body = (ProblemDetail) response.getBody();
        assertThat(body.getType()).isEqualTo(URI.create(code.type()));
        assertThat(body.getTitle()).isEqualTo(code.title());
        assertThat(body.getDetail()).isEqualTo(code.detail());
    }
}
