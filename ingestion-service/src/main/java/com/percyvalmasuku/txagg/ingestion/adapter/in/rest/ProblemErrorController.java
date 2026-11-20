package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Replaces Spring Boot's error page: an error raised outside MVC and sent to the container's error
 * path is answered as a problem too, by its status.
 */
@Hidden
@RestController
public class ProblemErrorController implements ErrorController {

    // The error dispatch keeps the failed request's method, so every method a caller can send is
    // answered here. The application keeps Spring Boot's default error path.
    @RequestMapping(
            path = "/error",
            method = {
                RequestMethod.GET, RequestMethod.HEAD, RequestMethod.POST, RequestMethod.PUT,
                RequestMethod.PATCH, RequestMethod.DELETE, RequestMethod.OPTIONS
            })
    ResponseEntity<ProblemDetail> error(HttpServletRequest request) {
        Object status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        // Asked for directly, the error path is just a path that serves nothing.
        ProblemCode code = request.getDispatcherType() == DispatcherType.ERROR && status instanceof Integer value
                ? ProblemCode.forStatus(value)
                : ProblemCode.NOT_FOUND;
        return ResponseEntity.status(code.status()).body(Problems.of(code));
    }
}
