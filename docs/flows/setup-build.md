<!-- part of docs/flows/ (index: README.md) -->
Path shorthands (`K/`, `L/`, `UI/`, `P/`): see `README.md`. No line numbers: grep the function name.

## 4. Setup, build, release

### 4.0 Facts
- Version: `android/gradle.properties` `kg.version` + `kg.code` (one place, both apps; `app/build.gradle.kts`, `parent/build.gradle.kts`).
- Package `dev.kidguard`; Device Owner admin `dev.kidguard/.Admin`; accessibility `dev.kidguard/dev.kidguard.Acc`; LAN port 8770.
- Flavors (`app/build.gradle.kts`): `kid` (`dev.kidguard`, kidguard.apk), `home` (`dev.kidguard.home`, kidguard-home.apk, launcher only, no libadb native libs). Parent app = `:parent` (`dev.kidguard.parent`, kidguard-parent.apk).
- One signing key `android/app/signing.jks` (git-ignored, pw hardcoded in both build.gradle files, `app/build.gradle.kts`, `parent/build.gradle.kts`). Same key = self-update works, QR checksum valid, HomeExport provider trusts Home. Back it up: `scripts/keys.sh backup` (password-locked file, keep it elsewhere), `restore` on a new computer.
- Repo `nikhil-s-archive/kidguard` (origin). Site `kidguard.nikhil-s-archive.workers.dev`. APK URL `https://github.com/nikhil-s-archive/kidguard/releases`.

### 4.1 SETUP flows (all end in: KidGuard is Device Owner + 4 grants + accessibility on)
Contract: `docs/protocol.md` "Setup steps" (9 items). AGENTS.md says setup.sh, setup.ps1, install.html, SelfSetup.kt must stay in sync.

First run on the child app (`SetupSteps.chooser`): two cards with pros/cons: "Cơ bản: giữ tài khoản" (first; "Tự cài qua Wi-Fi" -> SelfSetupActivity `EXTRA_BASIC` = `SelfSetup.wantBasic`: no account check, no `set-device-owner`, `set-active-admin` + the same grants + `AutoGrant.missing` (location incl. background, notifications); "Bật tay từng bước" -> the checklist, flag `setup_ask/firstChoice`) and "Device Owner: mạnh nhất" -> SelfSetupActivity as before. Setup end (SelfSetup done, or the checklist complete = last row "Ghép máy bố mẹ") opens the pairing code + QR for 10 min (`Store.codeRevealUntil`). After release (`Store.released`) MainActivity shows one card (`rel_title`).

#### 1a. QR provisioning (factory-reset phone, setup wizard)
- Trigger: parent opens `/qr` (worker `relay/src/index.js` serves `ui/qr.html`; also static in repo `ui/qr.html`), fills Wi-Fi + APK URL, child taps 6x on the welcome screen and scans.
- `ui/qr.html` `DEF = /*KG*/{component, checksum, apkUrl}/*KG*/` (inlined by build.sh); builds `PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION` + `..._SIGNATURE_CHECKSUM`; validates https + checksum present.
- Phone side: `setup/Provisioning.kt` `ProvisioningModeActivity` answers FULLY_MANAGED_DEVICE; `PolicyComplianceActivity` returns OK. Manifest `AndroidManifest.xml` (GET_PROVISIONING_MODE, ADMIN_POLICY_COMPLIANCE).
- Wizard installs APK from URL, verifies cert SHA-256 (url-safe base64), sets Device Owner. NO adb steps run, so no usage-stats / WRITE_SECURE_SETTINGS / accessibility grants.
- After that: the "Việc cần làm" card (`ui/SetupSteps.kt`) on MainActivity walks the child through "restricted settings" (API 33+), Accessibility, Usage access, battery, OEM auto-start. "Secure settings" yes/no is a row in "Bảo vệ và quyền" (MainActivity.refresh).
- Gotchas: checksum is tied to signing.jks (AGENTS.md); `ui/provision.json` is rewritten by build.sh; QR needs Android 10+ wizard flow ("QR 6 taps"); apkUrl must be https and fetched by the wizard (GitHub latest redirect).

