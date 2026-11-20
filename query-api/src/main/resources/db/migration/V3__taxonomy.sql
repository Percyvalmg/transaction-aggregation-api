-- The query-api copy of the category taxonomy (AD-8, ADR 0009). The rows are not written here: the
-- repeatable Java migration TaxonomySeed copies them from contracts' taxonomy/category-taxonomy.json,
-- and again whenever that file changes. position keeps the file's display order.
create table category_group (
    code     text    primary key,
    name     text    not null,
    position integer not null,
    constraint category_group_code_ck check (code ~ '^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$'),
    constraint category_group_name_ck check (name ~ '\S')
);

create table category (
    code                text    primary key,
    group_code          text    not null references category_group (code),
    name                text    not null,
    excluded_from_spend boolean not null,
    position            integer not null,
    constraint category_code_ck check (code ~ '^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$'),
    constraint category_name_ck check (name ~ '\S')
);
