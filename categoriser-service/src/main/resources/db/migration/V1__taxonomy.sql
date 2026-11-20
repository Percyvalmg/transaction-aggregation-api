-- The categoriser's copy of the category taxonomy (AD-2, AD-8). The rows are not written here: the
-- repeatable Java migration TaxonomySeed copies them from contracts' taxonomy/category-taxonomy.json,
-- and again whenever that file changes. position keeps the file's order.
create domain taxonomy_code as text
    constraint taxonomy_code_ck check (value ~ '^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$');

create domain display_name as text
    constraint display_name_ck check (value ~ '\S');

create table category_group (
    code     taxonomy_code primary key,
    name     display_name  not null,
    position integer       not null
);

create table category (
    code                taxonomy_code primary key,
    group_code          taxonomy_code not null references category_group (code),
    name                display_name  not null,
    excluded_from_spend boolean       not null,
    position            integer       not null
);
