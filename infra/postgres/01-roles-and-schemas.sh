#!/bin/sh
# The only definition of database roles and schemas (AD-2). The PostgreSQL image runs it once, on
# an empty data directory; compose and every integration test mount this same file.
#
# One login role and one schema per service, plus one for Apicurio Registry's SQL storage. Each role
# owns its schema and has no privilege on any other schema or on "public". Passwords come from the
# environment and have no default.
set -eu

: "${INGESTION_DB_PASSWORD:?INGESTION_DB_PASSWORD must be set}"
: "${CATEGORISER_DB_PASSWORD:?CATEGORISER_DB_PASSWORD must be set}"
: "${QUERY_DB_PASSWORD:?QUERY_DB_PASSWORD must be set}"
: "${REGISTRY_DB_PASSWORD:?REGISTRY_DB_PASSWORD must be set}"

psql --set ON_ERROR_STOP=1 \
     --username "$POSTGRES_USER" \
     --dbname "$POSTGRES_DB" \
     --set ingestion_password="$INGESTION_DB_PASSWORD" \
     --set categoriser_password="$CATEGORISER_DB_PASSWORD" \
     --set query_password="$QUERY_DB_PASSWORD" \
     --set registry_password="$REGISTRY_DB_PASSWORD" <<'SQL'
REVOKE ALL ON SCHEMA public FROM PUBLIC;
REVOKE ALL ON DATABASE :"DBNAME" FROM PUBLIC;

CREATE ROLE ingestion LOGIN PASSWORD :'ingestion_password';
CREATE ROLE categoriser LOGIN PASSWORD :'categoriser_password';
CREATE ROLE query LOGIN PASSWORD :'query_password';
-- Apicurio Registry's own tables; its default search path ("$user") finds the schema below.
CREATE ROLE registry LOGIN PASSWORD :'registry_password';

GRANT CONNECT ON DATABASE :"DBNAME" TO ingestion, categoriser, query, registry;

CREATE SCHEMA ingestion AUTHORIZATION ingestion;
CREATE SCHEMA categoriser AUTHORIZATION categoriser;
CREATE SCHEMA query AUTHORIZATION query;
CREATE SCHEMA registry AUTHORIZATION registry;
SQL
