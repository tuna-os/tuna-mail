# Verifying Tuta and Proton on a device

Tuta and Proton accounts have only been tested by JVM unit tests and `assembleDebug`. This runbook is for a
person with an arm64 Android phone and the **test** accounts. It follows the checklist of
[issue #9](https://github.com/tuna-os/tuna-mail/issues/9) in the same order. Work through it, tick the boxes in the
issue and file one bug per failure (see "Reporting").

How the providers work is in [providers.md](providers.md).

## Prerequisites

- An arm64 Android phone with USB debugging on, and `adb` on your computer (`adb devices` lists the phone).
- The Tuta and Proton **test** accounts. Never use a personal account. Their addresses, passwords, the Tuta TOTP
  seed and the Proton mailbox password are in the vault; take them from there and do not copy them into the
  issue, a bug, a log or this repository.
- An authenticator app with the TOTP seeds of both test accounts. Both sign-ins support authenticator-app codes
  only, not security keys.
- A second device or a browser signed in to each test account, to see what the phone did on the server.

### Get the APK

Either build a debug APK (see "Building" in [MAINTAINING.md](MAINTAINING.md)):

```bash
tools/build-env/run.sh ./gradlew :app-tunamail:assembleDebug
adb install -r app-tunamail/build/outputs/apk/debug/app-tunamail-arm64-v8a-debug.apk
```

The debug app's id is `org.tunaos.mail.debug`. Or download the `arm64-v8a` APK from a
[release](https://github.com/tuna-os/tuna-mail/releases) (`tunamail-v<version>` tags):

```bash
adb install -r tuna-mail-<version>-arm64-v8a.apk
```

The release app's id is `org.tunaos.mail`. Use the file name of the asset you downloaded. Where a step says
`<app id>`, use the id of the build you installed. Only the debug build lets `run-as` (used below) look at the
app's files.

Clear the log before each section: `adb logcat -c`.

## 1. The APK installs and starts; the native libraries load

1. Check the APK contains the native libraries:

   ```bash
   unzip -l app-tunamail-arm64-v8a-debug.apk | grep -E 'lib/arm64-v8a/.*\.so'
   ```

   Expect at least `lib/arm64-v8a/libtuta_ffi.so` (Tuta, Rust), `lib/arm64-v8a/libgojni.so` (Proton, gomobile)
   and `lib/arm64-v8a/libjnidispatch.so` (JNA, which the Tuta SDK uses to reach `libtuta_ffi.so`).

2. Install it (`adb install -r`). Expect `Success`.

3. Watch the log while you start the app from the launcher:

   ```bash
   adb logcat -c
   adb logcat -v time | grep -E 'UnsatisfiedLinkError|tuta_ffi|gojni|jnidispatch|AndroidRuntime|FATAL EXCEPTION'
   ```
4. The libraries load lazily, on first use, so the full check is the sign-in of each provider in sections 2
   and 3: the sign-in screen must get past "Signing in…" to an answer from the server.

**Expected:** the install succeeds, the app starts to the account setup (or the message list), and the sign-ins
in sections 2 and 3 reach the provider's servers.

**Failure:** a library missing from `unzip -l`; `UnsatisfiedLinkError`, `NoClassDefFoundError` or a crash
(`FATAL EXCEPTION`) at start or at the first sign-in; a Tuta sign-in that ends with "Signing in to Tuta failed.
Try again later." or a Proton one with "Proton refused the sign-in. Try again later." with no network problem.
Include the exception's class and message, not its arguments.

## 2. Tuta

Sign-in code: `feature/tunamail/tuta` (`TutaSignInScreen`). Backend: `backend/tuta`. The test account needs a
TOTP second factor.

1. In the app, add an account and enter the Tuta test address. The setup recognises Tuta's domains and moves on
   to "Sign in to Tuta" after the password step. For an address on a custom domain whose MX points at Tuta, it
   does the same, and asks you to confirm the unverified MX answer when it was not DNSSEC-signed. When setting
   the address up by hand, pick Tuta on the account type screen.
2. Enter the account password. The screen then shows "Your account asks for a second factor": enter the
   6-digit authenticator code.
3. Check the error paths once, with a deliberately wrong password ("Tuta did not accept this address and
   password.") and a wrong code ("That code was not accepted. Wait for the next code and try again."). A
   rejected code must not lock the account out; if Tuta rate-limits you, wait.
4. Finish the account options. **Expect:** the account exists and its folders and mail appear.
5. **Sync:** pull to refresh; the Inbox matches the web client. Open the other folders.
6. **Read:** open a message, including one with an attachment and one with HTML. Its body shows. Opening it
   marks it read; confirm in the web client.
7. **Flag:** star a message. Tuta has no star, so the app keeps flags as a label named "Flagged". Check the
   label on the message in the web client, and unflag it. On a plan that has no room for another label, a
   notification "Flags stay on this device" appears; tapping it opens "Label for flags", where you choose an
   existing label.
8. **Move:** move a message to another folder; check the web client. (Copy is hidden: Tuta has no server-side
   copy.)
9. **Delete:** delete a message from the Inbox. It moves to Trash. Delete it from Trash: it is gone for good.
10. **Send:** write a message to a second address you own (a test address, not a personal one) and send it. It
    arrives, and a copy is in Tuta's Sent folder (the app does not upload one itself).
11. **Drafts:** save a draft and leave the composer. It shows in Drafts on the phone and in the web client.
    Open it, edit it, save again: there is still one draft. Send it: the draft goes away.
12. **Push:** leave the app open on the Inbox (or in the background with push enabled for the account) and send
    a message to the test address from elsewhere. **Expect:** it appears in the Inbox, and a notification shows,
    within seconds and without a manual refresh. `adb logcat -s TutaPusher` shows reconnects ("Tuta watch ended;
    reconnecting in …"); a loop of them is a failure.

**Failure:** any step whose result is not as written, a stuck sign-in, a crash, a notice that the account needs
signing in again right after signing in, or messages that differ from the web client.

Useful log tags: `TutaSync`, `TutaPusher`, `TutaLabels`, `TutaRecipientLookup`:

```bash
adb logcat -v time -s TutaSync TutaPusher TutaLabels TutaRecipientLookup
```

## 3. Proton

Sign-in code: `feature/tunamail/proton` (`ProtonSignInScreen`, `HumanVerificationView`). Backend:
`backend/proton`. The test account needs a TOTP second factor, and the mailbox password if it uses one.

1. Add an account with the Proton test address (Proton domains, and custom domains whose MX is Proton's, are
   recognised; otherwise pick Proton on the account type screen). The setup moves to "Sign in to Proton Mail".
2. Enter the account password.
3. If Proton asks for a human check, "Proton wants to make sure you are human" appears with a WebView holding the
   CAPTCHA. Solve it. **Expect:** the sign-in continues. If the WebView is too old, the app says so (update
   Android System WebView and try again). Cancelling it must end with "Sign-in needs the human verification. Sign
   in again to repeat it." and no account. A failed check asks again.
4. Enter the 6-digit code ("Enter the 6-digit code from your authenticator app"). A code that is not six digits
   is refused by the app; a wrong one gives "Proton did not accept this code".
5. If the account has a separate mailbox password, the app asks for it ("Mailbox password"); a wrong one gives
   "This mailbox password does not unlock your mail."
6. Finish the account options. **Expect:** the account exists, with Proton's folders and its labels.
7. **Sync:** the Inbox and other folders match the web client.
8. **Read:** open a message (plain, HTML, with an attachment); opening marks it read.
9. **Star:** star and unstar a message; check the star in the web client.
10. **Labels:** the account's labels show as folders. Apply and remove a label, check in the web client.
11. **Move:** move a message to another folder, and copy one (Proton supports copy, unlike Tuta); check the web
    client.
12. **Delete:** delete a message from the Inbox: it moves to Trash. Delete it from Trash: gone for good.
13. **Empty Trash:** put a few messages in Trash and use the empty-folder action on Trash (and Spam). Both empty.
    The menu action only appears when viewing Trash or Spam; the backend also refuses to empty any other folder.
14. **Send:** send a message to a second test address. It arrives, and Proton files the copy in Sent (the app
    does not upload one).
15. **Drafts:** save, edit and send a draft as for Tuta in section 2, step 11.
16. **Polling:** Proton has no push connection; the app polls Proton's event stream. Send a message to the test
    account from elsewhere and time its arrival. **Expect:** with the screen on and an unmetered network, the
    Inbox updates within about 30 seconds; on a metered network about 2 minutes; with the screen off about
    5 minutes. Other folders: 5 minutes with the screen on, 15 with it off
    (`backend/proton/.../ProtonPollSchedule.kt`). Anything faster than 30 seconds is also a failure.

**Failure:** any step whose result is not as written; no way past the CAPTCHA; a blank WebView; a crash; a
sign-in prompt right after signing in; messages that differ from the web client; polling slower than above.

Useful log tags: `ProtonBackend`, `ProtonBackendPusher`, `ProtonMessageSync`, `ProtonMailProvider`:

```bash
adb logcat -v time -s ProtonBackend ProtonBackendPusher ProtonMessageSync ProtonMailProvider
```

## 4. The session survives an app restart

`TunaSessionStore` keeps each account's session in one AES-GCM file per account, named `<account UUID>.session`,
in `tuna-sessions` in the app's no-backup directory. The key is made in the Android Keystore and never leaves it.

1. With a Tuta account and a Proton account signed in, check the files exist (debug build only):

   ```bash
   adb shell run-as org.tunaos.mail.debug ls -l no_backup/tuna-sessions
   ```

   **Expect:** one `<uuid>.session` file per provider account, and no other `.session` files. Only list them.
   Do not print, pull or copy their contents: they are credentials.

2. Stop the app: `adb shell am force-stop <app id>`. Better, also remove it from the recent apps, and restart the
   phone once.

3. Start the app. **Expect:** no sign-in screen. Each account syncs, shows its mail, and sending works, without
   a password or code.

4. List the files again as in step 1. **Expect:** the same files.

**Failure:** a sign-in prompt, an "authentication failed" notification or an empty account after the restart;
a file missing or changed in name. A session file that no longer decrypts (for example after a Keystore reset or
data restored onto another device) is deleted by the store and the account then needs to sign in again; that is
expected there but not after a plain restart.

## 5. Removing the account revokes its session

`TunaAccountCleaner` watches the account list. When an account disappears, it revokes the account's session at
the provider and deletes the session file.

1. Note the number of files from section 4 step 1. In the web client, note the account's active sessions where
   the provider shows them (Tuta: the login/session settings; Proton: the security settings).
2. In the app, remove the Tuta account (account settings, then remove the account). Wait a few seconds.
3. List the files again: the removed account's `.session` file must be gone and the other account's still there.
4. In the provider's web client, the app's session must no longer be listed, or must not keep working.
5. Repeat for the Proton account.
6. As a check of the cleanup after the app died, remove an account, force-stop the app at once, and start it
   again: `TunaAccountCleaner` also runs at start, so the orphaned file goes then.

**Expected:** the file is gone after removal; the server-side session is gone. A failure to revoke is logged and
does not stop the file's deletion: `adb logcat -s ProtonMailProvider` shows "Could not revoke a Proton session";
`adb logcat -s TutaProvider` shows "Could not revoke a Tuta session".

**Failure:** the file still exists after removal and a restart; the session is still active at the provider.
That is a leaked credential: report it as a security problem in a private report
(see [SECURITY.md](../../.github/SECURITY.md)), not a public issue.

## Reporting

1. Tick the matching box in [issue #9](https://github.com/tuna-os/tuna-mail/issues/9) as each item passes. Leave
   a box that fails unticked.

2. File one bug per failure. Give the app version and id, the phone's model and Android version, the section and
   step number, what you expected and what happened.

3. Attach the `adb logcat` excerpt around the failure, and remove everything private from it first: mail
   addresses, tokens, session data, account UUIDs, passwords and codes, and message subjects and bodies. Never
   attach a session file or its contents.

