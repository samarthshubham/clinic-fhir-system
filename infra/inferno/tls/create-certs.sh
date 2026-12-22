#!/bin/sh
set -eu
cd /certs
if [ -f server.crt ] && openssl x509 -checkend 86400 -noout -in server.crt >/dev/null; then
  exit 0
fi
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 7 \
  -subj "/CN=Kestrel Conformance Root CA" \
  -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
  -addext "keyUsage=critical,keyCertSign" \
  -keyout "$work/ca.key" -out "$work/ca.crt"
openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes \
  -subj "/CN=payer-tls" -keyout server.key -out "$work/server.csr"
cat > "$work/server.ext" <<EXT
subjectAltName=DNS:payer-tls
basicConstraints=CA:FALSE
keyUsage=critical,digitalSignature
extendedKeyUsage=serverAuth
authorityKeyIdentifier=keyid
EXT
openssl x509 -req -in "$work/server.csr" -CA "$work/ca.crt" -CAkey "$work/ca.key" \
  -set_serial "0x$(openssl rand -hex 8)" -days 7 -extfile "$work/server.ext" -out server.crt
cat /etc/ssl/certs/ca-certificates.crt "$work/ca.crt" > ca-bundle.crt
