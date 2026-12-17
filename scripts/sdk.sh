#!/usr/bin/env bash
# Installs the pinned Android SDK platform and build tools into .sdk/ and prints its path.
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
sdk=$root/.sdk

platform_zip=platform-36_r02.zip
platform_sha256=37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e
case $(uname -s) in
  Linux)
    tools_zip=build-tools_r36_linux.zip
    tools_sha256=5d9ac77fb6ff43d9da518a337b4fcf8f9097113df531d99ccefe80ef7ce8250b
    ;;
  Darwin)
    tools_zip=build-tools_r36_macosx.zip
    tools_sha256=04e7f3a72044de4926fa038fa0e251a37bba1e1c3fb8beab6f8401bfd9eb4bf3
    ;;
  *) echo "sdk: no pinned build tools for $(uname -s)" >&2; exit 1 ;;
esac

sha256() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1
}

install() {
  local zip=$1 sha=$2 dest=$3 tmp got
  [[ -f $dest/.sha256 && $(<"$dest/.sha256") == "$sha" ]] && return 0
  tmp=$(mktemp -d)
  curl --retry 5 --retry-all-errors -fsSLo "$tmp/a.zip" "https://dl.google.com/android/repository/$zip"
  got=$(sha256 "$tmp/a.zip")
  [[ $got == "$sha" ]] || { echo "sdk: $zip has SHA-256 $got, expected $sha" >&2; rm -rf "$tmp"; exit 1; }
  mkdir "$tmp/out"
  unzip -q "$tmp/a.zip" -d "$tmp/out"
  rm -rf "$dest"
  mkdir -p "$(dirname "$dest")"
  mv "$tmp"/out/* "$dest"
  printf '%s\n' "$sha" >"$dest/.sha256"
  rm -rf "$tmp"
}

install "$platform_zip" "$platform_sha256" "$sdk/platforms/android-36"
install "$tools_zip" "$tools_sha256" "$sdk/build-tools/36.0.0"
echo "$sdk"
