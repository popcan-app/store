#!/usr/bin/env bash
# Fails unless NOTICE names exactly the libraries linked into the APK.
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
linked=$root/app/build/libraries.txt
[[ -s $linked ]] || { echo "check-libraries: $linked is missing; run ./gradlew :app:libraries" >&2; exit 1; }
if ! diff <(sort -u "$linked") <(sed -n 's/^- \([a-zA-Z0-9._-]*:[a-zA-Z0-9._-]*:[a-zA-Z0-9._-]*\)$/\1/p' "$root/NOTICE" | sort -u); then
  echo "check-libraries: NOTICE (>) does not match the linked libraries (<)" >&2
  exit 1
fi
