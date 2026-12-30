# WindsorCharge

A personal Android app that logs every charge of an **MG Windsor EV** (India) automatically, and
shows mileage and charging stats. It reads the car through MG's iSMART cloud with a community,
reverse-engineered client. It is **unofficial** and not affiliated with MG Motor India, and it
may stop working whenever MG changes its servers.

## What it does

- **Charges:** every plug-in, with start and end time and %, % and kWh added, duration, average and peak kW, fast or slow.
- **Mileage:** km and kWh since the last charge (the car's own counters), km/kWh, Wh/km and km per 1 % of battery, kept for every charge cycle.
- **Stats:** km/kWh overall and for the last 10 cycles, average charge time and kWh, your usual plug-in hour, charges per week, simple charts.
- **Home screen and alerts:** battery %, range (and how far it goes at your own mileage), plugged in or charging, kW, time to full, and a home-screen widget. Notifications when charging starts, finishes or stops early while plugged in, when the 12 V battery is low or getting weaker, when the battery is low while parked, when an overnight charge won't finish by your usual departure, and when there's a login problem.
- **Battery care:** gentle tips for the Windsor's LFP battery: a full charge about once a week, and "charge soon" after a day under 20%.

It never sends commands to the car (no lock, AC or anything else) and records no location.

## Setting it up on your phone

1. **Pick a side account.** In the MG app (on the owner's phone), make sure one of the car's secondary accounts is linked to the car. **Don't sign into that account in any MG app**: MG allows one session per account, so the app and the MG app would keep signing each other out.
2. **Turn off two-step (SMS) login** for that side account in the MG app's security settings. The app can't handle SMS codes.
3. **Install the app.** It isn't on the Play Store: install the APK the build produces (see `AGENTS.md` §8).
4. Open **Settings → MG account**, enter the side account's phone number and password (the VIN is optional), and tap **Save**. Allow notifications when asked.
5. Tap **Test connection**, or wait a few minutes for the first background read.
6. **Recommended:** Android Settings → Apps → WindsorCharge → Battery → **Unrestricted**, so Android doesn't stop the background reads.

The app measures your battery size from the car after a few reads. To set it yourself (the Pro trims have 52.9 kWh), use **Settings → Battery**. For the "won't finish by morning" alert, set your usual departure time under **Settings → Notifications**. To add the widget, long-press your home screen → Widgets → WindsorCharge.

## How it behaves

- It reads the car about every **10 min while charging**, every **30 min parked**, every **hour at night**, and every **2 h if the 12 V battery is low**. Every read wakes the car, so the app keeps it gentle.
- It saves the MG session (encrypted, on this phone only) so it rarely has to log in. MG limits logins per day.
- If MG rejects the login, the app waits **6 hours** before trying again. Fix the password in Settings to try sooner.
- **Pause sync** stops all reads and logins, for example while you need the MG app on the same account.
- **Demo mode** swaps in a scripted car (drives, a slow overnight charge, a fast charge, a 12 V dip) without contacting MG. Demo data is kept apart from real data.
- **Export** writes your charges to a CSV file.

## Privacy

Your MG phone number, password and session tokens are stored only on this phone, encrypted with
a key in the Android Keystore. They are excluded from backups. Nothing is sent anywhere except to MG.

## For developers

- Build: `./gradlew :app:assembleDebug` (JDK 17, Android SDK 35).
- Tests: `./gradlew :telematics:test :core:test :app:testDebugUnitTest`.
- Everything about the design, the testing ladder and the **rules for live MG calls** is in [AGENTS.md](AGENTS.md). Progress between the two agents is in [docs/HANDOFF_LOG.md](docs/HANDOFF_LOG.md).

## Credits

The MG protocol comes from John Lazarus's [mg-ismart-india-client](https://github.com/john-lazarus/mg-ismart-india-client)
and its Kotlin port [windsor-telematics](https://github.com/nsimhaprasad/windsor-telematics). The
charge-session rules are adapted from [odograph](https://github.com/nsimhaprasad/odograph). All are MIT; see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
