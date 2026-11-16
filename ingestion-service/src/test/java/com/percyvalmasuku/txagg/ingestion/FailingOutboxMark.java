package com.percyvalmasuku.txagg.ingestion;

/**
 * A test-only trigger, installed by the superuser, that makes every {@code update} of an outbox row
 * fail: the relay's events are acknowledged, then marking them published fails, as when the
 * service is killed between the two. Closing it removes the trigger for the next batch.
 */
final class FailingOutboxMark implements AutoCloseable {

    private final IngestionDatabase database;

    private FailingOutboxMark(IngestionDatabase database) {
        this.database = database;
    }

    static FailingOutboxMark on(IngestionDatabase database) throws Exception {
        database.asAdmin("""
                create or replace function ingestion.it_fail_outbox_mark() returns trigger language plpgsql as $$
                begin
                  raise exception 'injected outbox mark failure';
                end $$""");
        database.asAdmin("""
                create trigger it_fail_outbox_mark before update on ingestion.outbox
                for each row execute function ingestion.it_fail_outbox_mark()""");
        return new FailingOutboxMark(database);
    }

    @Override
    public void close() throws Exception {
        database.asAdmin("drop trigger if exists it_fail_outbox_mark on ingestion.outbox");
        database.asAdmin("drop function if exists ingestion.it_fail_outbox_mark()");
    }
}
