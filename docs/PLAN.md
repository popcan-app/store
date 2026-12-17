# Plan

1. The app, its protocol and its tests. Done.
2. First signed release. The signing secrets are set; the first push starts it (DECISIONS 12).
3. `device` adds the APK to `/system/priv-app`, pinned by SHA-256 and certificate, with the permission allowlist and the client side of [PROTOCOL.md](PROTOCOL.md). It keeps the app disabled until the owner accepts the agreement.
4. On a running device image. Done on 2026-12-17 with [SMOKE.md](SMOKE.md): strangers are refused, the anonymous mode works in the minified app, the sign-in page opens and closes. Left for the owner, with an account: microG consent, manual sign-in with a second factor, an app that the account owns.
5. Then, if needed: on-demand asset packs, resuming a download after the process died.
