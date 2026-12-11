#!/bin/sh
# Run in its own named Compose project; each invocation creates its own bucket and test revision.
set -eu
cd "$(dirname "$0")/../.."
results=${1:-"$PWD/docs/experiments/results"}
mkdir -p "$results"
./deploy/compose/configure.sh
./gradlew :apps:identity-service:bootJar :apps:storage-control-service:bootJar \
    :apps:regional-storage-service:bootJar :apps:storage-policy-service:bootJar
runtime=eclipse-temurin:25-jre
docker image inspect "$runtime" >/dev/null 2>&1 || docker pull "$runtime"
for app in identity control region policy; do
    docker tag "$runtime" "geo-object-storage/experiment-$app:java25"
done
compose() {
    docker compose -p geo-policy-experiment -f deploy/compose/compose.yaml \
        -f deploy/compose/compose.policy-experiment.yaml "$@"
}
compose up -d --no-build control regional-a identity-public policy
# Resolve the current upstream addresses even after a previous JVM container was re-created.
compose restart control regional-a identity-public
python3 docs/experiments/measure-stack.py "$results"
python3 deploy/compose/verify-scheduling.py --solo --project geo-policy-experiment \
    --lose-test-copy --report "$results/sole-copy-loss.json"
python3 deploy/compose/verify-policy-worker-crash.py --report "$results/policy-worker-crash.json"
