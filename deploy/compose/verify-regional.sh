#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
./deploy/compose/configure.sh
compose() {
    docker compose -p geo-storage-regional-contract \
        -f deploy/compose/compose.yaml -f deploy/compose/compose.regional-test.yaml "$@"
}
compose up -d --wait regional-db-a s3-a
# Each run uses fresh UUIDs in this dedicated project; the same volumes may be used on retry.
trap 'compose stop regional-db-a s3-a >/dev/null' EXIT
export GEO_CONTRACT_JDBC="jdbc:postgresql://$(compose port regional-db-a 5432)/regional"
export GEO_CONTRACT_S3="http://$(compose port s3-a 8333)"
export GEO_CONTRACT_DB_PASSWORD_FILE="$PWD/deploy/compose/.local/regional-a-db-app"
export GEO_CONTRACT_STORE_SECRET_FILE="$PWD/deploy/compose/.local/a-s3-secret"
./gradlew :apps:regional-storage-service:test --tests '*RegionalMultipartContractTest' \
    --tests '*RecoveredCopyContractTest' --rerun-tasks
