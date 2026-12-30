# Handoff log

Both agents append here. Newest entry at the bottom. Format: AGENTS.md §10.

## 2026-12-26 · Agent A (Cowork, Windows), design session
**Did:** Research and design. Wrote the first AGENTS.md (spec, Mac setup, testing ladder, MG safety rules).
**Code:** none.
**Known risk:** windsor-telematics supports only MG's older servers; the newer server may need porting from mg-ismart-india-client/newserver.py.
**Live MG calls made:** 0

## 2026-12-26 · Agent A (Claude Code, Windows), first build
**Commits:** the first project commit on `main` (the owner pushes).
**Changed from the plan:**
- The project lives in this git repo (`windsor-ev`, remote `origin`), not in `C:\Projects\WindsorCharge`. The draft AGENTS.md and this log were moved here and rewritten.
- **Agent A can build and test after all.** The Windows PC has JDK 17, Android SDK 35, a Gradle cache and an emulator. Everything below was compiled and run, not written blind.
- **The newer-server port is done**, not left for later: `MgClient` uses MG's newer server first and falls back to `TelematicsClient`. It is covered by 18 tests ported from `tests/test_newserver.py`, using the recorded replies.
- `source` on readings and sessions is the dataset (`mg` or `fake`), and `server` records which MG server answered. A charge spanning a server switch stays one session.
- Fast/slow: with ≥ 3 power samples a strict majority ≥ 10 kW decides; with fewer, the average power decides. "UNKNOWN" only when there is no power data and no average.
- Added inferred sessions: when MG sends no charging status (possible for side accounts on the older server), a parked SoC rise of 2 % or more opens a session.
- `LiveProbe` from upstream is excluded from `:telematics:test`. The one sanctioned live tool is `./gradlew :telematics:liveProbe -PliveOk=yes`.

**Ladder on Windows:** 1✅ (Gradle 8.11.1, JDK 17.0.21) 2✅ (59 tests) 3✅ (29 tests) 4✅ 5✅ (3 tests) 6✅ (0 errors; 36 "newer version" warnings) 7✅ (emulator API 35: demo loop → one SLOW 42→100 % in 7 h 6 m and one FAST 20→80 % in 47 min; Stats and Home render; "Charging stopped" and "12 V battery low" notifications shown) 8✅ (WorkManager job scheduled, demo steps keep arriving) 9⛔ (no live calls from Agent A, by design) 10⏳
**Version changes:** none from `gradle/libs.versions.toml`.
**Notes for the Mac agent:**
- On Windows, Gradle sometimes fails with "Could not move temporary workspace" (a file-lock race in the cache). It is not a code problem: rerun.
- Not tested yet: a real MG account (ladder 9–10), behaviour under Doze on a real phone, and reboot survival.
- Most important unknown: whether the side account gets a charging status (`Status.charge`) and from which server. Record it after the first live probe.
**Open questions for the owner:** none blocking. See the summary in the chat.
**Live MG calls made:** 0

