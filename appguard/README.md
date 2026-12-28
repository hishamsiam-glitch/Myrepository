# AppGuard – parental control for the kids' tablets, managed from your phone

AppGuard is a two-part Android app:

| APK | Install on | What it does |
|-----|------------|--------------|
| `AppGuard-parent-*.apk` | the parent's phone | Holds the **master copy** of the rules for every tablet. Shows each tablet's status and today's usage, answers "Ask parent" requests with one tap, and sends rule changes to the tablets. |
| `AppGuard-child-*.apk` | each kid's tablet (Samsung Tab S9 or any Android 8+) | Enforces the rules: only allowed apps run, only inside their time windows and daily limits; websites are filtered inside the browser; everything else shows a full-screen **Blocked by AppGuard** page with an **Ask parent** button. |

Rules you can set per tablet:

* **App mode** – *only allowed apps can be used* (recommended) or *everything except blocked apps*.
* Per app: allowed / blocked, **time windows** (e.g. Mon–Fri 16:00–18:00, Sat–Sun 10:00–20:00), a **daily limit** in minutes, or *always allowed* (Phone, Calculator…).
* **Screen time** for the whole tablet: time windows outside of which only always-allowed apps work, plus a daily limit.
* **Websites**: an allow-list (or block-list) of domains, each with optional time windows. `youtube.com` covers `m.youtube.com` too.
* **Temporary unlocks**: "YouTube for one more hour today", from the phone or by entering the parent PIN on the tablet.
* Android Settings is locked on the tablet (so the service cannot be switched off); the PIN unlocks it for 10 minutes.

No server is needed. The phone and the tablets exchange small messages through **one shared email account** (a dedicated Gmail account works best). The tablets check it every few minutes; rule changes typically arrive within 1–3 minutes.

## 1. Create the family mailbox (once)

1. Create a new Gmail account just for AppGuard, e.g. `family.appguard@gmail.com`.
2. Turn on 2-Step Verification, then create an **App password** (Google Account → Security → 2-Step Verification → App passwords). Keep the 16-character password handy.
3. (Gmail enables IMAP by default; if not: Gmail → Settings → See all settings → Forwarding and POP/IMAP → Enable IMAP.)

## 2. Parent phone

1. Install `AppGuard-parent-2.0.0.apk` (from `release/` or the *AppGuard (latest build)* GitHub Release). This APK has no accessibility service, so Google Play Protect installs it normally.
2. Open AppGuard → enter the mailbox (choose the Gmail preset, address + app password) → **Test mailbox connection** → Save.
3. Choose the **parent PIN**. It is sent to every tablet and unlocks things there.

## 3. Each tablet

1. Install `AppGuard-child-2.0.0.apk`. **Play Protect will refuse it** ("App blocked to protect your device") because it contains an accessibility service. Either turn scanning off for the install (*Play Store → profile picture → Play Protect → gear → Scan apps with Play Protect → off*, install, turn it back on), or install over USB with `adb install AppGuard-child-2.0.0.apk`. On Samsung also switch off *Settings → Security and privacy → Auto Blocker* if it refuses the install outright.
2. Open AppGuard → enter the child's name and the **same mailbox** → Save.
3. Work through the setup checklist:
   * **Accessibility service** – on Android 13+ first open *Settings → Apps → AppGuard → ⋮ → Allow restricted settings*, then enable *AppGuard protection* under Accessibility.
   * **Device administrator** – stops uninstalling without the PIN.
   * Notifications, battery-optimisation exemption, *Display over other apps*.
4. Tap **Sync now**. The tablet now appears on the parent phone.

Nothing is blocked until the parent phone has sent rules for that tablet.

## 4. Set the rules on the phone

Tap a tablet → set its name, app mode, screen time, then **Apps** (the list the tablet reported; tap an app to allow it, add time windows, a daily limit) and **Websites**. **Save & send to tablets**. Use *Copy rules from another tablet…* for the other kids.

When a child taps **Ask parent** on the block screen, the phone shows a notification and a request card with **30 min / 1 hour / Always / Deny**. The tablet picks the answer up within a minute or two.

### Optional: device-owner hardening

On a tablet that has no Google account added yet (factory-reset state) you can make AppGuard the device owner over USB, which blocks factory reset from Settings, safe mode, USB debugging and uninstalling:

```bash
adb shell dpm set-device-owner com.hishamsiam.appguard/.GuardDeviceAdminReceiver
```

## How the sync works

Every message is sent from the family mailbox to itself with an `X-AppGuard-Type` header:

| Type | Direction | Content |
|------|-----------|---------|
| `CONFIG`  | phone → tablets | the whole family configuration (JSON); newest version wins, older copies are archived by the phone |
| `STATUS`  | tablet → phone | name, installed apps, foreground app, today's usage, applied rules version |
| `REQUEST` | tablet → phone | "Ask parent" for an app or website |

The phone archives `STATUS`/`REQUEST` messages after reading them, so the mailbox stays small. Anyone who knows the mailbox password can change the rules, so keep the app password private; it is stored only inside the apps.

## Building

```bash
cd appguard
./gradlew assembleChildRelease assembleParentRelease
# app/build/outputs/apk/child/release/app-child-release.apk
# app/build/outputs/apk/parent/release/app-parent-release.apk
```

Every push touching `appguard/` builds both APKs on GitHub Actions and publishes them as the `appguard-latest` GitHub Release (`.github/workflows/build-appguard.yml`).

`tools/build-without-sdk.sh child|parent` builds the same APKs with only aapt2, kotlinc, d8 (from `r8.jar`), zipalign and apksigner, for machines that cannot reach `dl.google.com`; its header says where each tool comes from.

`keystore/appguard-release.jks` (password in `keystore/keystore.properties`) is committed on purpose so every build is signed the same way and installs over the previous one. Do not reuse it for a Play Store app.

## Project layout

```
appguard/app/src/main/java/com/hishamsiam/appguard/
  Model.kt                      Window, Rule, Grant, DeviceRules, FamilyConfig, DeviceStatus, ChildRequest (+JSON)
  Policy.kt                     allow/deny decisions from rules, usage and grants (child)
  Store.kt                      local state for both roles; role detection by build flavor
  Usage.kt                      per-day foreground minutes per app (child)
  Sync.kt / MailClient.kt       the mailbox relay: CONFIG / STATUS / REQUEST
  SyncJob.kt                    15-minute background sync (both roles)
  GuardAccessibilityService.kt  foreground/app + browser URL watcher, usage counter, block trigger (child)
  BlockedActivity.kt            block page with "Ask parent" and PIN unlock (child)
  ChildMainActivity.kt          status + setup checklist + today's rules (child)
  ParentMainActivity.kt         tablets, requests, sync (parent)
  DeviceRulesActivity.kt        rules for one tablet (parent)
  RuleListActivity.kt           app / website lists (parent)
  RuleDialogs.kt                rule and time-window editors (parent)
  MailboxSetupActivity.kt       shared mailbox credentials (both)
  GuardDeviceAdminReceiver.kt   device admin / device-owner hardening
app/src/parent/AndroidManifest.xml   removes the accessibility service for the parent flavor
```

## Limitations

* Blocking relies on the accessibility service; a child who can reach Android Settings could switch it off, which is why Settings is locked by default and device-owner mode is recommended for determined kids.
* Website filtering reads the browser's address bar (Chrome, Samsung Internet, Firefox, Edge, Brave, Opera, DuckDuckGo and others). An unknown browser is treated as a plain app.
* Latency is the sync interval: tablets poll every 3 minutes while the service runs (every minute after a request), the phone every minute while AppGuard is open and every 15 minutes in the background.
