#!/bin/sh
set -eu
target=${RECOVERY_TARGET_NAME:-after_second_receipt}
case "$target" in ''|*[!a-zA-Z0-9_]*) echo "Invalid restore point" >&2; exit 2 ;; esac
data=/restore/catalog
if [ ! -s "$data/PG_VERSION" ]; then
    install -d -o postgres -g postgres -m 700 "$data"
    cp -a /evidence/base/. "$data/"
    printf "%s\n" "restore_command = 'cp /evidence/wal/%f %p'" "recovery_target_name = '$target'" \
        "recovery_target_action = 'promote'" "archive_mode = off" >> "$data/postgresql.auto.conf"
    touch "$data/recovery.signal"
    chown -R postgres:postgres "$data"
fi
exec gosu postgres postgres -D "$data"
