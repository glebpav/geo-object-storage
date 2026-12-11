#!/bin/sh
# Generate this checkout's local credentials once. A repeat never rotates an existing secret.
set -eu
cd "$(dirname "$0")"
umask 077
mkdir -p .local
cd .local

secret() {
    if [ ! -f "$1" ]; then
        openssl rand -hex 32 > "$1"
    fi
}
for role in control identity regional-a regional-b regional-c; do
    secret "$role-db-admin"
    secret "$role-db-app"
done
secret replication-password
secret admin-password
mkdir -p identity-verification-keys
chmod 755 identity-verification-keys
[ -f signing-key.pem ] || openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out signing-key.pem
[ -f link-signing.pem ] || openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out link-signing.pem
if [ ! -f tls.pem ]; then
    openssl req -x509 -newkey rsa:3072 -sha256 -days 365 -nodes \
        -keyout tls-key.pem -out tls.pem -subj '/CN=localhost' \
        -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1,DNS:control,DNS:regional-a,DNS:regional-b,DNS:regional-c'
fi
sh ../config/transport.sh
for region in a b c; do
    secret "$region-s3-secret"
    secret "$region-reader-secret"
    cat > "$region-s3.json.tmp" <<EOF
{"identities":[
  {"name":"regional-store","credentials":[{"accessKey":"region-$region","secretKey":"$(cat "$region-s3-secret")"}],"actions":["Admin","Read","Write","List","Tagging"]},
  {"name":"placement-reader","credentials":[{"accessKey":"reader-$region","secretKey":"$(cat "$region-reader-secret")"}],"actions":["Read:physical-objects"]}
]}
EOF
    chmod 444 "$region-s3.json.tmp"
    mv -f "$region-s3.json.tmp" "$region-s3.json"
    {
        printf 'AWS_ACCESS_KEY_ID=region-%s\n' "$region"
        printf 'AWS_SECRET_ACCESS_KEY=%s\n' "$(cat "$region-s3-secret")"
        printf 'AWS_REGION=us-east-1\nS3_BUCKET=physical-objects\n'
    } > "$region-s3.env"
done
for region in a b c; do
    printf '%s\thttp://s3-%s:8333\tphysical-objects\treader-%s\t%s\n' \
        "$(printf '%s' "$region" | tr 'abc' 'ABC')" "$region" "$region" "$(cat "$region-reader-secret")"
done > sources.tsv.tmp
chmod 444 sources.tsv.tmp
mv -f sources.tsv.tmp sources.tsv
for pair in 'control-a 01 geo-identity' 'control-b 02 geo-identity' 'policy 03 geo-internal' \
            'A1 11 geo-internal' 'B1 21 geo-internal' 'B2 22 geo-internal' \
            'C1 31 geo-internal' 'sdk-demo 41 geo-storage'; do
    set -- $pair
    secret "$1-client-secret"
    printf '00000000-0000-4000-8000-0000000001%s\t00000000-0000-4000-8000-0000000002%s\t%s\t%s\n' \
        "$2" "$2" "$3" "$(cat "$1-client-secret")"
done > identity-clients.tmp
mv -f identity-clients.tmp identity-clients.tsv
# Container-only file mounts must be readable by the non-root service UID.
# The surrounding host directory remains accessible only to the current user.
chmod 700 .
chmod 444 *-db-admin *-db-app *-client-secret replication-password admin-password signing-key.pem link-signing.pem identity-clients.tsv
printf 'Конфигурация подготовлена. Сертификат стенда: %s/tls.pem\n' "$PWD"