#### 1b. scripts/setup.sh (macOS/Linux) and scripts/setup.ps1 (Windows), USB adb
- Trigger: user runs `./setup.sh [-y] [apk]` with USB debugging on, phone accounts removed (app accounts stay: step 1b below). Several devices: `ANDROID_SERIAL=<serial>`.
- setup.sh steps: APK pick (local `kidguard.apk`, `../build/kidguard.apk`, else download latest + sha256 verify); adb or offer to download platform-tools; exactly 1 device; confirm model; `chk()` treats output matching Error|Exception|denied|Failure as failure.
  [1] `adb install -r -g`; [2] `dpm set-device-owner` + verify via dumpsys; [3] GET_USAGE_STATS; [4] WRITE_SECURE_SETTINGS + optional WRITE_SETTINGS, allow_dnd, allow_listener NotifDots; [5] accessibility merge; [6] deviceidle whitelist; [7] `am start MainActivity`; [8] print LAN URL; ColorOS hint.
- setup.ps1 same order: install, owner, grants, a11y, idle, start, ColorOS.
- Step 1b (both scripts, after install): `dumpsys account` -> keepable app authenticators (`pm list packages -3`) -> `pm disable-user`, wait 14 s, `sync`, `adb reboot`, wait boot, `set-device-owner` retried up to 2 min ("accounts" lingers ~30 s after boot), then ALWAYS `pm enable` (EXIT trap / `Fail` + `apps-off.txt` for a crash). Phone (system-authenticator) accounts: stop + message. Tested on an Android 14 AVD (setup.sh); setup.ps1 not run.
- Gotchas: needs phone accounts (system authenticators) removed (DO restriction); the reboot sooner than ~10 s after `pm disable-user` loses the state; Xiaomi needs "Install via USB" + "USB debugging (Security settings)"; ColorOS needs "Disable permission monitoring" (hint printed on error); INSTALL_FAILED_UPDATE_INCOMPATIBLE = different signature (setup.sh).

#### 1c. WebUSB installer `ui/install.html` (Chrome/Edge, no tools)
- Step 1 has a radio "Cơ bản: giữ tài khoản" (default) / "Device Owner" with pros/cons; basic skips the account step and Device Owner (`wantBasic()`), the "remove accounts" bullet shows only for Device Owner. setup.sh `--basic` / setup.ps1 `-Basic` do the same.
- Trigger: `/install` on the worker (`relay/src/index.js`) or open file. Tango ADB bundled inline (`install.html`; rebuild `ui/vendor/build.sh`).
- connect; `loadApk`: tries `fetch("kidguard.apk")` same-origin, else file picker (`isApk` PK check). SHA-256 checked against `version.json` next to it (fail closed) and package `dev.kidguard` checked in the picked file (`isKidGuardApk`); the worker has no `/kidguard.apk` route yet, so on the relay it always falls to the picker (GitHub release downloads send no CORS headers).
- `sh`/`must` same error regex; steps: `pm install -r -g /data/local/tmp/kidguard.apk` (push via sync, then rm), `dpm set-device-owner`, usage stats, secure settings + optional trio, accessibility merge, deviceidle, `am start`, LAN IP via wlan0 / route, ColorOS check.
- Step 1b in JS: `planAccounts` (same as `SelfSetupLogic.planAccounts`), list in `localStorage["kg.appsOff"]`, `adb.power.reboot()` then `reconnectAfterReboot` (`manager.getDevices()`, same serial, 3 min), `reenableApps()` in the `finally` of the install click + banner `#appsoff` (button reconnects first). Not run in a real browser/WebUSB.
- Gotcha: another adb server holding the USB interface -> message at ("adb kill-server").

