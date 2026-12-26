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
