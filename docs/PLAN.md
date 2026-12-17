# Plan

1. The app, its protocol and its tests. Done.
2. First signed release. Done: v0.1.0 on 2026-12-17 (DECISIONS 12).
3. Everything that a page of an app in the panel shows, and reviews ([PROTOCOL.md](PROTOCOL.md), `details` and `reviews`). Done in 0.2.0, which passed [SMOKE.md](SMOKE.md) and is not released: release it, then raise the pin in `device`.
4. `device` adds the APK to `/system/priv-app`, pinned by SHA-256 and certificate, with the permission allowlist and the client side of [PROTOCOL.md](PROTOCOL.md). It keeps the app disabled until the owner accepts the agreement. Done there for v0.1.0; reviews and the new keys of `details` come with the pin of 0.2.0.
5. On a running device image. Done on 2026-12-17 with [SMOKE.md](SMOKE.md): strangers are refused, the anonymous mode works in the minified app, the sign-in page opens and closes. Left for the owner, with an account: microG consent, manual sign-in with a second factor, an app that the account owns.
6. Then, if needed: on-demand asset packs, resuming a download after the process died.
