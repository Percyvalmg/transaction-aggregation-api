package com.percyvalmasuku.txagg.ingestion;

/**
 * A test-only trigger, installed by the superuser, that makes the insert of one source
 * transaction id fail: a store failure in the middle of a page.
 */
final class FailingInsert implements AutoCloseable {

    private final IngestionDatabase database;

    private FailingInsert(IngestionDatabase database) {
        this.database = database;
    }

    static FailingInsert on(IngestionDatabase database, String sourceTxnId) throws Exception {
        if (!sourceTxnId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException(sourceTxnId);
        }
        database.asAdmin("""
                create or replace function ingestion.it_fail_insert() returns trigger language plpgsql as $$
                begin
                  if new.source_txn_id = '%s' then
                    raise exception 'injected store failure';
                  end if;
                  return new;
                end $$""".formatted(sourceTxnId));
        database.asAdmin("""
                create trigger it_fail_insert before insert on ingestion.canonical_transaction
                for each row execute function ingestion.it_fail_insert()""");
        return new FailingInsert(database);
    }

    @Override
    public void close() throws Exception {
        database.asAdmin("drop trigger if exists it_fail_insert on ingestion.canonical_transaction");
        database.asAdmin("drop function if exists ingestion.it_fail_insert()");
    }
}
