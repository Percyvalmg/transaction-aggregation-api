package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class ProblemErrorControllerTest {

    private final ProblemErrorController controller = new ProblemErrorController();

    @ParameterizedTest
    @CsvSource({"400, bad-request", "401, unauthenticated", "404, not-found", "413, bad-request",
        "500, internal-error", "503, service-unavailable"})
    void anErrorDispatchIsAnsweredWithTheCodeOfItsStatus(int status, String code) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setDispatcherType(DispatcherType.ERROR);
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, status);

        assertProblem(controller.error(request), code);
    }

    @Test
    void anErrorDispatchWithoutStatusIsNotFound() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setDispatcherType(DispatcherType.ERROR);

        assertProblem(controller.error(request), "not-found");
    }

    @Test
    void aDirectRequestForTheErrorPathIsNotFoundWhateverItsAttributes() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);

        assertProblem(controller.error(request), "not-found");
    }

    private static void assertProblem(ResponseEntity<ProblemDetail> response, String code) {
        ProblemCode expected = ProblemCode.valueOf(code.toUpperCase().replace('-', '_'));
        assertThat(response.getStatusCode().value()).isEqualTo(expected.status().value());
        assertThat(response.getBody().getType()).isEqualTo(URI.create("urn:txagg:problem:" + code));
        assertThat(response.getBody().getDetail()).isEqualTo(expected.detail());
    }
}
