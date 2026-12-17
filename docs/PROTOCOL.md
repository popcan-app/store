# Protocol, version 1

How `app.popcan.device` talks to `app.popcan.store`. This document and the constants in it are enough to write a client; no code of this repository is needed for that.

## Before the first call

The device image has to:

1. Install the APK as a privileged system app and allow its one privileged permission:

   ```xml
   <permissions>
       <privapp-permissions package="app.popcan.store">
           <permission name="android.permission.GET_ACCOUNTS_PRIVILEGED"/>
       </privapp-permissions>
   </permissions>
   ```

2. Keep `app.popcan.device` in the system image. The store refuses a copy that was updated outside it.
3. Run both apps in user 0. A bind from another user is refused.
4. List `app.popcan.store` under `<queries>` in the client's manifest, unless it holds `QUERY_ALL_PACKAGES`.

The client needs `android.permission.INSTALL_PACKAGES`.

## Connection

Bind with an explicit component, `app.popcan.store/app.popcan.store.StoreService`, and `BIND_AUTO_CREATE`.

**Stay bound while a sign-in page is open or a download is wanted.** When the last client unbinds, unfinished downloads are cancelled, finished files are deleted and the sign-in page closes. The selected mode stays. Descriptors that were already handed out keep working.

The returned binder answers one transaction. Anybody but the system app gets a `SecurityException` for every transaction.

| Constant | Value |
| --- | --- |
| Interface descriptor | `app.popcan.store.IStore` |
| Transaction code | `1` (`FIRST_CALL_TRANSACTION`), two-way |

Request parcel, in this order:

| Write | Content |
| --- | --- |
| `writeInterfaceToken` | the descriptor |
| `writeInt` | `1`, the protocol version |
| `writeByteArray` | the request, UTF-8 JSON, at most 65 536 bytes |
| `writeStrongBinder` | a binder for events, or null |

Reply parcel:

| Read | Content |
| --- | --- |
| `readException` | |
| `createByteArray` | the response, UTF-8 JSON, at most 524 288 bytes |
| `readTypedObject(PendingIntent.CREATOR)` | a screen to show, or null |
| `readTypedObject(ParcelFileDescriptor.CREATOR)` | an open file, or null |

Calls block for up to 60 seconds, so never call from the main thread. A large reply shares the process-wide Binder buffer of 1 MiB; avoid several big `search` or `details` calls at once.

```java
Parcel data = Parcel.obtain(), reply = Parcel.obtain();
try {
    data.writeInterfaceToken("app.popcan.store.IStore");
    data.writeInt(1);
    data.writeByteArray(request);
    data.writeStrongBinder(events);
    if (!store.transact(1, data, reply, 0)) throw new RemoteException();
    reply.readException();
    byte[] response = reply.createByteArray();
    PendingIntent screen = reply.readTypedObject(PendingIntent.CREATOR);
    ParcelFileDescriptor file = reply.readTypedObject(ParcelFileDescriptor.CREATOR);
} finally {
    data.recycle();
    reply.recycle();
}
```

## Messages

Request: `{"v":1,"id":"r1","method":"search","params":{"query":"notes"}}`

- `id`: 1 to 64 characters of `A-Z a-z 0-9 . _ -`, repeated in the response.
- `params` may be left out when a method takes none.
- Unknown keys, wrong types, invalid UTF-8 and nesting deeper than 8 are refused with `invalid_request`. Whole numbers are written in digits only.

Response: `{"v":1,"id":"r1","result":{...}}` or `{"v":1,"id":"r1","error":{"code":"busy","message":"..."}}`. `id` is null when the request's own could not be read. Act on `code`; `message` is a fixed English text for logs. A client must ignore keys it does not know: new ones may appear in version 1.

At most 4 calls of `auth.select` (except mode `none`), `search`, `details` and `reviews` run at once; one more gets `busy`.

A package name has 3 to 223 characters and at least two segments of ASCII letters, digits and `_`, each starting with a letter.

### hello

No parameters. Result: `{"protocol":1,"versionCode":2,"versionName":"0.2.0","methods":[...],"limits":{"calls":4,"packages":50,"downloads":4}}`.

### auth.status

No parameters, no network. Result:

```json
{
  "mode": "microg",
  "account": "owner@example.com",
  "accounts": ["owner@example.com"],
  "signIn": {"state": "idle"}
}
```

- `mode`: `none`, `anonymous`, `microg` or `manual`.
- `account`: the account in use, or null.
- `accounts`: up to 16 Google accounts that microG has on the phone.
- `signIn.state`: `idle`, `open` (the page is or may be shown), `exchanging`, `done` or `failed`; `failed` comes with `signIn.error`, one of the error codes. A page that was closed without signing in is `idle` at once. There is no event for it: ask once a second while the page is open.

### auth.select

