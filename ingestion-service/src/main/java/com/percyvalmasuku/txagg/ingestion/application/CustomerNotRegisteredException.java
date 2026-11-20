package com.percyvalmasuku.txagg.ingestion.application;

/** A sync was requested for a customer who is not in the customer registry; nothing was created. */
public class CustomerNotRegisteredException extends RuntimeException {

    public CustomerNotRegisteredException() {
        super("the customer is not registered");
    }
}
