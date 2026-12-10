#!/bin/sh
set -eu
export GEO_DB_PASSWORD="$(cat /run/secrets/db-app)"
psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -v ON_ERROR_STOP=1 <<'SQL'
\getenv app_password GEO_DB_PASSWORD
CREATE ROLE geo_app LOGIN PASSWORD :'app_password';
SELECT format('ALTER DATABASE %I OWNER TO geo_app', current_database()) \gexec
SQL
unset GEO_DB_PASSWORD

if [ "${CATALOG_REPLICATION:-false}" = true ]; then
    export GEO_REPLICATION_PASSWORD="$(cat /run/secrets/replication-password)"
    psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -v ON_ERROR_STOP=1 <<'SQL'
\getenv replication_password GEO_REPLICATION_PASSWORD
CREATE ROLE geo_replication REPLICATION LOGIN PASSWORD :'replication_password';
SQL
    printf '%s\n' 'host replication geo_replication all scram-sha-256' >> "$PGDATA/pg_hba.conf"
    # The temporary initdb server has finished all SQL. Apply this on the final server.
    printf '%s\n' "synchronous_standby_names = 'FIRST 1 (catalog_standby)'" >> "$PGDATA/postgresql.conf"
fi
