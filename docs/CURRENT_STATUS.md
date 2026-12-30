# Current status — 2026-12-28 (Mac agent)

## Summary
- Ladder 1–8: passing on both Windows and Mac (see `docs/HANDOFF_LOG.md`).
- Ladder 9–10 (live MG read on the real phone): **blocked — the car did not answer** during the first live read attempt over wireless ADB.
- Temporary diagnostic logging used to inspect server replies was reverted; no debug logging remains in the tree.
- Nothing secret was committed: no phone number, password, tokens, VIN or raw MG frames appear in the repo.

## Live phone test (2026-12-27, ~21:03–21:14 IST)
- Device: Samsung SM-S928B (Android 17), debug APK v0.1.0 installed over wireless ADB.
- Side-account credentials were already saved on the phone in encrypted `SecureStore` and matched the test account supplied.
- Cleared the saved newer-server skip and tapped **Refresh now** on the Home screen.
- Observed request flow (from temporary diagnostics, now removed):
  1. **Newer server** (`gateway.mgindia.co.in`):
     - Login (`/oauth/token`) and `/vehicle/list` succeeded (`code=0`, 1 vehicle returned, including `isSubaccount` / `subaccountInfo` metadata).
     - `/vehicle/status` timed out on 2 HTTP attempts of 15 s each (~31.5 s total), triggering the 5-minute fallback to the older server.
  2. **Older server** (`iov-tap.mgindia.co.in` / `iov-gateway.mgindia.co.in`):
     - Login and `/vehicle/userVinList` succeeded (1 vehicle).
     - TAP status polls (`ota.mpv21`, messageID 1) ran 2 rounds × 10 attempts (~30 s): attempt 1 returned dispatch `result=0, appLen=0`; attempts 2–10 returned `result=4, appLen=0` (car has not answered yet). No status app frame arrived, so charging status was not requested.
  3. App outcome: `VehicleUnreachableException` → UI shows “The car didn't answer in time (asleep or no mobile signal). Will try again.” No reading or session stored.
- Existing poll history on the phone also showed an earlier attempt at 21:01 IST with the same outcome.

## Likely causes & next steps for the next agent
- **Car telematics asleep or without mobile signal.** MG parks the telematics unit; waking can take 45–60 s or more. Next live test should be done while the car is awake (after driving / unlocking, or with the owner briefly opening the official MG iSMART app on the *master* account to wake the car).
- Consider checking whether the wake budget should be longer (more TAP poll rounds / longer `statusBudgetMs`) or avoiding the immediate 5-minute newer-server skip on the first timeout.
- Confirm whether the side account reports `isSubaccount = true` in `/vehicle/list` and whether it receives charging telemetry on the newer server once the server responds. (Upstream notes: charging telemetry works on secondary accounts on the newer server; older server may return TAP result 5 for charging on shared accounts.)
- Once the car is awake, complete ladder 9 (server chosen, `Status.charge` present or absent) and ladder 10 (Home shows live data; one real charge logged).
- Note: wireless ADB to the phone was disconnected before a clean APK could be reinstalled; the clean build is at `app/build/outputs/apk/debug/app-debug.apk` and should be reinstalled with `adb install -r` when reconnected.

## Test credentials note
- The supplied test credentials were used only in memory/on the device through the app; none were written to repo or temp files.

## Update — 2026-12-29 (Agent A, Windows)
- The live attempt above led to fixes for the sleeping-car wait: the older server is now asked on one request for ~60 s (a porting bug used to restart the request after 15 s), newer-server requests wait 30 s, and the app retries once after 20 s. See `docs/HANDOFF_LOG.md` (2026-12-29 entries).
- Also new: a missed-unplug fix in the charge ledger, battery size learned from the car, a 3-logins-per-hour cap, clearer stop alerts, battery-care alerts and tips, the range at your mileage, and a home-screen widget.
- Comparison with Volta (github.com/irshadm/volta-android): same older-server login as ours; Volta has no newer-server support and says it needs the **owner** account. Whether MG's newer server serves our **side** account is still the key unknown for ladder 9–10.
- Next: install the new APK, wake the car, then one **Test connection** (it now reports the server and whether a charging status came).

## Update — 2026-12-30 (Mac agent)
- Applied Agent A's 2026-12-29 patch (expected patch sha256 verified after repairing two copy-paste repetitions in the Appendix A base64). Mac ladder 1–8 all pass: 64 telematics, 44 core, 6 app tests; lint 0 errors / 39 warnings; emulator demo checks including the widget and background-reads prompt pass (details in the handoff log).
- Steps 9–10 are pending: the owner's phone is not connected over adb right now, so the new APK could not be reinstalled. Next: connect the phone, install `app-debug.apk`, make sure the side account is saved, wake the car, then do one **Test connection** and record the server + charging-status answer here.
