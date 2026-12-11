#!/bin/sh
# Record acknowledgements across a broker/controller outage on a fresh quorum.
set -eu
cd "$(dirname "$0")"
./configure.sh
project="geo-kafka-recovery-$(date -u +%Y%m%d%H%M%S)-$$"
compose() { docker compose -p "$project" -f compose.yaml -f compose.demo.yaml -f compose.probes.yaml "$@"; }
trap 'compose stop kafka-a kafka-b kafka-c >/dev/null' EXIT
(cd ../.. && ./gradlew :apps:regional-storage-service:stageProbeClasspath)
compose up -d --wait kafka-a kafka-b kafka-c
group=$(uuidgen)
round() { compose run --rm --no-deps probe com.diploma.storage.probes.BrokerFailureProbe "$group" "$1"; }
round 1
compose stop kafka-a
round 2
compose up -d --wait kafka-a
round 3
