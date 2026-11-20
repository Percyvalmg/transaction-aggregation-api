package com.percyvalmasuku.txagg.query.adapter.in.rest;

import java.util.Objects;

/**
 * A query parameter is malformed or out of range; answered with {@link ProblemCode#INVALID_PARAMETER}
 * and a {@code parameter} member naming it. Its message names the parameter only, never the value
 * sent.
 */
public class InvalidParameterException extends RuntimeException {

    private final String parameter;

    /** @param parameter the name of the parameter as the API defines it, never a value sent */
    public InvalidParameterException(String parameter) {
        super("invalid query parameter: " + Objects.requireNonNull(parameter, "parameter"));
        this.parameter = parameter;
    }

    /** The name of the refused parameter, as the API defines it. */
    public String parameter() {
        return parameter;
    }
}
