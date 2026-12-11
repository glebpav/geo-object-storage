#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."

if [ -z "${SCHEDULER_TEST_JDBC_URL:-}" ]; then
    POSTGRES_PASSWORD=$(openssl rand -hex 24)
    export POSTGRES_PASSWORD
    database=$(docker run --rm -d --env POSTGRES_PASSWORD \
        -p 127.0.0.1::5432 postgres:18.6)
    trap 'docker stop "$database" >/dev/null' EXIT
    attempt=0
    until docker exec "$database" pg_isready -h 127.0.0.1 -U postgres >/dev/null; do
        attempt=$((attempt + 1))
        if [ "$attempt" -ge 60 ]; then
            echo "Timed out waiting for the control catalog test database" >&2
            exit 1
        fi
        sleep 1
    done
    address=$(docker port "$database" 5432/tcp)
    export SCHEDULER_TEST_JDBC_URL="jdbc:postgresql://$address/postgres"
    export SCHEDULER_TEST_DB_PASSWORD="$POSTGRES_PASSWORD"
fi

: "${SCHEDULER_TEST_DB_PASSWORD:?Set the password for the dedicated test database}"
./gradlew :apps:storage-control-service:test --rerun-tasks
