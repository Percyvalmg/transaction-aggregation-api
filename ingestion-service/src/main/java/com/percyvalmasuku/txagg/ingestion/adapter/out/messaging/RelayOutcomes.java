package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

/**
 * Where the relay reports, by count only, the rows each batch published and the rows of each batch
 * that failed and stay pending for the next one.
 */
public interface RelayOutcomes {

    /** Counts nothing. */
    RelayOutcomes NONE = new RelayOutcomes() {
        @Override
        public void published(int rows) {
            // Nothing is counted.
        }

        @Override
        public void failed(int rows) {
            // Nothing is counted.
        }
    };

    /** A batch committed: {@code rows} events acknowledged and marked published. */
    void published(int rows);

    /** A batch rolled back: its {@code rows} stay pending. */
    void failed(int rows);
}
