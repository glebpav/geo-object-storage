#!/bin/sh
# Called by configure.sh with the private .local directory as the working directory.
set -eu
umask 077
mkdir -p transport
if [ ! -s transport/ca.pem ]; then
    openssl req -new -x509 -newkey rsa:3072 -nodes -sha256 -days 3650 \
        -subj '/CN=Geo Storage Development CA' -keyout transport/ca.key -out transport/ca.pem
fi
for service in identity control-a control-b storage-a1 storage-b1 storage-b2 storage-c1 storage-d1 storage-d2 policy; do
    case "$service" in
        control-*) group=control ;;
        storage-a*) group=regional-a ;;
        storage-b*) group=regional-b ;;
        storage-c*) group=regional-c ;;
        storage-d*) group=regional-d ;;
        *) group=$service ;;
    esac
    if [ ! -s "transport/$service.pem" ]; then
        openssl req -new -newkey rsa:2048 -nodes -subj "/CN=$service" \
            -keyout "transport/$service.key" -out "transport/$service.csr"
        printf 'subjectAltName=DNS:%s,DNS:%s,DNS:localhost,IP:127.0.0.1\nextendedKeyUsage=serverAuth\n' \
            "$service" "$group" > "transport/$service.ext"
        openssl x509 -req -sha256 -days 365 -in "transport/$service.csr" \
            -CA transport/ca.pem -CAkey transport/ca.key -CAcreateserial \
            -extfile "transport/$service.ext" -out "transport/$service.pem"
    fi
    chmod 444 "transport/$service.key" "transport/$service.pem"
done
# Contains only public trust anchors. Private signing keys stay on the host.
digest=$(cat transport/ca.pem tls.pem | openssl dgst -sha256)
if [ ! -s transport/trust.p12 ] || [ "$digest" != "$(cat transport/trust.digest 2>/dev/null || true)" ]; then
    temp_dir=$(mktemp -d transport/trust.XXXXXXXX)
    keytool -importcert -alias internal -file transport/ca.pem -keystore "$temp_dir/trust.p12" \
        -storetype PKCS12 -storepass changeit -noprompt
    keytool -importcert -alias public-edge -file tls.pem -keystore "$temp_dir/trust.p12" \
        -storetype PKCS12 -storepass changeit -noprompt
    mv -f "$temp_dir/trust.p12" transport/trust.p12
    rmdir "$temp_dir"
    printf '%s\n' "$digest" > transport/trust.digest
fi
chmod 444 transport/ca.pem transport/trust.p12
