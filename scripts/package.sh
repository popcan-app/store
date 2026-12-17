#!/usr/bin/env bash
# Signs the built APK with the release key and refuses any signer but the pinned certificate.
#   scripts/package.sh <output directory>
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
dest=${1:?output directory}
cert_sha256=7e7446d330ca6fd985be628e1ab376bcfe76692e0c3896d0bc5d9d273463092d
tools=$(bash "$root/scripts/sdk.sh")/build-tools/36.0.0
unsigned=$root/app/build/outputs/apk/release/app-release-unsigned.apk
version=$(sed -n 's/^versionName=//p' "$root/version.properties")
code=$(sed -n 's/^versionCode=//p' "$root/version.properties")
apk=popcan-store-$version.apk

[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && $code =~ ^[1-9][0-9]*$ ]] || { echo "package: bad version.properties" >&2; exit 1; }
[[ -f $unsigned ]] || { echo "package: no APK at $unsigned" >&2; exit 1; }
if [[ -z ${POPCAN_SIGNING_KEY_PK8_B64:-} || -z ${POPCAN_SIGNING_CERT_PEM_B64:-} ]]; then
  echo "package: POPCAN_SIGNING_KEY_PK8_B64 and POPCAN_SIGNING_CERT_PEM_B64 must be set: unsigned packages are never released" >&2
  exit 1
fi

umask 077
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
printf '%s' "$POPCAN_SIGNING_KEY_PK8_B64" | base64 -d >"$work/key.pk8"
printf '%s' "$POPCAN_SIGNING_CERT_PEM_B64" | base64 -d >"$work/cert.pem"
unset POPCAN_SIGNING_KEY_PK8_B64 POPCAN_SIGNING_CERT_PEM_B64

"$tools/zipalign" -P 16 -f 4 "$unsigned" "$work/$apk"
"$tools/apksigner" sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
  --key "$work/key.pk8" --cert "$work/cert.pem" "$work/$apk"

signers=$("$tools/apksigner" verify --verbose --print-certs "$work/$apk")
found=$(sed -n 's/^.*certificate SHA-256 digest: //p' <<<"$signers" | sort -u)
if [[ $found != "$cert_sha256" ]]; then
  echo "package: the signer is ${found:-unknown}, not the Popcan Store certificate" >&2
  exit 1
fi
python3 -I "$root/scripts/apk_check.py" "$tools/aapt2" "$work/$apk" "$root"

umask 022
mkdir -p "$dest"
install -m 0644 "$work/$apk" "$dest/$apk"
python3 -I - "$dest/$apk" "$version" "$code" "$cert_sha256" >"$dest/metadata.json" <<'PY'
import hashlib, json, pathlib, sys

path, version, code, certificate = pathlib.Path(sys.argv[1]), sys.argv[2], int(sys.argv[3]), sys.argv[4]
data = path.read_bytes()
print(json.dumps({
    "version": version,
    "packages": [{
        "package": "app.popcan.store",
        "file": path.name,
        "versionCode": code,
        "versionName": version,
        "size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "certificateSha256": certificate,
    }],
}, indent=2))
PY