| Parameter | |
| --- | --- |
| `mode` | required |
| `account` | `microg`: which of `accounts`; needed when there is more than one. `manual`: the account the owner wants; another signed-in account is then not reused. Up to 254 characters |
| `signIn` | `manual` only: `true` asks for a new sign-in even if one exists |

Result: `{"action":null,"status":{...}}` with the same `status` as `auth.status`.

- `action` null: the mode is selected.
- `action` `"consent"`: microG wants the owner's permission. Show the returned `PendingIntent`, then call `auth.select` again with the same parameters.
- `action` `"sign_in"`: show the returned `PendingIntent`, Google's sign-in page, and follow `signIn.state`. The old mode stays selected until the sign-in is `done`. The page works once and for 15 minutes; selecting again closes it.

Send the `PendingIntent` from the client with a launch display and with `ActivityOptions.setPendingIntentBackgroundActivityStartMode` allowing the start.

`none` signs the store out: it deletes tokens, stops requests and cancels unfinished downloads. So does changing to another mode or account, which keeps only what the new one needs. If `none` answers with the error `storage`, the requests have stopped but the file with the tokens is still there: ask again. `anonymous` contacts nobody yet; the first lookup does. `microg` contacts Google at once to check the token.

### search

`query`: 1 to 200 characters without control characters, not only spaces. `page`: `next` of the previous result, up to 4096 characters.

Result: `{"apps":[...],"next":"..."}` with up to 50 apps; `next` is null on the last page.

### details

`packages`: 1 to 50 names. Result: `{"apps":[...],"missing":["com.example.gone"]}` in the order asked, without repeats. `missing` are packages that Play does not show to this phone.

An app:

| Key | In | Content |
| --- | --- | --- |
| `package`, `name`, `developer` | both | names up to 120 characters |
| `icon` | both | `https` address on a Google image host, or empty |
| `rating`, `ratings` | both | 0 to 5; number of ratings |
| `downloads`, `downloadCount` | both | how often the app was installed, rounded down: Play's short text without a plus sign (`1M`), up to 32 characters, and the number |
| `free`, `price` | both | `price` is display text, up to 64 characters |
| `available`, `restriction` | both | `restriction` is empty when available, else a lower-case word for the reason |
| `versionCode`, `versionName` | both | 0 and empty when unknown; such an app cannot be downloaded yet |
| `size`, `updated`, `category`, `summary` | both | bytes; display texts |
| `certSha256` | details | up to 16 signing certificates that Play names, lower-case hex |
| `libraries` | details | `{"package","versionCode"}` of up to 16 static libraries the app needs |
| `description`, `changes` | details of one package | up to 8000 and 2000 characters, may contain Google's HTML; treat as untrusted text |
| `screenshots` | details of one package | up to 16 addresses like `icon` |
| `ads` | details of one package | whether Play marks the app as containing ads |
| `inAppPurchases` | details of one package | display text with the price range, up to 120 characters |
| `ageRating` | details of one package | `title`, such as `PEGI 3`, up to 120 characters; `reason`, usually the rating board's content warnings such as `Mild violence`, and `description`, usually what users can do, such as `Users Interact, In-App Purchases`, up to 500 each |
| `stars` | details of one package | five numbers: how many ratings gave one star, two, three, four and five |
| `contact` | details of one package | `email`; `website`; `address`, up to 500 characters in lines; `phone`, up to 40 |
| `privacyPolicy` | details of one package | address of the privacy policy |
| `permissions` | details of one package | up to 200 permission names that the app declares, such as `android.permission.CAMERA` |
| `dataSafety` | details of one package | see below |

**A key is absent when Play says nothing about it**: this holds for `downloads` and `downloadCount`, for every key from `inAppPurchases` down, and for the keys inside them. An app without `inAppPurchases` has none that Play knows of. `ads` is always there in the details of one package.

`dataSafety` is what the developer declared to Google; nobody has checked it:

```json
{
  "shared": {"title": "No data shared with third parties", "description": "...", "items": []},
  "collected": {
    "title": "Data collected",
    "description": "Data this app may collect",
    "items": [{"category": "Location", "name": "Approximate location", "purpose": "App functionality, Analytics", "optional": true}]
  },
  "security": [{"title": "Data is encrypted in transit", "description": "..."}],
  "accountDeletion": "https://example.com/delete-account",
  "dataDeletion": "https://example.com/delete-data"
}
```

`shared` and `collected` have up to 64 items each, `security` up to 16 entries; `items` and `optional` are always there. A section with a title and no items means that the developer declared nothing of the kind; an absent section means that Play has no answer. Titles, categories and names have up to 120 characters, purposes 300, descriptions 500.

`website`, `privacyPolicy`, `accountDeletion` and `dataDeletion` are `http` or `https` addresses of up to 1024 ASCII characters, with the scheme in lower case; any other address is left out. They can lead to any host: show it before opening one.

Texts are in the phone's language, as Play words them.

