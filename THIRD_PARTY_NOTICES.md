# Third-party notices

WindsorCharge includes or adapts code from the following MIT-licensed projects.

## windsor-telematics

- Source: https://github.com/nsimhaprasad/windsor-telematics (commit `0e139201036cce1df1f218aaa8a65bfeed0e985f`)
- Copyright (c) 2026 nsimhaprasad
- Used: copied as the `telematics/` module (`TelematicsClient.kt`, `Models.kt`, `Errors.kt`, `internal/*`, and the tests with `goldens.json`). Its full license, which also carries the mg-ismart-india-client notice, is in [`telematics/LICENSE`](telematics/LICENSE).
- Changes: the build uses this repository's Kotlin and library versions, and the live probe test is excluded from the default test task.

## mg-ismart-india-client

- Source: https://github.com/john-lazarus/mg-ismart-india-client (v1.6.1)
- Copyright (c) 2026 John Lazarus
- Used: windsor-telematics' protocol layer is a port of it. In addition, `telematics/src/main/kotlin/io/windsor/telematics/internal/NewServerProtocol.kt` and `MgClient.kt` port its newer-server support (`newserver.py`, and the server choice in `client.py`). `telematics/src/test/kotlin/io/windsor/telematics/MgClientTest.kt` ports `tests/test_newserver.py`, and `telematics/src/test/resources/newserver_replies.json` is copied from its tests.

## odograph

- Source: https://github.com/nsimhaprasad/odograph
- Copyright (c) nsimhaprasad
- Used: the charge-session rules in `core/src/main/kotlin/dev/windsorcharge/core/ChargeLedger.kt` (open on charging, gaps never close a session, kWh from the SoC swing, majority-of-readings fast/slow, resume, start-SoC anchoring) are adapted from `record/ChargeLedger.kt` and `core/BatteryMath.kt`.

---

All three are distributed under the MIT License:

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
