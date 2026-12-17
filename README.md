# popcan-app/store

`app.popcan.store` is the app that looks things up in Google Play for a [Popcan](https://popcan.app) phone: it searches, reads app details and reviews, and downloads the files of an app. It has no icon and no screen of its own (one sign-in page aside), and only the system app of the [Popcan device image](https://github.com/popcan-app/device) can talk to it. It does not install anything; the system app does that.

It is a separate app under the GNU General Public License, version 3 only, because it links [gplayapi](https://gitlab.com/AuroraOSS/gplayapi) by Aurora OSS. Popcan is not affiliated with Google. Using Google Play through anything but Google's own apps may go against Google's terms, and Google may limit or close an account used this way.

## What leaves the phone, and to whom

Nothing is sent to anybody until the system app selects a mode. Then everything goes from the phone's own network directly to Google. There is no other party: no Popcan server, no analytics, and **no token dispenser**. Clients like this one often borrow an account from a third-party service that hands out shared sign-ins; that service then sees who asks, and the shared account collects everybody's searches. Popcan Store knows no such service and has no setting for one.

| Mode | What Google learns | What is kept on the phone |
| --- | --- | --- |
| `none` (default) | Nothing | Nothing |
| `anonymous` | The phone's IP address, a description of the phone (model, Android version, screen, language), what is searched, looked up and downloaded. No account: the phone checks in as a new device and gets a device number that is replaced every eight hours | The device number, encrypted |
| `microg` | The same, tied to the Google account that the owner picked from microG. Free apps that are downloaded are added to that account's library | The account name and a short-lived token, encrypted |
| `manual` | The same, tied to the account the owner signed in with on Google's page | The account name and a long-lived token for the store, encrypted. It is not added to the phone's accounts |

In every mode searches and requests for reviews go to Google's public website without the account, but from the same address. Anonymous does not mean invisible: Google can still link requests by address and device description. Route the phone through a proxy or VPN if that matters.

Tokens are encrypted with a key in the Android Keystore, are never written to a log and never given to the system app. Switching to another mode deletes them.

## What it will not do

- Buy anything. It sends Play's "get" request only for an app Play has just reported as free. A paid app is downloaded only if the account already owns it.
- Answer anybody but the system app. Every call is checked, not just the first.
- Take a path from the caller. Files are handed over as read-only descriptors, after their size and hash match what Play announced.

## Building

Needs [mise](https://mise.jdx.dev), `make`, `python3`, `openssl`, `curl` and `unzip` on Linux x86-64 or macOS. The Android SDK parts are fetched by checksum into `.sdk/`.

```sh
mise install
mise exec -- make check
```

`make check` builds the APK and signs it with a throwaway key only to test it. The unsigned APK comes out the same, byte for byte, on Linux and macOS. [docs/SMOKE.md](docs/SMOKE.md) says how to try it on Android. Releases are built and signed in GitHub Actions; each carries its source, checksums, a cosign signature and a build attestation. The release certificate has the SHA-256 digest `7e7446d330ca6fd985be628e1ab376bcfe76692e0c3896d0bc5d9d273463092d`.

The protocol for the system app is in [docs/PROTOCOL.md](docs/PROTOCOL.md).
