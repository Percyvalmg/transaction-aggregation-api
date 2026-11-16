package com.percyvalmasuku.txagg.mocks.admin;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** A body the emit endpoint cannot read is refused with a reason, like any other refusal. */
@RestControllerAdvice(assignableTypes = EmitController.class)
class EmitErrorHandler {

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<EmitController.EmitRefusal> unreadable() {
        return EmitController.refuse(
                "body must be a JSON object with source, customerId and an integer count");
    }
}