## 2026-12-26 · Mac agent
**Commits:** (branch mac-agent)
**Did:** Set up the Mac: JDK 17 registered (user-level symlink), Android SDK at `/opt/homebrew/share/android-commandlinetools` (platform-tools, android-35, build-tools 35.0.0, emulator, system image android-35 google_apis arm64-v8a), AVD `windsor`, `local.properties` (git-ignored), `gh` installed. Ran the full ladder 1–8 on the Mac. Installed the debug APK on the emulator and ran the demo loop; installed the debug APK on the owner's phone (Samsung SM-S928B, Android 17) over adb for step 10.
**Ladder:** 1✅ (Gradle 8.11.1, JDK 17.0.20.1) 2✅ (59 tests) 3✅ (29 tests) 4✅ 5✅ (3 tests) 6✅ (0 errors; 36 "newer version" warnings) 7✅ (emulator API 35: demo loop → SLOW 42→100 % +21.9 kWh 7 h 6 m and FAST 20→80 % +22.9 kWh 47 m; Stats renders; "Charging stopped" and "12 V battery low" notifications shown) 8✅ (WorkManager jobs scheduled; demo steps keep arriving ~20 s) 9⛔ (waiting for owner's side-account credentials / OK for first live call) 10⏳ (app installed; side account not yet entered)
**Version changes:** none
**Open problems / questions:** Need the side-account credentials for the first live call. Owner prefers the phone if possible: either enter the side account directly in the app's Settings → Test connection (one login + one read, credentials never on the Mac), or create `~/.config/windsorcharge/mg.env` (`MG_PHONE`, `MG_PASSWORD`, optional `MG_VIN`, chmod 600) outside the repo for `./gradlew :telematics:liveProbe -PliveOk=yes`. On the Mac, `gh` is installed but not authenticated to GitHub, so the PR needs `gh auth login` (or the owner can open it from the pushed branch). Local setup changes outside the repo: `~/.zshrc` exports, `local.properties`, AVD, SDK packages.
**Live MG calls made:** 0

## 2026-12-27/28 · Mac agent
**Commits:** this commit on `mac-agent` (plus generated promo videos kept git-ignored under `build/`, not committed)
**Did:** Created product walkthrough videos (12 s teaser + 36 s 3-part guide) in `build/` (git-ignored). Attempted first live MG read over wireless ADB on the owner's phone using the supplied side-account credentials: newer-server login and `/vehicle/list` succeeded (1 vehicle), `/vehicle/status` timed out twice (15 s each) and fell back to the older server for 5 min; older-server login and `/userVinList` succeeded, then TAP status polling (messageID 1) returned result 0 then result 4 (car not answering yet) across 2×10 attempts (~30 s) with no app frame, ending in `VehicleUnreachableException` ("The car didn't answer in time"). Temporary diagnostic logging was reverted. Wrote `docs/CURRENT_STATUS.md` with details and next steps.
**Ladder:** 1✅ 2✅ 3✅ 4✅ 5✅ 6✅ 7✅ 8✅ 9❌ (live attempt made with owner OK; car did not answer on either server) 10⏳ (app installed; awaiting awake car / live read)
**Version changes:** none
**Open problems / questions:** Car was likely asleep or without signal during the test (~21:01–21:14 IST). Retry while the car is awake (drive/unlock or wake via official MG app on the master account), then re-check ladder 9/10. Temporary diagnostic build may still be on the phone until clean `app-debug.apk` is reinstalled via `adb install -r`.
**Live MG calls made:** 1 session (~21:12–21:14 IST): newer-server login + vehicle list OK, status request timed out (2×15 s); older-server login + vehicle list OK, TAP status poll 2×10 attempts returned pending/result 4, no status or charging frame; no identifiers recorded.

## 2026-12-27 · Agent A (Claude Code, Windows), written before the Mac's live attempt
**Commits:** on `main`, after the merge of PR #1. Kept uncommitted until 12-29, so the Mac agent had not seen these changes during its live attempt.
**Read:** the Mac entry. Ladder 1–8 green on the Mac, APK on the owner's Samsung SM-S928B (Android 17), waiting for the side account for steps 9–10. Nothing to fix in code.
**Did (aimed at step 10 on the phone):**
- **Test connection says what came back**: "Read OK from MG's newer server: 64%, charging status received", or "…no charging status from MG…". That answers the big unknown (server, and whether the side account gets a charging status) on the phone itself, with no logs. Settings → MG account also shows the last read's server and whether it had a charging status.
- **No extra read after a manual one:** a manual read that reached MG reschedules the background chain from `PollPolicy` (`PollScheduler.scheduleFromPolicy`, now shared with `PollWorker`), instead of leaving a poll queued 2 minutes later.
- **Battery optimisation (Samsung):** Settings → Sync shows "Background reads: allowed / may be stopped" with an "Allow background reads" button (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, falling back to the settings lists). Home shows a banner while the app is optimised (real mode, account saved, not paused). The text also points to Samsung's "Sleeping / Deep sleeping apps" list, which this permission does not cover.
**Ladder on Windows:** 1✅ 2✅ (59) 3✅ (29) 4✅ 5✅ (5 tests: +2 for the messages) 6✅ (0 errors; `BatteryLife` suppressed on purpose) 7✅ (emulator: the "Let app always run in background?" dialog appears; after Allow the app is on the device-idle whitelist and the card reads "allowed") 8✅ 9⛔ 10⏳
**For the Mac agent / owner, step 10 on the phone:**
1. Install the new APK.
2. Settings → Sync → "Allow background reads" → Allow. On the Samsung, also make sure WindsorCharge isn't in Battery → Background usage limits → Sleeping / Deep sleeping apps.
3. Settings → MG account: the side account → Save → **Test connection** (one login + one read).
4. Write down the snackbar text (server and charging status) in this log. Put no numbers or identifiers in it beyond the server and yes/no.
**Live MG calls made:** 0

## 2026-12-29 · Agent A (Claude Code, Windows)
**Commits:** on `main` after merging `origin/mac-agent` (356ff7f) locally. Not pushed when this entry was written.
**Read:** the Mac's live attempt (car didn't answer on either server) and `docs/CURRENT_STATUS.md`. Compared our client with Volta (https://github.com/irshadm/volta-android, Apache-2.0), a trusted Kotlin MG app the owner found.
**Findings:**
- Volta logs in exactly like our older-server path (same TAP login frame, 16-char password, device id scheme, no retry of a rejected password). It has **no newer-server support** and its README says it needs the **owner** account ("shared accounts don't receive battery data"). Our side-account plan therefore depends on MG's newer server. If that never serves the side account, the owner account is the only alternative (owner's decision: it would sign the brother's MG app out).
- Our older-server poll had a porting bug: when its 10 × 1.5 s budget ran out it fell through into a *second* request (eventId 0), which restarts the car's wake-up. That matches the Mac's "2 × 10 attempts" log.
**Did (all with tests):**
1. **Missed unplug** → `ChargeLedger.isStale`: a charging reading that finds an open session it can't belong to (odometer moved, SoC > 1.5 % lower, or the car's charge start after the session was last seen) closes it where it was last seen and opens a new one. Before, the two charges were merged into one wrong session.
2. **Sleeping car:** older server asks on one request for 40 × 1.5 s (~60 s, as mg-windsor-ha), and a spent budget ends the poll (as mg-ismart-india-client). Charging read keeps 10. Newer-server request timeout 15 → 30 s (the Mac saw two 15 s timeouts). `MgCarSource` retries once after 20 s on `VehicleUnreachableException` (same session, no login).
3. **Battery size learned** from energy ÷ SoC (`CapacityLearning`: median of the last 8 readings at ≥ 20 %, needs 3). Order: Settings → car's total capacity → learned → 38. Real car only, never demo. Shown in Settings → Battery.
4. **Login cap:** `MgClient` allows 3 answered logins per hour (persisted with the session), then `LoginThrottledException` → app blocks until the oldest is an hour old, with a banner and alert. New credentials reset it.
5. **Alert:** "Charging finished" normally; "Charging stopped: Stopped at 72% while still plugged in…" when the reading says plugged in, not charging, below 95 %.
**Ladder on Windows:** 1✅ 2✅ (64) 3✅ (37) 4✅ 5✅ (5) 6✅ (0 errors) 7✅ (demo loop: SLOW 42→100 % and FAST 20→80 % unchanged; "Charging stopped … while still plugged in" after the fast charge, "12 V battery low") 8✅ 9⛔ 10⏳
**For the Mac agent / owner, next live attempt:** install the new APK. Ideally wake the car first (unlock it, or open the MG app on the master account), then Settings → Test connection once. A read can now take up to ~3 minutes in the worst case. Record the snackbar (server, charging status yes/no) here.
**Live MG calls made:** 0

