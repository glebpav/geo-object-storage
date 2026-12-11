#!/bin/sh
set -eu
response=$(printf 'GET /actuator/health/readiness HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' |
    openssl s_client -quiet -connect localhost:8080 -servername localhost -verify_hostname localhost \
        -verify_return_error -CAfile /run/tls/ca.pem -ign_eof 2>/dev/null) || exit 1
printf '%s\n' "$response" | head -n 1 | grep -q '^HTTP/1\.[01] 200 '
