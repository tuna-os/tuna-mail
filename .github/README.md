# Tuna Mail

Tuna Mail (`org.tunaos.mail`) is the email app of TunaOS for Android: Thunderbird for Android with
native [Tuta](https://tuta.com) and [Proton Mail](https://proton.me/mail) accounts next to IMAP and
POP3. It is built from this soft fork of
[thunderbird/thunderbird-android](https://github.com/thunderbird/thunderbird-android) as a third app
beside upstream's K-9 Mail and Thunderbird, from the same shared code, and installs beside both.
Android 7.0 (API 24) or later.

It is not Thunderbird, and it is not affiliated with or endorsed by Mozilla, MZLA Technologies, Tuta
or Proton.

## Status

The first release is
[`tunamail-v0.1.0`](https://github.com/tuna-os/tuna-mail/releases/tag/tunamail-v0.1.0) (18 December
2026).

| Feature | State |
|---|---|
| IMAP and POP3 accounts | Upstream's code, as in Thunderbird for Android |
| Tuta accounts | **Experimental** |
| Proton Mail accounts | **Experimental** |
| Gmail and Microsoft 365 / Outlook.com sign-in | Not available: no OAuth registrations yet ([#16](https://github.com/tuna-os/tuna-mail/issues/16)) |
| Renaming and deleting Tuta and Proton folders | No screen for it yet ([#55](https://github.com/tuna-os/tuna-mail/issues/55)) |

Experimental means that the Tuta and Proton code is written and passes tests against simulated
servers, but nobody has recorded a check on a real phone with a real account yet
([#9](https://github.com/tuna-os/tuna-mail/issues/9)). Do not make Tuna Mail your only way to
reach a Tuta or Proton account.

## Install

Tuna Mail is distributed as signed APKs on this repository's
[GitHub releases](https://github.com/tuna-os/tuna-mail/releases). There is no Play Store or F-Droid
listing. Thunderbird's store listings are a different app.

**Download the APK** from the latest release:

- `tuna-mail-<version>-arm64-v8a.apk` for phones and tablets;
- `tuna-mail-<version>-x86_64.apk` for x86_64 devices and emulators.

Open it on the device and allow your browser or file manager to install apps when Android asks.

**Or install with [Obtainium](https://obtainium.imranr.dev/)**, which follows the releases and
updates the app (see [Updates](#updates)). With Obtainium installed, tap this on the device:

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.tunaos.mail%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ftuna-os%2Ftuna-mail%22%2C%22author%22%3A%22tuna-os%22%2C%22name%22%3A%22Tuna%20Mail%22%2C%22additionalSettings%22%3A%22%7B%5C%22filterReleaseTitlesByRegEx%5C%22%3A%20%5C%22%5ETuna%20Mail%20%5C%22%2C%20%5C%22versionExtractionRegEx%5C%22%3A%20%5C%22%5B0-9%5D%2B%28%5C%5C%5C%5C.%5B0-9%5D%2B%29%2A%5C%22%2C%20%5C%22includePrereleases%5C%22%3A%20false%2C%20%5C%22autoApkFilterByArch%5C%22%3A%20true%7D%22%7D"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="54"></a>

The link fills in every setting and picks the APK for your device. To add it by hand, tap
**Add App**, enter `https://github.com/tuna-os/tuna-mail`, and before tapping **Add** set:

| Setting | Value |
|---|---|
| Filter release titles by regular expression | `^Tuna Mail ` |
| Version extraction regular expression | `[0-9]+(\.[0-9]+)*` |
| Include prereleases | off |

**Verify the download.** Every release APK is signed with the Tuna Mail release key, whose
certificate SHA-256 is

```
41:47:22:60:29:05:33:43:2A:BF:DB:7D:80:11:FE:A8:25:67:9D:74:FB:36:03:6D:32:C6:31:D7:5B:F1:E8:AD
```

Check it, and the release's `SHA256SUMS`, with:

```sh
sha256sum -c SHA256SUMS --ignore-missing
apksigner verify --print-certs tuna-mail-<version>-arm64-v8a.apk
```

`apksigner` (from the Android SDK build tools) prints `Signer #1 certificate SHA-256 digest:` with
the same value, without the colons and in lower case. Android refuses an update signed with any
other key, so a later release can only replace an install made from these APKs.

## Updates

Releases are tagged `tunamail-v<version>` and published as "Tuna Mail <version>". Obtainium checks
for them and installs the new APK; a manually installed APK is updated by installing the next
release's APK over it, which keeps your accounts and mail. The release notes link the exact source
and the Tuta and Proton SDK versions each build used.

## Accounts

- **Tuta** (experimental): native, through the Tuta SDK. Sign in with the address and
  password, and an authenticator code if the account has one; Tuna Mail keeps the session, never the password.
  Confidential (password-protected) mail to people outside Tuta, from the composer's menu.
  Addresses on a custom domain are recognized by their MX record.
- **Proton Mail** (experimental): native, without Bridge, through Proton's own libraries. Sign in
  with the password, then the authenticator code, mailbox password or CAPTCHA Proton asks for. Proton has no
  push for other clients, so the app checks for new mail: every 30 seconds while the screen is on,
  every 2 minutes on a metered network and every 5 minutes while the screen is off.
- **IMAP and POP3:** any provider, as in Thunderbird for Android.
- **Gmail and Microsoft 365 / Outlook.com:** upstream's OAuth sign-in needs Tuna Mail's own
  registrations ([oauth.md](../docs/tunamail/oauth.md)), which release builds do not have yet; until
  then they offer password sign-in, which Google and Microsoft refuse for most accounts.

Security keys (U2F, WebAuthn) are not supported as a second factor for Tuta or Proton. How the
native accounts work, and their limits, is in [providers.md](../docs/tunamail/providers.md).

## Build from source

Builds run in a pinned container with JDK 21, the Android SDK and NDK, Rust and Go
([`tools/build-env/Containerfile`](../tools/build-env/Containerfile)), through podman:

```sh
git clone https://github.com/tuna-os/tuna-mail.git
cd tuna-mail
tools/build-env/run.sh --build-image
tools/build-env/run.sh ./gradlew :app-tunamail:assembleDebug
```

The APKs land in `app-tunamail/build/outputs/apk/debug/`. The Tuta and Proton SDKs are downloaded
as pinned, checksummed releases on the first build. A debug build is `org.tunaos.mail.debug` and
installs beside a release. Building, the resource limits `run.sh` applies, signing and releasing
are in [MAINTAINING.md](../docs/tunamail/MAINTAINING.md#building).

## Relationship to upstream

This repository is a soft fork of
[thunderbird/thunderbird-android](https://github.com/thunderbird/thunderbird-android). It adds the
`:app-tunamail` app and the Tuta and Proton backends in files of its own, and merges upstream's
`main` every week, never rebasing. Everything that is not Tuta, Proton, the Tuna Mail app or fork
plumbing goes to upstream first; [MAINTAINING.md](../docs/tunamail/MAINTAINING.md) has the rules,
and [`tools/tunamail/touchpoints.txt`](../tools/tunamail/touchpoints.txt) lists the few upstream
files the fork changes. The K-9 Mail and Thunderbird apps built from this repository are
upstream's.

Neither Tuta nor Proton endorses third-party clients built this way; use those accounts knowing
that.

GitHub shows this page in place of the repository's [`README.md`](../README.md), which stays
upstream's own so the weekly merge never conflicts on it.

## Licence

Tuna Mail is distributed under the GNU General Public License v3.0 or later (GPL-3.0-or-later):
it links the [Tuta](https://github.com/tuna-os/tuta-unofficial-sdk) and
[Proton](https://github.com/tuna-os/proton-unofficial-sdk) SDKs, which are GPL-3.0-or-later. The
source in this repository, upstream's and the fork's own, is Apache-2.0 ([LICENSE](../LICENSE),
[NOTICE](../NOTICE)), and K-9 Mail and Thunderbird builds from it keep that licence.

## Issues

Report problems with Tuna Mail, and anything about Tuta or Proton accounts, on
[tuna-os/tuna-mail's issues](https://github.com/tuna-os/tuna-mail/issues). A bug that also happens
in Thunderbird for Android belongs
[upstream](https://github.com/thunderbird/thunderbird-android/issues); please don't report Tuna
Mail there.
