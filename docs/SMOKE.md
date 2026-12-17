# Smoke test on Android

`scripts/smoke.sh` runs the minified app and the signed packages of `popcan-app/services` on the real device image. Run it before a release and after a change to gplayapi, R8 rules, the manifest, `auth/` or `StoreBinder`. CI does not run it: it needs a kernel with binder, and it asks Google for real, anonymously. Do not run it in a loop, and never sign in with it.

```sh
limactl start popcan
IT_HOST=lima:popcan mise exec -- scripts/smoke.sh
```

It takes about 15 minutes, prints one line per check, exits with 1 when one fails, and copies a picture of Google's sign-in page to `build/smoke/sign-in.png`: look at it, the script only sees that something was drawn.

| | |
| --- | --- |
| `scripts/smoke.sh prepare`, `run`, `clean` | build the image; run the checks on a fresh phone; delete everything it made in the VM |
| `KEEP=1` | leave the phone running afterwards |
| `IMAGE` | the device image, `ghcr.io/popcan-app/device:16` by default |
| `SERVICES_VERSION` | the release of `popcan-app/services` |
| `DEVICE_DIR` | the checkout of `popcan-app/device`, `../device` by default |

It needs `gh`, `mise`, `openssl` and `python3` here. The host in `IT_HOST` (`lima:<vm>` or `local`) needs Linux with `binder_linux`, Docker with buildx, `nft`, `ss`, `nsenter`, `python3`, passwordless `sudo`, and a way to run amd64 build steps when it is arm64 (Rosetta or QEMU in `binfmt_misc`).

## What it builds

A throwaway image on top of the device image, never pushed:

- the store as `make build` makes it, signed with a throwaway key, in `/system/priv-app`; nothing for tests is in it
- `gms` and `vending` from the services release, after their checksums and build attestations were checked
- the system app of `device`, built from its own sources at `HEAD` plus `smoke/caller/SmokeProvider.java`. That makes it a true `app.popcan.device` for the caller gate. The hook obeys root only, and disables the store and microG on the first boot, as `device` is meant to
- two strangers: an ordinary app, and a privileged one that holds `INSTALL_PACKAGES` and so gets past the manifest
- `privapp-permissions-smoke.xml`, the allowlist that `device` will need

Traffic is counted per app by an `nft` rule in the phone's network namespace, not taken from the app's word.

## What it cannot show

Anything with an account: signing in, a token from microG, its consent screen, a paid app. The owner has to try those.

## Known defects elsewhere

The script prints these as `KNOWN DEFECT` and does not fail on them.

- `services`: with `popcan_gcm_mode=off` microG still checks in at boot and keeps its push connection open.
- `services`: `McsOutputStream` logs the login request of the push connection, which holds the device number and its security token.
- `device`: the image says that it has no signature override, because the system app looks for `/system/framework/popcan/services.jar`, which is gone. `smoke/build.sh` adds an empty file there.
