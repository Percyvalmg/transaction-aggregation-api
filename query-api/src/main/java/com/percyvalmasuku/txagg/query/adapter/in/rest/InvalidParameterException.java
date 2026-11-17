package com.percyvalmasuku.txagg.query.adapter.in.rest;

/**
 * A query parameter is malformed or out of range; answered with {@link ProblemCode#INVALID_PARAMETER}.
 * Its message names the parameter only, never the value sent.
 */
public class InvalidParameterException extends RuntimeException {

    public InvalidParameterException(String parameter) {
        super("invalid query parameter: " + parameter);
    }
}