#### 1d. SelfSetup on-phone (no PC): Wireless debugging against itself
- Trigger: MainActivity list row `ui/MainActivity.kt` (`main_self`) -> `setup/SelfSetupActivity.kt`.
- `SelfAdb.kt` (adb key/cert in filesDir, libadb-android + Conscrypt), `SelfSetup.kt`: mDNS port finders; `start()`; `job()`: pair -> connect -> accounts via `dumpsys account`: system-authenticator accounts abort; app accounts -> `restartForAccounts` (grant WSS, `Store.ownerPending`, `pm disable-user`, 14 s, `sync`, `reboot`) and the job ends; after boot `SelfSetup.resume` (from `Boot` and `Guard.onCreate`) reconnects self-adb (`SelfAdb.ensure`), retries `set-device-owner` while Android says "accounts", does the grants, `pm enable` the apps, notification (`finishApps`). Stale > 10 min = apps only. Needs the first unlock after boot. Not run on a real phone -> owner -> usage -> secure + optional trio -> a11y -> idle -> ColorOS probe -> optional `adb_wifi_enabled 0` -> `Guard.start`. Pair code entered from notification reply box because the pairing dialog closes when leaving Settings.
- ColorOS / Realme / OnePlus (2026-11-20): with Developer options > "Disable permission monitoring" off, every adb grant fails (`MANAGE_APP_OPS_MODES` refused). `setup/PermMon.kt` (pure `PermMonLogic`: detect ColorOS by ROM props, `isRow` vi/en/zh text, `probe` of `appops set <pkg> GET_USAGE_STATS allow`): `SelfSetup.job` probes right after pairing; BLOCKED -> `PermMon.open` (Developer options, `Acc` scrolls to the row and outlines it 8 s via `PermMon.onEvent`) and WAITS up to 10 min polling every 3 s (no re-pairing), `permMonWait` drives the notice. `SelfSetupActivity` shows it as step K_PERM on ColorOS; the main checklist (`SetupSteps`) and `OemCheck` step `op_perm` reuse `PermMon.open`. Steps 3-6 keep going after a failure (one notice at the end). setup.sh / setup.ps1 / install.html only print a hint on the same refusal.
- `pairOnly` mode = pair only, keeps shell for later (used by SelfAdb.pair for features without full setup).
- Requires an APK already installed (it is the installer itself) and Wi-Fi; Home flavor strips its native libs, so Home cannot self-setup.
- Pure helpers (unit-tested `SelfSetupLogicTest`): `ok`, `permMonitoring`, `accounts`, `withAccessibility` (`SelfSetup.kt`).

#### 1e. "Setup steps" sync rule
| step | proto | setup.sh | setup.ps1 | install.html | SelfSetup |
|---|---|---|---|---|---|
| install | 1 | yes | yes | yes (pm install) | n/a (already installed) |
| device owner | 2 | yes | yes | yes | yes |
| usage stats | 3 | yes | yes | yes | yes |
| secure settings + optional trio | 4 | yes | yes | yes | yes |
| accessibility | 5 | yes | yes | yes | yes |
| deviceidle | 6 | yes | yes | yes | yes |
| am start | 7 | yes | yes | yes | NO (app already in foreground) |
| LAN URL | 8 | yes | yes | yes | NO (app shows it) |
| ColorOS hint | 9 | yes | yes | yes | yes |
Extra only in SelfSetup: optional Wi-Fi-debugging off; its step 1b runs across a reboot (`resume`). Rule for edits: change protocol.md "Setup steps" + all 4 in one commit.