## 2026-12-29 (later) · Agent A (Claude Code, Windows)
**Commits:** on `main`, together with the previous entry. Not pushed when this entry was written.
**Did:** added the in-scope features found in Volta (re-implemented, Apache-2.0 credited in THIRD_PARTY_NOTICES):
- `core/CarCare.kt` (pure, 7 tests): low-battery alert (< 15 % unplugged, re-arms at 20 %), battery-care tips ("Charge soon", "Time for a full charge"), 12 V trend (week-on-week resting-voltage drop), "charge won't finish by departure" (needs a departure time in Settings → Notifications), and the range estimate at your own km/kWh.
- App: the care state is kept per dataset in app_meta (`care.<source>.*`; "Delete demo data" clears the demo one). New "Battery care" notification channel (low importance). Home shows the current tip and "≈ N km at your mileage". Settings has toggles for each new alert and a departure-time field.
- Home-screen widget (`widget/BatteryWidget.kt`, plain RemoteViews): battery %, range, charging/plugged state, last read time. Redrawn after every stored reading, on app start, and on demo or account changes.
**Ladder on Windows:** 1✅ 2✅ (64) 3✅ (44) 4✅ 5✅ (6) 6✅ (0 errors) 7✅ (demo loop; Home shows the range line; the widget added from the launcher's picker shows "42% · 103 km range · Not plugged in · Read 12:32 AM · demo" and updates itself) 8✅ 9⛔ 10⏳
**Not exercised on a device:** the tips and the 12 V trend need days of real readings. The unit tests cover their rules.
**Live MG calls made:** 0

## 2026-12-30 · Mac agent
**Commits:** 55deb1d, de2f113 (branch mac-agent), PR #2
**Did:** Applied Agent A's 2026-12-29 patch from the handoff note (Appendix A needed two copy-paste repairs: a duplicated 4-line block with a 15-char prefix, and a duplicated 57-char prefix line; after repair the decoded patch matched the expected sha256 f9862b4b… and `git apply --check` passed cleanly). Ran ladder 1–8 on the Mac; no version changes. Emulator (API 35) re-checked all 5.2 items: demo loop gives the same SLOW 42→100 % (+21.9 kWh, 7 h 6 m) and FAST 20→80 % (+22.9 kWh, 47 m); "Charging stopped … Stopped at 80% while still plugged in…" and "12 V battery low" notifications; Home range line "≈ 151 km at your mileage (6.4 km/kWh)" and no tip card; Settings → Notifications shows the 4 new toggles; departure 07:30 → "Usual departure set to 07:30", 25:00 → "Use a 24-hour time like 07:30", empty → "Departure time cleared"; Settings → Sync "Background reads: may be stopped" → Allow → device-idle whitelist contains dev.windsorcharge.app and card reads "allowed"; added the 3×2 widget → "49% · 119 km range · Not plugged in · Read 11:32 PM · demo" and it updated itself to 42% after the next demo step; tapping the widget opened the app; WorkManager jobs pending and demo steps arriving ~20 s. **Steps 9–10 remain pending:** no phone is connected to adb right now (`adb devices` empty), so the new APK could not be reinstalled on the Samsung, and the car needs to be awake for the one Test connection.
**Ladder:** 1✅ (Gradle 8.11.1, JDK 17.0.20.1) 2✅ (64) 3✅ (44) 4✅ 5✅ (6) 6✅ (0 errors; 39 warnings) 7✅ 8✅ 9⛔ (waiting for phone adb connection + awake car / owner's OK for the one Test connection) 10⏳
**Version changes:** none
**Open problems / questions:** Phone not reachable over adb (was 192.168.1.9:41197; `adb connect` timed out) and `gh` is still not authenticated, so the PR into `main` is not opened yet. No live MG calls made this session.
**Live MG calls made:** 0
