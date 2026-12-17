#!/usr/bin/env bash
# Signs the built APK with a throwaway key, checks it, and proves that package.sh refuses that key.
#   scripts/try-package.sh [file to keep the throwaway-signed APK in]
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
tools=$(bash "$root/scripts/sdk.sh")/build-tools/36.0.0
unsigned=$root/app/build/outputs/apk/release/app-release-unsigned.apk
umask 077
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

openssl req -x509 -newkey rsa:3072 -nodes -days 1 -subj "/CN=throwaway.example" -keyout "$work/key.pem" -out "$work/cert.pem" 2>/dev/null
openssl pkcs8 -topk8 -nocrypt -outform DER -in "$work/key.pem" -out "$work/key.pk8"
want=$(openssl x509 -in "$work/cert.pem" -outform DER | openssl dgst -sha256 | sed 's/^.*= *//')

"$tools/zipalign" -P 16 -f 4 "$unsigned" "$work/store.apk"
"$tools/zipalign" -c -P 16 4 "$work/store.apk"
"$tools/apksigner" sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
  --key "$work/key.pk8" --cert "$work/cert.pem" "$work/store.apk"
signers=$("$tools/apksigner" verify --verbose --print-certs "$work/store.apk")
got=$(sed -n 's/^.*certificate SHA-256 digest: //p' <<<"$signers" | sort -u)
[[ $got == "$want" ]] || { echo "try-package: signed by ${got:-nobody}, expected $want" >&2; exit 1; }
python3 -I "$root/scripts/apk_check.py" "$tools/aapt2" "$work/store.apk" "$root"

key=$(base64 <"$work/key.pk8" | tr -d '\n')
cert=$(base64 <"$work/cert.pem" | tr -d '\n')
if POPCAN_SIGNING_KEY_PK8_B64=$key POPCAN_SIGNING_CERT_PEM_B64=$cert bash "$root/scripts/package.sh" "$work/dist" >/dev/null 2>"$work/refusal"; then
  echo "try-package: package.sh accepted a throwaway key" >&2
  exit 1
fi
if ! grep -F "not the Popcan Store certificate" "$work/refusal" >/dev/null; then
  echo "try-package: package.sh failed for another reason:" >&2
  cat "$work/refusal" >&2
  exit 1
fi
[[ ! -e $work/dist ]] || { echo "try-package: package.sh left files behind" >&2; exit 1; }
echo "try-package: signed and checked with a throwaway key; the release path refuses it"
[[ -z ${1:-} ]] || (umask 022 && install -m 0644 "$work/store.apk" "$1")