### 4.2 BUILD flow
- Trigger: `scripts/build.sh` (JDK 17, SDK 35, `ANDROID_HOME` default `~/Library/Android/sdk`; `TRUSTSTORE=` for TLS proxy).
- Steps (`scripts/build.sh`): write `android/local.properties`; create `signing.jks` if missing (keytool, pw `kidguard`), refuses on CI; one gradle call: `testKidDebugUnitTest assembleKidRelease assembleHomeRelease :parent:testDebugUnitTest :parent:assembleRelease`; copy to `build/kidguard.apk`, `kidguard-home.apk`, `kidguard-parent.apk`; `version.json` with the SHA-256 of each (Update.kt, parent Updater, setup scripts read it); `build/version.json` (SHA-256 of each APK); perl-stamp `<span class="ver">v..</span>` in 4 site pages; `scripts/stamp-site.sh` (css/img `?v=<sha10>` cache-bust); QR checksum from apksigner cert digest -> `ui/provision.json` + inline `/*KG*/` in `ui/qr.html`.
- Release build: R8 on (`app/build.gradle.kts`), ABIs arm64-v8a + armeabi-v7a only; debug adds x86_64.
- Debug install: `:app:installKidDebug` / `:app:installHomeDebug` (AGENTS.md). Home + kid must both be installed for launcher changes (memory: poco-home-is-home-flavor).
- Unit tests: `cd android && ./gradlew testKidDebugUnitTest :parent:testDebugUnitTest` (DecideTest, PinTrackTest, SelfSetupLogicTest, HomeEditTest, LauncherLogicTest...). Relay: `cd relay && npm ci && npm test` (`package.json:test` -> `test/run.mjs`, wrangler dev :8793).
- CI `.github/workflows/ci.yml`: on push main + PR; jobs `android` (kid + parent unit tests, `node --check` of every ui/assets script named by index.html), `relay` (npm test). No signing key, no APK build, no release, no Home build, no website deploy.
- Gotchas: output APKs only local (`build/` git-ignored); `:parent` optional `google-services.json` => FCM resources (missing = FCM off); `ignoreAssetsPatterns` keeps install.html/qr.html/vendor out of the APKs `app/build.gradle.kts`.

