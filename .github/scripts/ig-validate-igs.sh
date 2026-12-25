#!/usr/bin/env bash
# Prints "<key> <name> <version>" for each implementation guide the payer HAPI installs.
set -euo pipefail

compose=$(dirname "${BASH_SOURCE[0]}")/../../infra/docker-compose.yml
keys=$(sed -nE 's/^ *hapi\.fhir\.implementationguides\.([a-z0-9]+)\.name:.*/\1/p' "$compose")
if [[ -z "$keys" ]]; then
  echo "::error::No implementation guides found in infra/docker-compose.yml" >&2
  exit 1
fi
for key in $keys; do
  name=$(sed -nE "s/^ *hapi\.fhir\.implementationguides\.$key\.name: *([^ ]+).*/\1/p" "$compose")
  version=$(sed -nE "s/^ *hapi\.fhir\.implementationguides\.$key\.version: *([^ ]+).*/\1/p" "$compose")
  if [[ -z "$name" || -z "$version" ]]; then
    echo "::error::IG '$key' in infra/docker-compose.yml has no name or version" >&2
    exit 1
  fi
  echo "$key $name $version"
done
