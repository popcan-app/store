#!/usr/bin/env bash
# Writes the corresponding source of the APK: this commit, gplayapi at its commit, and the sources of the other libraries.
#   scripts/source.sh <output directory>    (after ./gradlew :app:librarySources)
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "${1:?output directory}"
dest=$(cd "$1" && pwd)
version=$(sed -n 's/^versionName=//p' "$root/version.properties")
gplayapi=$(sed -n 's/^.*AuroraOSS\/gplayapi, commit \([0-9a-f]\{40\}\)$/\1/p' "$root/NOTICE")
[[ $gplayapi =~ ^[0-9a-f]{40}$ ]] || { echo "source: NOTICE names no gplayapi commit" >&2; exit 1; }
compgen -G "$root/app/build/library-sources/*.jar" >/dev/null || { echo "source: run ./gradlew :app:librarySources first" >&2; exit 1; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
name=popcan-store-$version-source
mkdir -p "$work/$name/store" "$work/$name/gplayapi" "$work/$name/libraries"
git -C "$root" archive --format=tar HEAD | tar -xf - -C "$work/$name/store"
git init -q "$work/git"
git -C "$work/git" fetch -q --depth 1 https://gitlab.com/AuroraOSS/gplayapi.git "$gplayapi"
git -C "$work/git" archive --format=tar "$gplayapi" | tar -xf - -C "$work/$name/gplayapi"
cp "$root"/app/build/library-sources/*.jar "$work/$name/libraries/"
git -C "$root" rev-parse HEAD >"$work/$name/COMMIT"
tar -czf "$dest/$name.tar.gz" -C "$work" "$name"
