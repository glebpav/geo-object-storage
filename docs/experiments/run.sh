#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
GEO_EXPERIMENT_DIR="${1:-$PWD/docs/experiments/results}"
mkdir -p "$GEO_EXPERIMENT_DIR"
GEO_EXPERIMENT_DIR=$(cd "$GEO_EXPERIMENT_DIR" && pwd)
export GEO_EXPERIMENT_DIR
./gradlew :libraries:storage-client-sdk:test --tests '*SdkRoutingExperiment' --tests '*RoutingChangeExperiment' --tests '*DownloadRecoveryExperiment' \
    :apps:storage-policy-service:test --tests '*PolicyTraceExperiment' --rerun-tasks
