-- RulesMigrationIT only: a later migration that changes the rules, written as a real one would be,
-- with no step of its own for the version.
insert into mcc_mapping (mcc, category_code) values ('5945', 'STOCK_AND_SUPPLIES');
delete from keyword_rule where keyword = 'dividend';
