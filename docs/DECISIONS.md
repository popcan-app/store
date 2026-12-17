# Decisions

## 1. The system app is recognized by uid and place, not by uid 1000 or certificate (2026-12-17)

The plan assumed that `app.popcan.device` runs as the system uid (1000) or can be told by its signature. It does neither: it is a privileged app with an ordinary uid, signed with the public AOSP platform test key. A check for uid 1000 would refuse the real client; a check of the certificate would admit anyone. So the gate admits the uid that the package manager gives for `app.popcan.device`, if that package belongs to the system image and was not updated. An update is refused because with a public key anybody can sign one. If the system app gets a private key and updates outside the image, this has to be revisited.

## 2. No token dispenser (2026-12-17)

The plan expected one for the anonymous mode. gplayapi 4 does not need it: a device check-in without an account is enough for details and delivery of free apps, and search works through the public website. This was tried on 2026-12-17 (`make network`: search, details, delivery, one file downloaded and its hash matched). A dispenser would be a third party that sees the phone's address and hands out accounts shared by strangers, so none is built in and none can be configured. The price: if Google closes this way, the anonymous mode stops working until somebody decides otherwise.

## 3. gplayapi 4.0.1 from Maven Central (2026-12-17)

`com.auroraoss:gplayapi`, GPL-3.0-or-later, source at `gitlab.com/AuroraOSS/gplayapi`, commit `5bca6968a1c955b88a311a3b571296fd12464727`. 4.0.0 asks for details in a form that Play now answers with nothing. The version was a day old when it was pinned; its artifact is fixed by SHA-256 in `gradle/verification-metadata.xml`, like everything else the build loads. The plan's group `com.aurora` was wrong.

## 4. JSON over one Binder transaction instead of AIDL (2026-12-17)

`device` has to call the store without taking in GPL code. One transaction with a documented JSON message needs no shared interface file, is capped in one place, and can be fuzzed without Android. Files go as descriptors beside the JSON.

## 5. The caller gets descriptors, not a path (2026-12-17)

The plan had a `destDir` parameter. A path from the caller would make the store write where the caller points. Read-only descriptors need no shared folder and no permission on either side.

## 6. The device number does not come from microG (2026-12-17)

The plan wanted to read microG's GSF id. gplayapi checks in by itself and uses the number it gets with the token. Reading microG's number would need one more permission and would tie the store's traffic to microG's without a gain we could show. The account token does come from microG, so there is one sign-in.

## 7. The manual sign-in uses Android's WebView as it is (2026-12-17)

No androidx.webkit, so passkeys probably do not work on the page; a password with a second factor should. Third-party cookies are off.

## 8. The public suffix list is left out of the APK (2026-12-17)

OkHttp ships it for cookies, which are off. It is under MPL-2.0; without it there is one licence less to carry.

## 9. Names are kept in the minified APK (2026-12-17)

R8 removes unused code but renames nothing. The app is free software, and stack traces stay readable without a mapping file.

## 10. A signing key of its own (2026-12-17)

Like `services` and `browser`, this repository has its own key, and `scripts/package.sh` refuses to release an APK with any other signer. The job that holds the key does not run Gradle: it only signs the APK that the build job made. Both jobs take mise by version and SHA-256, and `mise.lock` fixes the JDK the same way, because `apksigner` runs on it next to the key.

## 11. The smoke test on Android is run by hand, with a hook in the system app (2026-12-17)

The store serves only `app.popcan.device` from the system image, so a test has to be that app. `scripts/smoke.sh` builds it from the sources of `device` with one more class and puts it into a throwaway image; the store gets no test switch. The alternative, an empty test app under that package name, would leave the phone without its home screen and network helper. CI does not run it, because it needs binder and asks Google.

## 12. v0.1.0 goes out with the first push (2026-12-17)

The minified app passed the [smoke test](SMOKE.md) on the device image, so the first push releases it. Nothing that needs a Google account has run yet. The device image will carry the store switched off until the owner turns it on, and what a real sign-in shows goes into a later version.

## 13. Reviews come from the public website in every mode (2026-12-17)

gplayapi 4.0.1 has `ReviewApi`, but it refuses a session without an account and offers no order by usefulness. The website answers without an account, sorts both ways and gives the version, the date and the developer's reply. The store therefore sends the website's review request (`oCPfdb`) itself, through gplayapi's public `WebClient`, to the address that search already uses, so `GuardEngine` lets nothing new out. It also means that Google does not tie read reviews to the owner's account. This was tried on 2026-12-17 (`make network`: two pages in both orders, and an unknown app). The price: the request is not documented and the answer is read by position, so Google can break it at any time; `make network` shows it.

## 14. The smoke test builds the image of `device` (2026-12-17)

Since `device` carries the store and microG and keeps them off in `services.jar`, a layer on top of the published image would test another switch than the one phones have. The smoke test now builds the image from the sources of `device`, with the store and microG under test in place of the pinned ones, and turns them on with `services.configure`. It takes longer, and in return the allowlist, the ahead-of-time compilation and the system app's own client of the store are tested with the new APK before `device` raises its pin.
