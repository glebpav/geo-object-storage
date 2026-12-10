#!/bin/bash
set -euo pipefail
topics=(catalog.events bucket.permissions model.jobs)
for region in ${REGIONS//,/ }; do topics+=("storage.commands.$region"); done
for topic in "${topics[@]}"; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$BOOTSTRAP" --create --if-not-exists \
    --topic "$topic" --partitions 3 --replication-factor "$REPLICAS" --config "min.insync.replicas=$MIN_ISR"
done
