#!/bin/sh
set -eu
umask 077
spool=/tmp/geo-transfer
if [ -L "$spool" ]; then
    echo "Transfer directory must be owned by this container." >&2
    exit 1
fi
mkdir -p "$spool"
# This entrypoint starts the only JVM in the container. Its predecessor has exited,
# so none of these unpublished, local transfer buffers can still have a writer.
find "$spool" -maxdepth 1 -type f -user "$(id -u)" \
    \( -name 'geo-incoming-*.part' -o -name 'geo-placement-*.part' \
       -o -name 'geo-part-*.part' -o -name 'geo-probe-*.part' \) -delete
exec java -Djava.io.tmpdir="$spool" -jar /app/service.jar "$@"