### 4.3 RELEASE flow (derived from git log; no release script, no CI release)
- Evidence: commits titled `vX.Y.Z: ...` bump gradle.properties + site chip + docs/protocol.md (e.g. ce7a9de touches gradle.properties, 5 site pages, protocol.md). Tags `v0.9.5..v0.9.10` exist (v0.9.10 -> ce7a9de, a plain commit-title match). Update.kt reads `github.com/nikhil-s-archive/kidguard/releases` (`remote/Update.kt`). Hence GitHub Releases must carry assets named exactly `kidguard.apk`, `version.json` (+ `kidguard-parent.apk`, `kidguard-home.apk`, `.sha256`s, versioned copies per protocol.md:685).
- GitHub release: `gh release create vX build/kidguard.apk build/kidguard-home.apk build/kidguard-parent.apk build/kidguard-wear.apk build/version.json --notes-file <notes>` where the notes END with `scripts/release-files.md` (the "Which file?" table: users picked the wrong APK, 2026-11-20); then `scripts/release-check.sh --legacy`.
- Self-update: kid app checks daily (rule `autoUpdate`) or parent `update` command; Device Owner installs silently; refuses equal/lower versionCode (AGENTS.md).
- Relay deploy (users' own account): `scripts/relay.sh` / `relay.ps1` -> `cd relay; npm ci; wrangler whoami/login; wrangler deploy` (`relay.sh`), prints `https://kidguard.<you>.workers.dev`; `--delete` / `-Delete` removes. Dev maintainer deploy = same script or `npx wrangler deploy`; `wrangler.toml` name `kidguard`, DO class `Kid` migration v1, ratelimit RL. FCM secret: `npx wrangler secret put FCM_SA` (README:166). Worker bundles `ui/*.html` + `ui/assets/*` at deploy, so relay MUST be redeployed after any ui/ change for "away" parents.
- Website deploy: Cloudflare Workers/Pages `kidguard.nikhil-s-archive.workers.dev`, dir `website/` (`_headers` present). No deploy script/config/workflow in repo (`scripts/site.sh` was added in 7acef5e then reverted in 9d75f23). Presumably `wrangler pages deploy website` or git-connected; unverified.

### 4.4 UI pack (the page without an app update)
- Keys: `node scripts/ui-pack.mjs --init` (build.sh runs it when keys are missing) writes `android/app/ui-pack-key.pem` + `ui-pack-backup-key.pem` (both git-ignored, in the MAIN checkout also when run from a worktree) and puts the public halves into `android/shared/UiPack.kt` (commit that). Back up both files; keep the backup one offline. Lose both = phones keep the bundled page until an app release carries new keys.
- Build: `node scripts/ui-pack.mjs` -> `website/ui/{manifest.json,manifest.sig,pack-<ver>.zip}` (git-ignored; `build.sh` does it; same content = same seq). `scripts/ui-pack.json` `minKid`/`minParent` = lowest app versionCode that can run this page: raise them with any change that needs a new bridge method / endpoint / CSP origin.
- Publish: `scripts/deploy.sh` (relay first, then `wrangler pages deploy website`; `--pages` = UI only, `--dry` = build + verify only). Needs the owner's OK like any deploy; not run by build.sh or CI. Phones fetch it when the page is opened (or Settings > "Update the page").
- Dev fast path (< 10 s, no deploy, no APK): `scripts/ui-push.sh --host <phone IP>` (LAN) or `scripts/ui-push.sh --adb <SERIAL>` (adb forward; serial required when several devices are attached) builds + signs from the working tree and POSTs it to that one phone's `/ui/push`, then prints `/ui/pack.json`. Reload the page on the phone. Kid phone only; a later deployed pack (higher seq) replaces it; to drop it: install any newer pack or clear the app's data.
- Parent app: `scripts/ui-push.sh --parent <SERIAL>` (the app must be open: its proxy on 127.0.0.1:<random port> only listens then; the script finds the port from /proc/net/tcp by the app's uid and forwards the SAME port because of the proxy's Host check; `POST /ui/push` is before the cookie check, trusted by the signature).
- Rollback of a bad published page: fix, `scripts/deploy.sh --pages` (higher seq wins). A page that never boots is reverted on the phone by itself (3 loads, `/ui/ok`).

#### Release checklist (derived)
1. Land feature commits; run `cd android && ./gradlew testKidDebugUnitTest :parent:testDebugUnitTest` and `cd relay && npm ci && npm test`; update `docs/protocol.md` for any wire/setup change.
2. Bump `kg.version` and `kg.code` (+1, must grow) in `android/gradle.properties`.
3. `scripts/build.sh` (needs the real `android/app/signing.jks`; never regenerate). Check printed "QR checksum" unchanged vs `ui/provision.json` in git.
4. Review diff: 4 site pages version chip, css/img `?v=`, `ui/provision.json`, `ui/qr.html` (should be unchanged if key same).
5. Update website/guide/README text for new features (done in release commits), keep `llms.txt`/sitemap if relevant.
6. Commit `vX.Y.Z: <summary>` (with Co-Authored-By), tag `vX.Y.Z`, push main + tag.
7. Create GitHub Release `vX.Y.Z` (manual/gh) and upload from `build/`: `kidguard.apk`, `kidguard-home.apk`, `kidguard-parent.apk`, `kidguard-wear.apk`, and `version.json` (nothing else). Mark as latest (updater + QR + site use `/latest/`).
8. Deploy relay + site + UI pack with `scripts/deploy.sh` (section 4.4); or relay (`scripts/relay.sh`) so /install, /qr, parent page match; deploy website to Pages (owner's OK first).
   Website: static dir `website/` -> Cloudflare Pages project `kid-guard` (`kidguard.nikhil-s-archive.workers.dev`): `npx wrangler pages deploy website --project-name kid-guard` (the exact command is the maintainer's choice; nothing in the repo runs it). Run `scripts/stamp-site.sh` first if css/img changed (build.sh already does).
9. Verify the release: `scripts/release-check.sh [vX.Y.Z]` (read-only HEAD requests) checks the 4 contract asset names (`kidguard{,-parent,-home}.apk` + `version.json`) exist and the tag is `latest`. Asset names come from `Update.kt` (`kidguard.apk`, `version.json`), README/website links and `build.sh`.
10. Real-phone checks are the user's (nothing tests ui/*.html or on-device).
- Signing key backup: `android/app/signing.jks` (gitignored, store/key/alias password `kidguard`, alias `kidguard`) is the only copy; lose it and every enrolled phone needs uninstall + redo setup (self-update and QR checksum both pin it). Keep an offline copy (password manager / encrypted drive) and the SHA-256 printed by build.sh ("QR checksum") with it.
- build.sh side effects (tracked files it rewrites): site version chips, `?v=` cache-busters (stamp-site.sh), `ui/provision.json`, `ui/qr.html` `/*KG*/` block. With the same key and unchanged assets only the chips change; always review `git diff` after a build. CI never runs build.sh (no key): it compiles kid/home/parent debug instead.
