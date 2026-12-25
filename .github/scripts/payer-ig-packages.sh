#!/usr/bin/env bash
# Downloads the payer HAPI's implementation guide packages and writes a compose override
# that installs them from those files, with the package registries unreachable.
#
# Usage: payer-ig-packages.sh <directory>
#   Keeps packages already in <directory> and writes <directory>/compose.yml.
set -euo pipefail

mkdir -p "${1:?usage: payer-ig-packages.sh <directory>}"
directory=$(cd "$1" && pwd)

is_package() {
  local manifest
  manifest=$(tar -xzOf "$1" package/package.json 2>/dev/null) &&
    jq -e --arg name "$2" --arg version "$3" '.name == $name and .version == $version' <<<"$manifest" >/dev/null
}

download() {
  local name=$1 version=$2 file=$3 url
  for url in "https://packages.fhir.org/$name/$version" "https://packages2.fhir.org/packages/$name/$version"; do
    echo "Downloading $name#$version from $url"
    if curl -sSfL --retry 4 --retry-all-errors --connect-timeout 20 --max-time 300 -o "$file.part" "$url" &&
      is_package "$file.part" "$name" "$version"; then
      mv "$file.part" "$file"
      return 0
    fi
    rm -f "$file.part"
  done
  echo "::error::Could not download $name#$version" >&2
  return 1
}

igs=$(bash "$(dirname "${BASH_SOURCE[0]}")/ig-validate-igs.sh")
package_urls=()
while read -r key name version; do
  file=$directory/$name-$version.tgz
  if is_package "$file" "$name" "$version"; then
    echo "Using cached $name#$version"
  else
    download "$name" "$version" "$file"
  fi
  package_urls+=("      hapi.fhir.implementationguides.$key.packageUrl: file:/ig-packages/$name-$version.tgz")
done <<<"$igs"

{
  echo "services:"
  echo "  hapi-fhir-payer:"
  echo "    environment:"
  printf '%s\n' "${package_urls[@]}"
  echo "    volumes:"
  echo "      - $directory:/ig-packages:ro"
  echo "    extra_hosts:"
  for registry in packages.fhir.org packages2.fhir.org packages-cdn.fhir.org packages.simplifier.net; do
    echo "      - \"$registry:127.0.0.1\""
  done
} >"$directory/compose.yml"
