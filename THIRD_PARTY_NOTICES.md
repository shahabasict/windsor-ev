# Third-party notices

WindsorCharge includes or adapts code from the following projects, and takes ideas from one more.

## windsor-telematics

- Source: https://github.com/nsimhaprasad/windsor-telematics (commit `0e139201036cce1df1f218aaa8a65bfeed0e985f`)
- Copyright (c) 2026 nsimhaprasad
- Used: copied as the `telematics/` module (`TelematicsClient.kt`, `Models.kt`, `Errors.kt`, `internal/*`, and the tests with `goldens.json`). Its full license, which also carries the mg-ismart-india-client notice, is in [`telematics/LICENSE`](telematics/LICENSE).
- Changes: the build uses this repository's Kotlin and library versions, and the live probe test is excluded from the default test task. In `internal/TapV21.kt`, a spent status budget now ends the poll instead of starting a second request (as mg-ismart-india-client does), the status budget is 40 polls (~60 s, as mg-windsor-ha) and the charging budget 10.

## mg-ismart-india-client

- Source: https://github.com/john-lazarus/mg-ismart-india-client (v1.6.1)
- Copyright (c) 2026 John Lazarus
- Used: windsor-telematics' protocol layer is a port of it. In addition, `telematics/src/main/kotlin/io/windsor/telematics/internal/NewServerProtocol.kt` and `MgClient.kt` port its newer-server support (`newserver.py`, and the server choice in `client.py`). `telematics/src/test/kotlin/io/windsor/telematics/MgClientTest.kt` ports `tests/test_newserver.py`, and `telematics/src/test/resources/newserver_replies.json` is copied from its tests.

## odograph

- Source: https://github.com/nsimhaprasad/odograph
- Copyright (c) nsimhaprasad
- Used: the charge-session rules in `core/src/main/kotlin/dev/windsorcharge/core/ChargeLedger.kt` (open on charging, gaps never close a session, kWh from the SoC swing, majority-of-readings fast/slow, resume, start-SoC anchoring) are adapted from `record/ChargeLedger.kt` and `core/BatteryMath.kt`.

## Volta (ideas only, no code copied)

- Source: https://github.com/irshadm/volta-android (commit `8f52197`)
- Copyright 2026 Irshad, licensed under the Apache License, Version 2.0 (https://www.apache.org/licenses/LICENSE-2.0)
- Used as a reference, re-implemented here rather than copied: closing a charge whose unplug was never seen (`ChargeLedger.isStale`), learning the battery size from energy ÷ SoC (`CapacityLearning`), the hourly login cap (`MgClient.MAX_LOGINS_PER_HOUR`), the "stopped while still plugged in" alert, and in `CarCare.kt` the low-battery alert, the LFP battery-care tips, the 12 V trend, the "charge won't finish by morning" alert and the range at your own mileage. The home-screen widget follows the same idea as Volta's (pushed after each reading, never reading the car itself).

---

The three projects above with code in this repository are distributed under the MIT License:

```
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
