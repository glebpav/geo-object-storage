#!/bin/sh
# An external incident fence survives a catalog rollback. Missing or unreadable state closes startup.
set -eu
if [ "$(cat /run/catalog-fence/mode 2>/dev/null || true)" != OPEN ]; then
    echo "Catalog recovery hold: application startup is closed." >&2
    exit 78
fi
if [ -n "${GEO_CATALOG_WRITER:-}" ] && [ "$(cat /run/catalog-fence/writer 2>/dev/null || true)" != "$GEO_CATALOG_WRITER" ]; then
    echo "Catalog recovery hold: configured writer differs from the admitted database service." >&2
    exit 78
fi
exec "$@"
