# Smoke test on Android

`scripts/smoke.sh` runs the minified app and the signed packages of `popcan-app/services` on the image that `device` builds at its `HEAD`. Run it before a release and after a change to gplayapi, R8 rules, the manifest, `auth/` or `StoreBinder`. CI does not run it: it needs a kernel with binder, and it asks Google for real, anonymously. Do not run it in a loop, and never sign in with it.

```sh
limactl start popcan
IT_HOST=lima:popcan mise exec -- scripts/smoke.sh
```

It takes about 15 minutes, prints one line per check, exits with 1 when one fails, and copies a picture of Google's sign-in page to `build/smoke/sign-in.png`: look at it, the script only sees that something was drawn.

| | |
| --- | --- |
| `scripts/smoke.sh prepare`, `run`, `clean` | build the image; run the checks on a fresh phone; delete everything it made in the VM |
| `KEEP=1` | leave the phone running afterwards |
| `SERVICES_VERSION` | the release of `popcan-app/services`, `0.3.18.252432-r2` by default |
| `DEVICE_DIR` | the checkout of `popcan-app/device`, `../device` by default |

It needs `gh`, `mise`, `openssl` and `python3` here. The host in `IT_HOST` (`lima:<vm>` or `local`) needs Linux with `binder_linux`, 35 GB of free disk, Docker with buildx, `nft`, `ss`, `nsenter`, `python3`, passwordless `sudo`, and a way to run amd64 build steps when it is arm64 (Rosetta or QEMU in `binfmt_misc`).

## What it builds

The whole image of `device` from its sources at `HEAD`, uncommitted changes left out, never pushed. The image carries a released store and microG itself; the build puts these in their place, so they go through the checks of its Dockerfile and its ahead-of-time compilation:

- the store as `make build` makes it, signed with a throwaway key; nothing for tests is in it
- `gms` and `vending` from the services release, after their checksums and build attestations were checked

On top of that come, for the test only:

- `smoke/caller/SmokeProvider.java` in the system app of `device`, which stays a true `app.popcan.device` for the caller gate. It obeys root only
- two strangers: an ordinary app, and a privileged one that holds `INSTALL_PACKAGES` and so gets past the manifest
- `ro.control_privapp_permissions=log`, so that Android reports a permission that is missing in the allowlist of `device`

The store and microG are off until `services.configure` of the device API turns them on; the script checks that nothing else can. It drives the store through the test caller, and once through `store.*` of the system app, as a phone does.

Traffic is counted per app by an `nft` rule in the phone's network namespace, not taken from the app's word.

## What it cannot show

Anything with an account: signing in, a token from microG, its consent screen, a paid app. The owner has to try those.
