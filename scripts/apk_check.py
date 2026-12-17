#!/usr/bin/env python3
"""Checks what a built APK declares and carries: apk_check.py <aapt2> <apk> <repository root>."""
import re
import subprocess
import sys
import zipfile
from pathlib import Path

PACKAGE = "app.popcan.store"
PERMISSIONS = {"android.permission.INTERNET", "android.permission.GET_ACCOUNTS_PRIVILEGED"}
GUARD = "android.permission.INSTALL_PACKAGES"
MAX_BYTES = 4 << 20


def fail(message):
    sys.exit(f"apk-check: {message}")


def elements(tree):
    found = []
    for line in tree.splitlines():
        text = line.strip()
        if match := re.match(r"E: ([\w-]+)", text):
            found.append((match[1], {}))
        elif (match := re.match(r"A: (?:[^ =]*:)?([\w]+)(?:\(0x[0-9a-f]+\))?=(.*)", text)) and found:
            value = match[2]
            quoted = re.match(r'"([^"]*)"', value)
            found[-1][1][match[1]] = quoted[1] if quoted else value.split(" ")[0]
    return found


def main():
    aapt2, apk, root = sys.argv[1], sys.argv[2], Path(sys.argv[3])
    version = dict(line.split("=", 1) for line in (root / "version.properties").read_text().split())
    badging = subprocess.run([aapt2, "dump", "badging", apk], check=True, capture_output=True, text=True).stdout
    tree = subprocess.run(
        [aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk], check=True, capture_output=True, text=True
    ).stdout
    declared = elements(tree)

    expected = f"package: name='{PACKAGE}' versionCode='{version['versionCode']}' versionName='{version['versionName']}'"
    if not badging.startswith(expected):
        fail(f"unexpected identity {badging.splitlines()[0]}")
    if "launchable-activity" in badging:
        fail("there is a launcher activity")
    names = [name for name, _ in declared]
    for banned in ("intent-filter", "receiver", "provider", "instrumentation", "activity-alias", "permission"):
        if banned in names:
            fail(f"the manifest declares <{banned}>")
    requested = {a.get("name") for n, a in declared if n.startswith("uses-permission")}
    if requested != PERMISSIONS:
        fail(f"unexpected permissions {sorted(map(str, requested ^ PERMISSIONS))}")

    services = [a for n, a in declared if n == "service"]
    if [(a.get("name"), a.get("exported"), a.get("permission")) for a in services] != [(f"{PACKAGE}.StoreService", "true", GUARD)]:
        fail(f"unexpected services {services}")
    activities = [(a.get("name"), a.get("exported")) for n, a in declared if n == "activity"]
    if activities != [(f"{PACKAGE}.auth.SignInActivity", "false")]:
        fail(f"unexpected activities {activities}")

    application = [a for n, a in declared if n == "application"]
    if len(application) != 1:
        fail("no single <application>")
    for name, value in {"allowBackup": "false", "usesCleartextTraffic": "false"}.items():
        if application[0].get(name) != value:
            fail(f"{name} is {application[0].get(name)}")
    for banned in ("debuggable", "testOnly", "networkSecurityConfig", "sharedUserId"):
        if any(a.get(banned) not in (None, "false") for _, a in declared):
            fail(f"{banned} is set")

    with zipfile.ZipFile(apk) as archive:
        files = {entry.filename: entry for entry in archive.infolist()}
        wanted = {"GPL-3.0.txt": root / "LICENSE", "NOTICE.txt": root / "NOTICE"}
        wanted |= {path.name: path for path in (root / "LICENSES").iterdir()}
        for name, source in wanted.items():
            entry = f"assets/licences/{name}"
            if entry not in files or archive.read(entry) != source.read_bytes():
                fail(f"{entry} is missing or differs from {source.name}")
    if native := [name for name in files if name.startswith("lib/")]:
        fail(f"native libraries {native}")
    if "assets/PublicSuffixDatabase.list" in files:
        fail("the public suffix list is back; it needs an MPL-2.0 entry in NOTICE")
    if Path(apk).stat().st_size > MAX_BYTES:
        fail(f"the APK is over {MAX_BYTES} bytes")
    print(f"apk-check: {PACKAGE} {version['versionName']} ({version['versionCode']}) is as declared")


main()
