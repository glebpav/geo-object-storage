#!/bin/sh
# Exercise a real fenced promotion on an isolated, fresh Compose project.
set -eu
cd "$(dirname "$0")"
./configure.sh
project="geo-catalog-failover-$(date -u +%Y%m%d%H%M%S)-$$"
demo() { docker compose -p "$project" -f compose.yaml -f compose.demo.yaml "$@"; }
switched() { docker compose -p "$project" -f compose.yaml -f compose.demo.yaml -f compose.failover.yaml "$@"; }
trap 'switched stop catalog-primary catalog-standby >/dev/null' EXIT
demo up -d --wait catalog-standby
sql() { demo exec -T "$1" psql -XqAt -v ON_ERROR_STOP=1 -U postgres -d catalog -c "$2"; }
wait_sql() {
    for attempt in $(seq 1 90); do
        result=$(sql "$1" "$2" 2>/dev/null || true)
        [ "$result" != "$3" ] || return 0
        sleep 1
    done
    echo "Timed out waiting for $1 to reach expected result $3" >&2
    return 1
}
sync_state="SELECT sync_state FROM pg_stat_replication WHERE application_name='catalog_standby'"
wait_sql catalog-primary "$sync_state" sync
sql catalog-primary "CREATE TABLE failover_receipt(id int primary key); INSERT INTO failover_receipt VALUES(1);"
wait_sql catalog-standby "SELECT count(*) FROM failover_receipt" 1
old=$(demo ps -q catalog-primary)
demo stop catalog-primary
[ "$(docker inspect --format '{{.State.Status}}' "$old")" = exited ]
[ "$(docker inspect --format '{{.HostConfig.RestartPolicy.Name}}' "$old")" = no ]
[ "$(sql catalog-standby 'SELECT pg_promote(true,60)')" = t ]
[ "$(sql catalog-standby 'SELECT pg_is_in_recovery()')" = f ]
[ "$(sql catalog-standby 'SELECT count(*) FROM failover_receipt')" = 1 ]
switched up -d --no-deps --wait catalog-primary
wait_sql catalog-standby "$sync_state" sync
[ "$(sql catalog-primary 'SELECT pg_is_in_recovery()')" = t ]
sql catalog-standby "INSERT INTO failover_receipt VALUES(2)"
wait_sql catalog-primary "SELECT count(*) FROM failover_receipt" 2
echo "Committed receipt survived promotion. Replacement standby is synchronous and has both receipts. Project $project."
