#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
version=$(sed -n 's/^versionName=//p' "$root/version.properties")
cat <<NOTES
Popcan Store \`$version\`, the app \`app.popcan.store\` for the [Popcan device image](https://github.com/popcan-app/device). It has no screen of its own and answers only that image's system app.

Licensed under GPL-3.0-only, without any warranty. The source archive holds this repository, gplayapi and the sources of the other libraries.

| Asset | Contents |
| --- | --- |
| \`popcan-store-$version.apk\` | The app, for every architecture |
| \`popcan-store-$version-source.tar.gz\` | Its source |
| \`popcan-store-$version-licences.tar.gz\` | Licence texts and NOTICE |
| \`metadata.json\` | Version, size, SHA-256 and certificate |
| \`SHA256SUMS\`, \`SHA256SUMS.sigstore.json\` | Checksums and their signature |
NOTES
