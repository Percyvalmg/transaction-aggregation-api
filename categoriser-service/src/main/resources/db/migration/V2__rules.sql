-- The global categorisation rules (AD-6, AD-7) and their version.
--
-- category_code has no foreign key to category: on a fresh schema Flyway runs this versioned
-- migration before the repeatable taxonomy seed, so category is still empty here. Instead
-- JdbcRulesetRepository refuses to start on a rule whose category is not in category, and
-- RulesMigrationIT checks every rule against the taxonomy.
--
-- A later migration that changes mcc_mapping or keyword_rule needs no step of its own to raise the
-- version: the triggers at the end raise it by one in every transaction that changes either table.

create table ruleset_version (
    singleton boolean primary key default true,
    version   integer not null,
    -- The transaction that last raised the version, so that one transaction raises it only once.
    raised_in xid8,
    constraint ruleset_version_singleton_ck check (singleton),
    constraint ruleset_version_version_ck check (version > 0)
);

insert into ruleset_version (version) values (1);

-- A merchant category code is a four-character string: 0742 is not 742.
create table mcc_mapping (
    mcc           text          primary key,
    category_code taxonomy_code not null,
    constraint mcc_mapping_mcc_ck check (mcc ~ '^[0-9]{4}$')
);

-- Keywords match whole words in any letter case; they are stored in lower case so that two rules
-- can never differ by case alone. The larger the priority, the earlier the rule is tried.
create table keyword_rule (
    keyword       text          primary key,
    category_code taxonomy_code not null,
    priority      integer       not null,
    constraint keyword_rule_keyword_ck check (keyword ~ '^[a-z0-9]+( [a-z0-9]+)*$'),
    constraint keyword_rule_priority_uk unique (priority)
);

-- Each category is named once (each literal once): its codes are unnested.
insert into mcc_mapping (mcc, category_code)
select unnest(m.mccs), m.category_code
from (values
    ('STOCK_AND_SUPPLIES',         array['5099', '5111', '5199', '5300']),
    ('UTILITIES',                  array['4900']),
    ('TELECOMS_AND_INTERNET',      array['4812', '4814', '4816', '4899']),
    ('FUEL_AND_TRANSPORT',         array['4111', '4121', '4784', '5541', '5542', '5983']),
    ('VEHICLE_AND_EQUIPMENT',      array['5200', '5251', '5533', '7531', '7538', '7542']),
    ('SOFTWARE_AND_SUBSCRIPTIONS', array['5734', '5817', '5818']),
    ('MARKETING_AND_ADVERTISING',  array['7311']),
    ('PROFESSIONAL_SERVICES',      array['0742', '8111', '8931', '8999']),
    ('INSURANCE',                  array['6300']),
    ('TRAVEL_AND_ENTERTAINMENT',   array['4511', '4722', '5812', '5813', '5814', '7011', '7512']),
    ('TAX_AND_LEVIES',             array['9311']),
    ('CASH_WITHDRAWALS_AND_DEPOSITS', array['6010', '6011'])
) as m (category_code, mccs);

-- Rows run from the highest priority down. A row's keywords take the row's priority less their
-- position in the row, so "fee" (899) is tried before "rental" (499): "Terminal rental fee" is a
-- bank fee, not rent.
insert into keyword_rule (keyword, category_code, priority)
select k.keyword, r.category_code, r.priority - k.position::integer
from (values
    (1100, 'TRANSFERS',                     array['own account', 'inter account']),
    (1000, 'TAX_AND_LEVIES',                array['sars', 'vat', 'paye', 'uif']),
    (900,  'BANK_FEES_AND_INTEREST',        array['fee', 'fees', 'bank charges', 'interest charged']),
    (800,  'LOAN_REPAYMENTS',               array['loan', 'instalment']),
    (700,  'PAYROLL_AND_WAGES',             array['salary', 'salaries', 'wages', 'payroll']),
    (600,  'OTHER_INCOME',                  array['interest received', 'dividend']),
    (500,  'RENT_AND_PREMISES',             array['rent', 'rental', 'rentals', 'lease']),
    (400,  'UTILITIES',                     array['electricity', 'water', 'municipal', 'municipality']),
    (300,  'INSURANCE',                     array['insurance', 'insurer']),
    (280,  'TELECOMS_AND_INTERNET',         array['airtime', 'fibre', 'internet']),
    (260,  'SOFTWARE_AND_SUBSCRIPTIONS',    array['subscription', 'software']),
    (240,  'MARKETING_AND_ADVERTISING',     array['advertising', 'marketing']),
    (220,  'PROFESSIONAL_SERVICES',         array['accounting', 'audit', 'legal', 'attorneys']),
    (200,  'CASH_WITHDRAWALS_AND_DEPOSITS', array['cash voucher', 'atm', 'cash withdrawal', 'cash deposit']),
    (150,  'FUEL_AND_TRANSPORT',            array['fuel', 'toll', 'tolls']),
    (120,  'STOCK_AND_SUPPLIES',            array['wholesale', 'supplier', 'stock']),
    (100,  'SALES_REVENUE',                 array['settlement', 'counter sale', 'customer payment'])
) as r (priority, category_code, keywords)
cross join lateral unnest(r.keywords) with ordinality as k (keyword, position);

-- search_path is fixed to this schema, so a change made under any search path raises the version.
create function raise_ruleset_version() returns trigger
language plpgsql set search_path from current as $$
begin
    update ruleset_version
       set version = version + 1, raised_in = pg_current_xact_id()
     where raised_in is distinct from pg_current_xact_id();
    return null;
end;
$$;

-- Created after the rows above, so the seed itself leaves the version at 1.
create trigger mcc_mapping_raises_ruleset_version
    after insert or update or delete on mcc_mapping
    for each row execute function raise_ruleset_version();

create trigger mcc_mapping_truncate_raises_ruleset_version
    after truncate on mcc_mapping
    for each statement execute function raise_ruleset_version();

create trigger keyword_rule_raises_ruleset_version
    after insert or update or delete on keyword_rule
    for each row execute function raise_ruleset_version();

create trigger keyword_rule_truncate_raises_ruleset_version
    after truncate on keyword_rule
    for each statement execute function raise_ruleset_version();
