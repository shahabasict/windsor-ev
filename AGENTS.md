# AGENTS.md: WindsorCharge

Instructions for any coding agent working on this repository, mainly the **Mac agent** (OpenCode
on the owner's MacBook). Read the whole file before doing anything. Together with
`docs/HANDOFF_LOG.md`, it is the source of truth for this project.

---

## 0. Two agents, one repository

| | Agent A: Windows (Claude Code on the owner's PC) | Agent B: **you**, the Mac agent |
|---|---|---|
| Main job | Design, writes most of the code | Real-phone testing, live MG checks (with the owner's OK), fixes |
| Can build? | **Yes.** JDK 17, Android SDK 35 and an emulator are on the PC. Agent A runs every step of the ladder up to 8 itself before handing over. | Yes, after the setup in §4 |
| Can reach MG? | Not used: Agent A makes no live MG calls | Yes, only under the rules in §7 |
| Git | Commits on `main`; the owner pushes to GitHub | Pull `main`, work on the branch `mac-agent`, push it, open a PR into `main` |

The loop:

1. Agent A changes code, runs the tests, commits on `main`, and writes an entry in `docs/HANDOFF_LOG.md`. The owner pushes.
2. You pull, read the newest handoff entries, build, run the ladder (§8), then do the steps that need a Mac, a phone or MG.
3. You commit fixes on `mac-agent`, write your own handoff entry, push, and open a PR into `main`.

**Keep fixes small and true to the design here.** If the design itself looks wrong, say so in the handoff log and ask the owner. Don't redesign on your own.

---

## 1. What this app is

A personal Android app on the owner's **everyday phone** (not a phone left in the car), running
next to the official MG iSMART app. It reads the owner's **MG Windsor EV** (India) through MG's
cloud, **logs every charging session automatically**, and shows mileage and charging stats. It is
for personal use and learning, not for the Play Store.

MG has **no official API**. The protocol is community reverse-engineered, unofficial, and may break whenever MG changes its servers.

**In scope:**
1. **Charge log:** start/end time and %, % and kWh added, duration, average and peak kW, fast/slow.
2. **Mileage per charge cycle:** km and kWh since the last charge (from the car's own counters), km/kWh, Wh/km, km per 1 %.
3. **Stats:** km/kWh overall and over the last 10 cycles, average charge time, average kWh per charge, the usual plug-in hour, charges per week, charts.
4. **Live status and alerts:** battery %, range (the car's, and an estimate at your own km/kWh), plugged in or charging, kW, time to full, and a home-screen widget. Notifications: charging started, charging finished/stopped (with % added), 12 V low, MG login problems, low battery while parked, battery-care tips, 12 V getting weaker, and "charge won't finish by your departure".

**Out of scope. Do not add:** GPS or trip recording, maps, costs/tariffs/GST, remote commands (lock, AC, find car…), tyres, doors, iOS, a cloud backend, analytics or crash-reporting SDKs.

---

## 2. The car, the accounts, MG's rules

- **Battery:** about 38 kWh (Excite/Exclusive/Essence) or 52.9 kWh (Pro). Not hardcoded: Settings override → the car's `totalBatteryCapacityKwh` → the size learned from the car's energy ÷ SoC (`CapacityLearning`: median of the last 8 readings at ≥ 20 %, needs 3) → 38.
- **Accounts:** the owner (master) account is on the owner's brother's phone. Two side accounts are linked to the car. **The app uses a side account that no MG app is signed into.**
- **One session per account.** Logging in signs out every other client on that account, the MG app included.
- **Logins per day are limited.** The session is saved (encrypted) and reused. After a rejected login the app waits **6 hours**. `MgClient` allows at most **3 logins per hour** (only logins MG answered count) and then throws `LoginThrottledException` until the oldest is an hour old.
- **Two-step (SMS/OTP) login must be off** on that account. The app stops and says so if MG asks for a code.
- **Every status read wakes the car's telematics unit** and costs 12 V battery. Polling is gentle (§6.4). A sleeping car can take 45 s or more to answer: the older server is asked on **one** request for ~60 s (40 × 1.5 s), the newer server's requests time out after 30 s, and if the car still didn't answer the app waits 20 s and reads once more (same session).

---

## 3. Code map

```
WindsorCharge/  (git repo: windsor-ev)
├── AGENTS.md, README.md, THIRD_PARTY_NOTICES.md
├── docs/HANDOFF_LOG.md          ← both agents append here (§10)
├── gradle/libs.versions.toml    ← all versions; gradlew + wrapper jar are committed (Gradle 8.11.1)
├── telematics/                  ← MG client, Kotlin/JVM (package io.windsor.telematics)
│   ├── LICENSE                  ← MIT notices: windsor-telematics + mg-ismart-india-client. Keep intact.
│   ├── src/main/…/TelematicsClient.kt, internal/*   ← copied from windsor-telematics (older MG servers)
│   ├── src/main/…/MgClient.kt                      ← NEW: auto server choice (newer first, older fallback)
│   ├── src/main/…/internal/NewServerProtocol.kt    ← NEW: port of mg-ismart-india-client newserver.py
│   ├── src/test/…/MgClientTest.kt                  ← port of tests/test_newserver.py (read paths)
│   └── src/test/…/MgLiveProbe.kt                   ← the only live-call tool (§7)
├── core/                        ← pure Kotlin, no Android (package dev.windsorcharge.core)
│   ├── Model.kt                 CarReading, ChargeSession, ChargeKind
│   ├── ChargeLedger.kt          session open / extend / resume / close (§6.2)
│   ├── StatsCalculator.kt       all stats (§6.3)
│   ├── PollPolicy.kt            next poll interval (§6.4)
│   ├── AlertRules.kt            which notifications fire, de-duplicated (§6.5)
│   ├── CarCare.kt               low battery, care tips, 12 V trend, by-morning, range estimate (§6.5)
│   ├── CapacityLearning.kt      battery size from energy ÷ SoC
│   ├── DemoScenario.kt          the scripted demo car (§6.7)
│   └── Format.kt
└── app/                         ← Android (package dev.windsorcharge, applicationId dev.windsorcharge.app)
    ├── schemas/                 ← exported Room schemas: commit every new version
    └── src/main/java/dev/windsorcharge/
        ├── WindsorApp.kt        AppGraph: hand-wired singletons (no DI framework)
        ├── data/                Room: readings, charge_sessions, app_meta; mappers to :core
        ├── settings/            SettingsStore (plain prefs), SecureStore (EncryptedSharedPreferences)
        ├── mg/CarSources.kt     MgCarSource (MgClient + Mutex), FakeCarSource (demo), StatusMapper
        ├── sync/SyncEngine.kt   one poll: guards → read → ledger → Room → alerts
        ├── work/Workers.kt      PollScheduler, PollWorker (chained one-time work), WatchdogWorker
        ├── notify/Notifier.kt   channels "charging", "alerts" and "tips"
        ├── widget/BatteryWidget.kt  home-screen widget (RemoteViews)
        ├── export/CsvExport.kt
        └── ui/                  Compose screens: Home, Charges, ChargeDetail, Stats, Settings
```

**Toolchain (fixed, all verified on Windows):** JDK 17, Gradle 8.11.1 (wrapper), AGP 8.7.3,
Kotlin 2.1.0 with the Compose compiler plugin, KSP 2.1.0-1.0.29, Compose BOM 2024.12.01,
Room 2.6.1, WorkManager 2.10.0, security-crypto 1.1.0-alpha06, OkHttp 4.12.0. compileSdk and
targetSdk 35, minSdk 26. Lint reports newer versions: **don't upgrade casually.** If you must,
change one family at a time, rerun the whole ladder, and log it.

### The MG client (`MgClient`)

```kotlin
val client = MgClient.create(phone, password, vin = null, saved = savedStateOrNull)
val reading: MgReading = client.read(includeCharge = true)   // .status (Status), .server (NEW/OLD)
val toSave: MgSessionState = client.sessionState()            // persist after every call (tokens!)
client.loginsSent                                             // logins this instance sent
```

- It uses MG's **newer** server (`gateway.mgindia.co.in`, OAuth, event-id polling) first, and falls back to the **older** TAP/gateway servers (`TelematicsClient`) for 5 minutes when the newer one is down, or for 1 hour when it doesn't have the account or car. A login the newer server refuses with a clear reason is final and is **not** retried on the older one.
- Errors: `LoginRejectedException`, `OtpRequiredException` (a subtype of it), `SessionExpiredException` (signed in elsewhere), `VehicleUnreachableException` (the car didn't answer), and `TelematicsException` (the base class).
- **Not thread-safe:** `MgCarSource` keeps one instance behind a `Mutex`.
- `Status.charge` is null when MG sends no charging status. That is routine, e.g. for side accounts on the older server. Then the ledger infers charging from SoC rising while parked (§6.2).
- The newer-server port does **not** decode GPS (the app never needs position) and does not port `with_real_energy` (Comet/ZS only; the Windsor measures its energy).

---

## 4. Mac setup (Homebrew)

```bash
brew install openjdk@17 git gh jq
brew install --cask android-commandlinetools android-platform-tools
sudo ln -sfn "$(brew --prefix openjdk@17)/libexec/openjdk.jdk" /Library/Java/JavaVirtualMachines/openjdk-17.jdk
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export ANDROID_HOME="$(brew --prefix)/share/android-commandlinetools"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0" "emulator" \
  "system-images;android-35;google_apis;arm64-v8a"
avdmanager create avd -n windsor -k "system-images;android-35;google_apis;arm64-v8a" -d pixel_7
```

Put the `export` lines in `~/.zshrc`. In the repo: `echo "sdk.dir=$ANDROID_HOME" > local.properties` (git-ignored), then `./gradlew --version`. Use the committed wrapper; don't install a system Gradle.

---

## 5. Design decisions already made (don't re-litigate without the owner)

- Native Kotlin, Compose + Material 3, Room, WorkManager, EncryptedSharedPreferences. No DI framework, no chart library (Canvas charts), no network library besides OkHttp.
- `:core` stays pure Kotlin so all domain logic is unit-tested on the JVM.
- **Datasets:** `source = "mg"` for the real car, `"fake"` for demo mode. They never mix. `server` ("new"/"old"/"fake") is diagnostics only.
- The app never sends commands to the car.

---

## 6. Behaviour

### 6.1 Storage
- `readings`: one row per successful poll (every `CarReading` field, plus `source` and `server`).
- `charge_sessions`: one row per session (see `ChargeSession` in `core/Model.kt`).
- `app_meta`: key/value sync facts (`data/Meta.kt`): last success, last error, login block, failures, alert memory, next poll, logins sent, demo step.
- Credentials and MG tokens: **only** in `SecureStore` (EncryptedSharedPreferences). `allowBackup="false"`, and backup and transfer exclude everything.
- Room `exportSchema = true`. A schema change needs a version bump, a `Migration`, the new JSON committed, and a migration test.

### 6.2 ChargeLedger (pure; adapted from odograph)
- **Open** on the first reading with `isCharging == true`. The start SoC is anchored to the previous reading if that was lower and the car didn't move (a charge begun between polls). The start time is the car's `chargeStartAt` when plausible, else the anchor reading's time, else now. "Since last charge" km/kWh are snapshotted from this reading, or from the previous one if the counters had already reset.
- **Extend** while charging. Power samples ≥ 0.3 kW count. `fastSamples` counts those ≥ 10 kW. `gapFlag` is set if readings were more than 45 min apart. A gap never closes a session.
- **Close** on the first not-charging reading: `isCharging == false`, or no charging status and unplugged, or (inferred) the car moved or SoC fell. `kwhAdded = (endSoc − startSoc)/100 × capacity`, **never** integrated power. The end time is the car's `chargeEndAt` if plausible, else the last charging reading if the car drove since, else now. After a drive, the end SoC is the last charging SoC.
- **Kind:** with ≥ 3 power samples, a strict majority ≥ 10 kW means FAST. With fewer, average power (kWh / hours) ≥ 10 kW means FAST. With no power data and no average, UNKNOWN.
- **Missed unplug:** a charging reading that finds an open session it can't belong to (the odometer moved, the SoC is more than 1.5 % lower, or the car's own charge start is after the open session was last seen) closes that session where it was last seen (the car's end time if plausible) and opens a new one. Adapted from Volta's ChargeTracker.
- **Resume:** charging again within 20 min of a close, SoC not more than 1 % lower, and odometer moved less than 0.5 km: the same session reopens (no second "started" alert).
- **Ignored values:** SoC outside 0–100; a SoC rise of more than 30 % within 30 min while the car says it is not charging; an odometer going backwards; absurd voltage, power or capacity.
- **No charging status at all:** a parked SoC rise of 2 % or more opens an *inferred* session, and driving or a SoC drop closes it.

### 6.3 Stats (pure)
- Per cycle: km/kWh, Wh/km and km per 1 %, from the snapshot. Cycles under 2 km or 0.5 kWh are skipped.
- km/kWh is **energy-weighted** (Σkm / ΣkWh), overall and over the last 10 cycles.
- Also: averages of duration, kWh and % added; a 24-bucket plug-in hour histogram in the device time zone; charges per week over 8 weeks (Monday start). Anything that would divide by zero is `null`, never NaN.

### 6.4 Polling
| Car state | Interval |
|---|---|
| Charging | 10 min (sooner if under 10 min to full, never under 5) |
| Plugged in, not charging / parked | 30 min |
| 00:00–06:00 local, not charging | 60 min |
| 12 V < 12.2 V, not charging | 120 min |
| 3+ failures in a row | at least 60 min |
| Login blocked | until the block ends (+1 min) |
| Paused, or no account | no polling |

- Chained unique `OneTimeWorkRequest`s (`REPLACE`), needing a network connection, plus a 6-hour periodic watchdog (`KEEP`) that restarts a dead chain. WorkManager survives reboots by itself.
- `SyncEngine` refuses to ask MG twice within **2 minutes**, whatever triggered it. App start and settings changes schedule the first poll **2 min** later, never immediately.
- Doze may delay work. That's fine: the ledger handles gaps.
- Demo mode: a step every 20 s, no network constraint, no MG calls.

### 6.5 Alerts
Charging started; charging finished ("Charged 34% → 80% (+17.5 kWh) in 6 h 10 m"), or "Charging stopped: Stopped at 72% while still plugged in…" when the reading says plugged in, not charging, below 95 %; 12 V below 12.0 V while not charging, at most once per 24 h; an MG login problem, shown once until it clears. Each can be switched off. `POST_NOTIFICATIONS` is requested at first launch (API 33+).

`CarCare` (pure, ideas from Volta) adds, per dataset, with its memory in app_meta (`care.<source>.*`):
- **Low battery:** under 15 % while not plugged in; once, re-armed at 20 % or when plugged in.
- **Battery-care tips** (one at a time, on Home and as a quiet notification at most once a day each): "Charge soon" after a day under 20 % unplugged; "Time for a full charge" after 7 days without 99 %+ (LFP needs to see full now and then).
- **12 V getting weaker:** one resting reading a day (not charging), 21 kept; last week's median minus this week's ≥ 0.2 V and this week's < 12.4 V; at most once a week.
- **Charge won't finish by departure:** with a departure time set in Settings, an overnight charge (19:00–05:00) whose countdown ends after it; once per charge, with the expected % at departure.
- **Range at your mileage** on Home: SoC × capacity × km/kWh (last 10 cycles, else overall, else since last charge).
- **Widget** (`widget/BatteryWidget.kt`, RemoteViews): redrawn after every stored reading; never reads the car itself.

### 6.6 Failures
| Exception | What the app does |
|---|---|
| `OtpRequiredException` | Blocks logins for 6 h. Banner and alert: "turn off two-step login". |
| `LoginRejectedException` | Blocks logins for 6 h. Banner and alert. Saving *different* credentials lifts the block. |
| `SessionExpiredException` | Clears the saved session and blocks for 1 h ("this account is signed in elsewhere"). |
| `LoginThrottledException` | 3 logins in the last hour: blocks until the oldest is an hour old. Banner and alert. |
| `VehicleUnreachableException` | Shows "car didn't answer" and tries again at the next poll. |
| anything else | Records the message, counts a failure, and backs off after 3. |

### 6.7 Demo mode
`DemoScenario`: parked at 62 %, a 48 km drive, a 21:30 plug-in, 3.2 kW to 100 % overnight, a 12 V dip to 11.9 V, a 195 km drive to about 20 %, then 45 kW from 20 to 80 % in about 40 min. It loops forever, continuing the clock and odometer. "Play a whole loop" in Settings runs one loop at once. "Delete demo data" wipes `source = "fake"`.

---

## 7. Live MG calls: hard rules

These are someone else's servers. The account can be blocked for looking like an attack. **Never break these rules:**

1. **Ask the owner before the first live call of each working session.** Say what you will run and how many calls it makes.
2. Credentials come **only** from environment variables (`MG_PHONE`, `MG_PASSWORD`, optional `MG_VIN`), for example sourced from `~/.config/windsorcharge/mg.env` outside the repo. **Never commit, print or log** credentials, tokens, uid, VIN, phone number or GPS. Redact anything you paste into the handoff log.
3. Each live run is **one login (or a saved session) and one read** (a status request plus a charging-status request). Never in a loop, never retried automatically, never in CI or the default test task. (`:telematics:test` excludes live tests. Keep it that way.)
4. **Never send control commands.** The code has none. Don't add any.
5. `LoginRejectedException`: **stop.** Don't retry. Tell the owner. Wait at least 6 hours.
6. `OtpRequiredException`: stop. Ask the owner to turn off two-step login for the side account.
7. Use the **side account**, never the master. Warn the owner that logging in signs any MG app on that account out.

**The live probe** (the only sanctioned way outside the app):
```bash
set -a; . ~/.config/windsorcharge/mg.env; set +a
./gradlew :telematics:liveProbe -PliveOk=yes
```
It prints sanitized fields only, and saves the session to `~/.config/windsorcharge/mg-session.json` (outside the repo, owner-only) so the next run reuses it without logging in. Exit codes: 0 ok, 3 OTP, 4 rejected, 5 car asleep, 6 other.

If the Kotlin client fails but you suspect the account or server, compare **once** with the Python reference (`pip install mg-ismart-india-client aiohttp`, a 10-line script: one `login()`, one `status(include_charge=True)`, print non-identifying fields only). That counts as a live run too.

---

## 8. Testing ladder (in order; Agent A runs 1–8 on Windows before every handoff)

| # | Step | Command | Passes when |
|---|---|---|---|
| 1 | Toolchain | `./gradlew --version` | Gradle 8.11.1, JVM 17 |
| 2 | Telematics | `./gradlew :telematics:test` | 64 tests green (goldens, crypto, newer-server port). **Never edit golden data to make a test pass.** |
| 3 | Core | `./gradlew :core:test` | 44 tests green: ledger, stats, poll policy, alerts, battery care, capacity learning, demo |
| 4 | Build | `./gradlew :app:assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` |
| 5 | App unit tests | `./gradlew :app:testDebugUnitTest` | green |
| 6 | Lint | `./gradlew :app:lintDebug` | 0 errors (the "newer version" warnings are expected) |
| 7 | Emulator smoke, demo mode | install, launch, Settings → Demo mode on → "Play a whole loop" | Charges lists slow and fast sessions; Stats renders; notifications appear |
| 8 | Background chain | `adb shell dumpsys jobscheduler \| grep -i windsorcharge` | a pending job after each run; demo steps keep arriving every ~20 s |
| 9 | Live probe (§7) | `./gradlew :telematics:liveProbe -PliveOk=yes` | **Only with the owner's OK.** Plausible SoC, odometer and charging fields. Record which server answered and whether a charging status came. |
| 10 | Real phone | `adb install -r …apk` → Settings → side account → Save → Test connection | Home shows live data. Leave it running through one real charge and check the session, its kWh and the previous cycle's km/kWh. |

Useful commands:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.windsorcharge.app/dev.windsorcharge.ui.MainActivity
adb exec-out screencap -p > /tmp/screen.png       # don't commit screenshots of real data
adb shell run-as dev.windsorcharge.app ls databases
```
When a step fails: fix it, rerun that step and everything before it, then continue. If you're stuck after a reasonable attempt, write the exact error and what you tried in the handoff log and ask the owner.

**Step 9 is the big unknown:** whether the side account gets charging data, and from which server. If `Status.charge` is always null, the app still works through inferred sessions, but kW, fast/slow and the cycle mileage counters will be missing. Report this clearly.

---

## 9. Things to watch on the real phone

- Battery optimisation: Settings → Sync in the app shows "Background reads: allowed / may be stopped", with an "Allow background reads" button (Home shows a banner too). On a Samsung, also keep WindsorCharge out of Battery → Background usage limits → Sleeping / Deep sleeping apps. If polls still stop for hours, record when and for how long.
- MG app conflicts: if `SessionExpiredException` repeats, some MG app is using the same side account.
- The `loginsSent` counter on the Settings screen should stay low (one per real login). If it climbs every poll, something is wrong. Stop and report.

---

## 10. Handoff log (`docs/HANDOFF_LOG.md`)

Append only, newest at the bottom, one entry per working session:

```markdown
## 2026-12-28 · Mac agent
**Commits:** abc123..def456 (branch mac-agent)
**Did:** …
**Ladder:** 1✅ 2✅ 3✅ 4✅ 5✅ 6✅ 7✅ 8✅ 9⛔ (waiting for owner OK) 10⏳
**Version changes:** none
**Open problems / questions:** …
**Live MG calls made:** 0  (or: 1 login + 1 read at 14:05 IST, server=new, charge status present; no identifiers recorded)
```

---

## 11. Git

- `main`: Agent A's work, pushed by the owner. Yours: **`mac-agent`**, rebased on `main`, merged by PR.
- Small commits with clear messages (`fix(app): …`, `test(core): …`).
- **Never commit:** `local.properties`, `*.env`, keystores, raw MG frames, probe output, session files, or screenshots showing a real VIN, phone number or location.
- Keep the MIT notices intact (`telematics/LICENSE`, `THIRD_PARTY_NOTICES.md`).

## 12. Definition of done (v1)

- [ ] Ladder 1–8 green (Agent A: done on Windows, see the handoff log). 9 done with the owner's OK.
- [ ] Runs on the owner's phone, polls in the background, survives a reboot.
- [ ] One real home charge logged correctly: start and end %, kWh, duration, and the previous cycle's km/kWh.
- [ ] Stats and notifications work with real data.
- [ ] No credentials, tokens or identifiers in the repo or logs.
