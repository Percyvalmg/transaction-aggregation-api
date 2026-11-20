-- Categorised transactions in the read model (Story 3.4, AD-6, AD-8). A category code is one of the
-- taxonomy copy: codes are never removed, so a code query-api does not know yet (a categoriser on a
-- newer taxonomy file) fails the write and is retried, never stored without a name. A rule set's
-- version is positive, and a transaction categorised by the rules always carries one.
alter table read_transaction
    add constraint read_transaction_category_fk
        foreign key (category_code) references category (code),
    add constraint read_transaction_ruleset_version_ck
        check (ruleset_version > 0),
    add constraint read_transaction_categorised_ruleset_ck
        check (categorisation_status <> 'CATEGORISED' or ruleset_version is not null);
