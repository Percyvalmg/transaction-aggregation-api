package com.percyvalmasuku.txagg.query.adapter.in.rest;

/**
 * The category code of a request is not in the taxonomy; answered with
 * {@link ProblemCode#UNKNOWN_CATEGORY}. Its message never repeats the code sent.
 */
public class UnknownCategoryException extends RuntimeException {

    public UnknownCategoryException() {
        super("category code not in the taxonomy");
    }
}
