#!/bin/sh
set -eu
cd "$(dirname "$0")"
./configure.sh
project=${PROBE_PROJECT:-geo-storage-acceptance}
compose() {
    docker compose -p "$project" -f compose.yaml -f compose.demo.yaml -f compose.probes.yaml "$@"
}
(cd ../.. && ./gradlew :apps:regional-storage-service:stageProbeClasspath)
compose config -q
compose up -d --wait catalog-standby regional-db-a regional-db-b regional-db-c identity-db s3-a s3-b s3-c kafka-init
deadline=30
until compose exec -T catalog-primary psql -U postgres -d catalog -Atc \
    "select sync_state from pg_stat_replication where application_name='catalog_standby'" | grep -qx sync; do
    [ "$deadline" -gt 0 ] || exit 1
    deadline=$((deadline - 1))
    sleep 1
done
compose exec -T catalog-standby psql -U postgres -d catalog -Atc \
    "select pg_is_in_recovery() and current_setting('transaction_read_only')='on'" | grep -qx t
compose run --rm --no-deps probe com.diploma.storage.probes.ShareGroupProbe
token=$(uuidgen)
compose run --rm --no-deps probe com.diploma.storage.probes.ObjectStoreProbe prepare "$token"
# Only recreate the probe project's B container; its persistent volume is reused.
compose up -d --wait --no-deps --force-recreate s3-b
compose run --rm --no-deps probe com.diploma.storage.probes.ObjectStoreProbe verify "$token"
