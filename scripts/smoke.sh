#!/usr/bin/env bash
# Runs the minified app on the real Android image; docs/SMOKE.md says how and what it needs.
#   IT_HOST=lima:popcan scripts/smoke.sh [prepare|run|clean]
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
device=${DEVICE_DIR:-$root/../device}
base=${IMAGE:-ghcr.io/popcan-app/device:16}
services=${SERVICES_VERSION:-0.3.18.252432}
name=popcan-store-smoke
remote=/tmp/$name
host=${IT_HOST:-lima:popcan}
case $host in
  lima:*) on() { limactl shell --workdir / "${host#lima:}" -- "$@"; } ;;
  local) on() { "$@"; } ;;
  *) echo "smoke: IT_HOST is lima:<vm> or local, not $host" >&2; exit 2 ;;
esac

prepare() {
  local arch goarch work tools
  case $(on uname -m) in
    aarch64 | arm64) arch=arm64 goarch=arm64 ;;
    x86_64 | amd64) arch=x86_64 goarch=amd64 ;;
    *) echo "smoke: unsupported architecture" >&2; exit 2 ;;
  esac
  work=$(mktemp -d)
  # shellcheck disable=SC2064
  trap "rm -rf '$work'" EXIT
  mkdir "$work/image" "$work/device" "$work/services"

  make -C "$root" build
  bash "$root/scripts/try-package.sh" "$work/image/store.apk"
  tools=$(bash "$root/scripts/sdk.sh")/build-tools/36.0.0

  gh release download "$services" -R popcan-app/services -p "*$arch*" -D "$work/services"
  (cd "$work/services" && shasum -a 256 -c "SHA256SUMS-$arch.txt")
  for f in gms vending; do
    gh attestation verify "$work/services/$f-$services-$arch.apk" -R popcan-app/services >/dev/null
    cp "$work/services/$f-$services-$arch.apk" "$work/image/$f.apk"
  done

  git -C "$device" archive HEAD | tar -x -C "$work/device"
  "$tools/apksigner" verify --print-certs-pem "$work/image/store.apk" | sed -n '/BEGIN/,/END/p' | openssl x509 -outform DER >"$work/certificate.der"
  shasum -a 256 "$work/certificate.der" | cut -d ' ' -f 1 >"$work/certificate"
  python3 -I "$root/smoke/hook.py" "$work/device" "$root/smoke" "$work/certificate.der"
  mise exec -C "$device" -- go run ./cmd/pins versions/16.yaml | sed 's/^/--build-arg=/' >"$work/pins"
  CGO_ENABLED=0 GOOS=linux GOARCH=$goarch mise exec -C "$device" -- go build -o "$work/devicectl" ./cmd/devicectl
  cp "$root/smoke/Dockerfile" "$root/smoke/privapp-permissions-smoke.xml" "$work/image/"
  cp "$root/smoke/smoke.py" "$root/smoke/build.sh" "$work/"

  on rm -rf "$remote"
  on mkdir -p "$remote"
  COPYFILE_DISABLE=1 tar -C "$work" -cf - --exclude services . | on tar -C "$remote" -xf -
  on bash "$remote/build.sh" "$goarch" "$base" "$name"
}

run() {
  local status=0
  # shellcheck disable=SC2086
  on python3 -I "$remote/smoke.py" "$name" ${KEEP:+keep} || status=$?
  mkdir -p "$root/build/smoke"
  on cat "$remote/sign-in.png" >"$root/build/smoke/sign-in.png" 2>/dev/null || true
  return $status
}

clean() {
  on docker rm -f "$name" >/dev/null 2>&1 || true
  on docker volume rm "$name-data" >/dev/null 2>&1 || true
  on docker image rm "$name:latest" >/dev/null 2>&1 || true
  on rm -rf "$remote"
}

case ${1:-} in
  '') prepare; run ;;
  prepare | run | clean) "$1" ;;
  *) echo "usage: $0 [prepare|run|clean]" >&2; exit 2 ;;
esac
