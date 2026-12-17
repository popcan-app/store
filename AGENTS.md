# Agent guide

Read [docs/RULES.md](docs/RULES.md) first: the rules of every popcan-app repository, synced from formula. Then [docs/PLAN.md](docs/PLAN.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/PROTOCOL.md](docs/PROTOCOL.md). [docs/DECISIONS.md](docs/DECISIONS.md) records what was decided and why; [docs/QUESTIONS.md](docs/QUESTIONS.md) lists what the maintainer still has to decide.

`popcan-app/store` builds `app.popcan.store`, an Android app without a launcher screen that searches Google Play, reads app details and reviews, and downloads apps for the system app of `popcan-app/device`. GPL-3.0-only, because it links gplayapi.

Status: the app, its protocol, tests and release workflow exist. On 2026-12-17 the minified app ran on the real device image: the caller gate, the anonymous mode, downloads, storage, the sign-in page and the microg mode without an account ([docs/SMOKE.md](docs/SMOKE.md)). v0.1.0 was released the same day, and the image of `device` carries it. 0.2.0 adds the whole Play page (age rating, ads, purchases, data safety, contacts, permissions, reviews); it passed the smoke test on the image of `device` with its own switch and client, and is not released yet. Nothing that needs a Google account has ever run.

## Layout

- `app/src/main/kotlin/app/popcan/store/`: `StoreService`, `StoreBinder` (wire), `CallerGate` (who may call), `Dispatcher` (methods), `StoreGraph` (composition root)
- `protocol/`: request decoder, response encoder, caps, error codes; no Android
- `play/`: gplayapi behind `GuardEngine` (the closed list of requests), mapping with caps, choice of files; no Android
- `auth/`: modes, sign-in page, microG accounts, encrypted storage
- `download/`: staging, transfer, hashes, progress
- `scripts/`: SDK pins, packaging, APK and licence checks; `check-cla.sh` and `siblings-refs.sh` are synced from formula
- `smoke/`: the test caller, the strangers and the checks of the smoke test; nothing of it enters the APK

## Commands

Run through `mise exec --`.

- `make check`: the gate (shell syntax, Android lint, unit tests, minified APK, licence list, throwaway signing, `formula check`)
- `make check-fast`: unit tests only
- `make fuzz ITERATIONS=1000000 SEED=1`: the property tests for longer; the seed is in every failure message
- `make network`: asks Google for real, anonymously; never part of the gate. Do not run it in a loop
- `IT_HOST=lima:popcan scripts/smoke.sh`: the minified app on the real device image, before a release ([docs/SMOKE.md](docs/SMOKE.md)); not in CI
- `make source`: the source archive of a release

After a dependency changes: update `NOTICE`, then `./gradlew -g "$(mktemp -d)" --write-verification-metadata sha256 :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease :app:librarySources` and compare the new hashes with what the publisher states. The empty Gradle home matters: a warm cache hides files that a clean machine loads. Gradle records only this machine's `aapt2`; keep the entries for both `linux` and `osx`.

After the JDK in `mise.toml` changes: `mise lock --platform linux-x64,macos-arm64`, then compare the hashes with the `.sha256.txt` files of the Temurin release.

## Rules for this repository

- Untrusted input (`SEC-2`) is parsed only in `protocol/` (requests), `play/PlayMapper`, `play/PlayReviews`, `play/DeliveryPlan`, `play/DownloadUrls` and gplayapi behind them (answers from Google), `auth/SignInPolicy` and `auth/TokenExchange` (sign-in page). Each has caps and a fuzz test.
- `CallerGate` decides on every transaction and trusts a uid, never a certificate or a permission. Do not cache it.
- A new request to Google needs an entry in `GuardEngine` and a test. Nothing may go out while the mode is `none`. No token dispenser, ever, without a new decision.
- No logging, no JavaScript bridge and no script evaluation in the sign-in page; `SourceTest` checks this.
- A change to the wire format changes `docs/PROTOCOL.md` in the same commit; an incompatible one raises `Protocol.VERSION`.
- No UI library and no launcher activity; `scripts/apk_check.py` fixes the permissions and components of the APK.
- Never sign in to a Google account to test.
