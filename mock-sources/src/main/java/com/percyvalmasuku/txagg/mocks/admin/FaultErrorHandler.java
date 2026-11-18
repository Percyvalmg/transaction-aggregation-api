package com.percyvalmasuku.txagg.mocks.admin;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** A body the fault endpoint cannot read, or one not sent as JSON, is refused with a reason, like any other refusal. */
@RestControllerAdvice(assignableTypes = FaultController.class)
class FaultErrorHandler {

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<Object> unreadable() {
        return EmitController.refuse(
                "body must be a JSON object with latencyMs, hang, errorRate and failNext");
    }
}
