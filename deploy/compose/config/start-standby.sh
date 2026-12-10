#!/bin/sh
set -eu
if [ "$(id -u)" = 0 ]; then
    mkdir -p "$PGDATA"
    chown postgres:postgres "$PGDATA"
    chmod 700 "$PGDATA"
    exec gosu postgres "$0"
fi
umask 077
upstream=${REPLICATION_UPSTREAM:-catalog-primary}
password=$(cat /run/secrets/replication-password)
printf '%s:5432:replication:geo_replication:%s\n' "$upstream" "$password" > /tmp/standby.pgpass
unset password
if [ ! -s "$PGDATA/PG_VERSION" ]; then
    # pg_basebackup cleans up its own partial destination on error.
    pg_basebackup --dbname="host=$upstream user=geo_replication application_name=catalog_standby passfile=/tmp/standby.pgpass" \
        --pgdata="$PGDATA" --wal-method=stream --write-recovery-conf --checkpoint=fast
fi
exec postgres -D "$PGDATA"
