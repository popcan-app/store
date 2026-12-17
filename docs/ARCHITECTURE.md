# Architecture

```mermaid
flowchart LR
  Device["app.popcan.device"] -->|Binder, JSON| Binder[StoreBinder]
  Binder --> Gate[CallerGate]
  Binder --> Dispatcher
  Dispatcher --> Auth
  Dispatcher --> Catalog[PlayCatalog]
  Dispatcher --> Downloads
  Auth --> Vault["SealedFiles (Keystore)"]
  Auth --> Microg["AccountManager (microG)"]
  Catalog --> Guard[GuardEngine]
  Auth --> Guard
  Guard --> Google["Google Play"]
  Downloads --> Files["Google download hosts"]
```

## Who may call

`StoreService` is exported, because another app binds to it. Two things stand in front of it:

1. The service demands `android.permission.INSTALL_PACKAGES`, so Android refuses the bind of an ordinary app.
2. `StoreBinder.onTransact` asks `CallerGate` before it looks at a transaction, the interface and dump queries included. The gate looks up `app.popcan.device` each time and lets in only its uid, only in user 0 (a copy of the store in another user serves nobody), and only while the package is part of the system image and not replaced by an update.

The uid is the whole identity. The certificate is not consulted: the system app is signed with the public AOSP platform test key, so anybody can make an app with the same certificate. For the same reason no signature permission is used. Root (0), the system server (1000) and the shell (2000) are refused too; they have no business here, though root could of course read the app's files.

Whoever holds the permission can also start the service; it stops itself at once, so that a start cannot keep it alive after the system app has unbound.

## Requests to Google

gplayapi gets no HTTP client of its own choosing. It is given `GuardEngine`, which lets through a fixed list of method and address pairs and nothing while no mode is selected, except the requests of the selection or sign-in the owner is making. Selecting `none` takes that exception away at once, also from a sign-in that is still running. The two requests that add an app to an account pass only while a download of an app is running that Play has just reported free, and the older of them only for exactly that app and version with the free offer type. A paid app goes straight to the delivery request, which Play answers only for an owner.

Details of an app, its data safety and its permissions come in one request, the same in every mode. Reviews come from the public website, like search: gplayapi's own review calls need an account and cannot sort by what others found helpful. `PlayReviews` builds that one request and reads its answer by position, through gplayapi's `WebClient`; an answer of another shape gives `upstream` or leaves keys out. The website knows no account, so its refusals are `upstream` or `rate_limited`, never an error about signing in or owning the app.

Cookies and redirects are off, answers over 16 MiB are cut, TLS uses the system's trust store. Download addresses must be `https` on Google's download domains, and are checked again on every redirect.

## Files

Files of a download land in `no_backup/staging/<random id>/<index>.part` inside the app's own data. Names from Play are checked and reported but never become a path, and the caller cannot name one. Each file must have the announced size and hash (SHA-256; SHA-1 is accepted only for an expansion file for which Play gives nothing better). A failed or cancelled download is deleted.

A broken transfer continues where it stopped only within the same attempt, and only when the server confirms the exact offset; the hash covers the whole file either way. Nothing is resumed after the process ended: when the last client unbinds, staging is emptied and the sign-in page is closed.

## Sign-in page

`SignInActivity` is not exported and opens only with a one-time ticket created by `auth.select`, for at most 15 minutes. The page may go nowhere but `accounts.google.com`; scripts, fonts and images come from a short list of Google hosts. There is no bridge to the app and the app runs no script in the page. It waits for the `oauth_token` cookie that Google's page sets at the end, exchanges it for a token of the store's own, and deletes cookies and storage before and after. When the page closes, cookies are refused first, because answers that are still on their way would set new ones. Android may keep the empty renderer process of the WebView cached for a while. Google's page itself needs JavaScript.

## Storage

One file, encrypted with AES-256-GCM under a non-exportable Android Keystore key, holds the mode, the account name and the session. If it cannot be read, the mode is `none`. In a container the Keystore is only as strong as the image's implementation; the owner of the server can always get at it.