All texts come from strangers. Control characters are removed, nothing else; `description`, `changes` and the descriptions in `dataSafety` may contain HTML. A signature check before an install asks whether `certSha256` holds the APK's certificate or one of the certificates in its signing lineage: for an app with a rotated key Play may name only the older one.

To look for updates, ask for the installed packages in batches of 50 and compare `versionCode`.

### reviews

| Parameter | |
| --- | --- |
| `package` | required |
| `sort` | `helpful` (default, Play's order) or `newest` |
| `page` | `next` of the previous result for the same package and `sort`, up to 4096 characters |

Result: `{"reviews":[...],"next":"..."}` with up to 20 reviews; `next` is null on the last page. An app without reviews, and one that Play does not know, give an empty list.

```json
{
  "author": "Example reader",
  "stars": 4,
  "time": 1700000000000,
  "text": "Useful every day",
  "version": "1.2",
  "helpful": 12,
  "reply": {"text": "Thank you", "time": 1700000100000}
}
```

Only `stars`, 1 to 5, is always there. `author` is the public display name, up to 120 characters; `time` is in milliseconds since 1970; `text` and `reply.text`, the developer's answer, have up to 2000 characters; `version` is the app version the author had; `helpful` counts the people who found the review helpful. The reviews come from Google's public website, in every mode without the account, and in the phone's language.

### download

| Parameter | |
| --- | --- |
| `package`, `versionCode` | required; the version from `details` |
| `installedCertSha1` | optional, SHA-1 of the installed app's certificate, 40 lower-case hex digits, so that Play offers an APK that fits it |

Result: a status, at once. The work goes on in the background, one download at a time, the others `queued`. Up to 4 downloads exist at once, finished ones included; then `busy` until one is released.

```json
{
  "download": "0123456789abcdef0123456789abcdef",
  "package": "com.example.notes",
  "versionCode": 12,
  "state": "downloading",
  "received": 1048576,
  "total": 7298875
}
```

`state`: `queued`, `resolving`, `downloading`, then `ready`, `failed` (with `error`) or `cancelled`. `total` is 0 until known. A download holds the base APK, the splits for this phone and expansion files: at most 128 files, 4 GiB each, 8 GiB together, and 256 MiB of the phone's storage stay free.

Only a free app, or one that the account owns, can be downloaded; otherwise `not_owned`.

### download.status, download.cancel, download.release

Parameter `download`. `status` and `cancel` return a status with `files` once the files are known:

```json
"files": [
  {"file": 0, "name": "base.apk", "kind": "base", "size": 7298875, "sha256": "..."},
  {"file": 1, "name": "config.xxhdpi.apk", "kind": "split", "size": 47496, "sha256": "..."}
]
```

`kind` is `base` (exactly one, first), `split` or `obb`. An `obb` may have `sha1` instead of `sha256`. The name of an `obb` is exactly `main.<number>.<package>.obb` or `patch.<number>.<package>.obb`.

`release` cancels if needed, deletes the files and forgets the download; its result is `{}`. Release every download after the install.

### download.open

Parameters `download` and `file`, the number from `files`; only in state `ready`. Result: `{"size":7298875}` and a read-only descriptor at offset 0. Copy it into the install session; every call opens the file anew. The content has already been checked against Play's hash; the installer still has to check the package name, the version and the certificate.

## Events

If a `download` call carries a binder, the store sends that download's progress to it:

| Constant | Value |
| --- | --- |
| Interface descriptor | `app.popcan.store.IStoreEvents` |
| Transaction code | `1`, one-way |
| Parcel | `writeInterfaceToken`, then `writeByteArray` with UTF-8 JSON of at most 4096 bytes |

`{"v":1,"event":"download","data":{...}}`, where `data` is a status without `files`. One is sent at every change of state and during the transfer at most every 500 ms. Events can be lost and may overtake a response; `download.status` is the truth. The receiver should check that the sender's uid is the store's.

## Errors

| Code | Meaning |
| --- | --- |
| `invalid_request`, `unsupported_version`, `unknown_method` | the client is wrong |
| `busy` | too many calls or downloads |
| `timeout` | a call took over 60 seconds; a sign-in page was open too long |
| `mode_required` | the mode is `none` |
| `account_required`, `account_unknown` | name one of `accounts` |
| `consent_required` | call `auth.select` for `microg` again and show the screen |
| `sign_in_required` | the token no longer works; select the mode again, for `manual` with `signIn` |
| `sign_in_failed` | Google refused the new sign-in |
| `not_found`, `not_supported`, `not_owned` | no such app or version; not for this phone or country; paid and not owned |
| `rate_limited`, `network`, `upstream` | Google limits requests; cannot be reached; answered something unexpected |
| `integrity`, `too_large`, `storage` | wrong size or hash; over a cap; no space |
| `cancelled`, `unknown_download` | |
| `internal` | a fault in the store |

## Changes

A new optional result key or a new method leaves the version at 1 and shows in `hello`. Anything else raises it.
