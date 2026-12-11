#!/bin/sh
# Restore an independent copy from a base backup plus archived WAL to a named restore point.
set -eu
cd "$(dirname "$0")"
./configure.sh
project="geo-catalog-pitr-$(date -u +%Y%m%d%H%M%S)-$$"
compose() { docker compose -p "$project" -f compose.yaml -f compose.backup-test.yaml "$@"; }
trap 'compose stop catalog-primary restored >/dev/null' EXIT
compose up -d --wait catalog-primary
compose exec -T --user root catalog-primary install -d -o postgres -g postgres -m 700 /evidence/wal /evidence/base
sql() { compose exec -T "$1" psql -XqAt -U postgres -d catalog -v ON_ERROR_STOP=1 -c "$2"; }
sql catalog-primary "CREATE TABLE recovery_receipt(id int primary key); INSERT INTO recovery_receipt VALUES(1);"
compose exec -T --user postgres catalog-primary pg_basebackup -D /evidence/base --wal-method=stream --checkpoint=fast
sql catalog-primary "INSERT INTO recovery_receipt VALUES(2)"
sql catalog-primary "SELECT pg_create_restore_point('after_second_receipt')"
sql catalog-primary "INSERT INTO recovery_receipt VALUES(3)"
segment=$(sql catalog-primary "SELECT pg_walfile_name(pg_current_wal_lsn())")
sql catalog-primary "SELECT pg_switch_wal()"
for attempt in $(seq 1 90); do
    if compose exec -T catalog-primary test -s "/evidence/wal/$segment"; then break; fi
    sleep 1
done
compose exec -T catalog-primary test -s "/evidence/wal/$segment"
compose up -d --wait restored
for attempt in $(seq 1 50); do
    if [ "$(sql restored 'SELECT pg_is_in_recovery()')" = f ]; then break; fi
    sleep 1
done
[ "$(sql restored "SELECT string_agg(id::text,',' ORDER BY id) FROM recovery_receipt")" = 1,2 ]
[ "$(sql catalog-primary "SELECT string_agg(id::text,',' ORDER BY id) FROM recovery_receipt")" = 1,2,3 ]
echo "Standalone restored catalog contains receipts 1,2; original contains 1,2,3. Project $project."
