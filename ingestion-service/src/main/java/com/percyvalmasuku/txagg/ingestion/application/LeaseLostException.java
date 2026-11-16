package com.percyvalmasuku.txagg.ingestion.application;

/**
 * A unit tried to advance a cursor it no longer holds, or from a position it is no longer at. The
 * page is rolled back; the unit that now holds the cursor fetches it again.
 */
public class LeaseLostException extends RuntimeException {

    public LeaseLostException(String message) {
        super(message);
    }
}
