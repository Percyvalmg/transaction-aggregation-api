package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

/** No sync of the caller's has the requested id: unknown, malformed or another customer's. */
public class SyncNotFoundException extends RuntimeException {

    public SyncNotFoundException() {
        super("no such sync");
    }
}
