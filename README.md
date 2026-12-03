# Odeeby

Professional Android OBD-II diagnostic application for a multi-brand independent garage.

- **Adapter:** Vgate vLinker MC+ (Bluetooth Classic SPP + BLE)
- **Scope:** generic OBD-II/EOBD, UDS, KWP2000, KWP1281 (when supported), J1939, raw CAN
- **Model:** offline-first, read-only by default, sideloaded APK — no cloud, no analytics, no Play Store

## Build

Everything is built, tested and released by GitHub Actions. There is no local Android SDK.

- `ci.yml` — assemble debug APK, lint, detekt, ktlint, unit tests
- `instrumented.yml` — Compose UI tests on an Android emulator (API 26 and 35). Run it by
  hand, weekly on a schedule, or by labelling a PR `run-ui-tests`. It needs the workflow to
  exist on the default branch before GitHub can dispatch it.
- Artifacts: debug APK and test/lint reports on every run
- `tools/check_style.py` — local pre-flight for the ktlint rules that fail most often
  (import order, line length, blank lines, final newline). Run it before pushing.

## Modules

| Module | Purpose |
| --- | --- |
| `:app` | Application shell, screens, foreground adapter service |
| `:core:obd` | Pure-Kotlin protocol model, command queue, safety gate |
| `:core:simulator` | Fake vLinker MC+ and stateful simulated ECUs for tests |
| `:core:transport-bt` | Bluetooth Classic SPP (preferred) and BLE transports |
| `:core:data` | Room user data, DataStore settings |
| `:feature:hello` | M0 smoke-test screen (superseded by the app screens, kept as a sample) |

## Safety

Read-only by default. Every non-read request must pass `SafetyGate` with a one-shot,
request-bound `WriteGrant`. Clearing codes, actuator tests and coding are separately gated.
Identification DIDs are read-only except F198/F199. The raw terminal cannot obtain a grant.

## What works today

- **Connection (M1).** Bonded Bluetooth Classic adapters and BLE Vgate adapters are listed,
  the app waits for permissions, and one connection is shared by every screen and by the
  foreground adapter service.
- **Adapter self-test (M1).** The app runs the full read-only preset sweep, shows progress,
  and exports the report as text or JSON for the first garage visit.
- **Raw terminal (M1).** Expert-only, read-only terminal: adapter commands and read-only
  diagnostic messages only. Every refusal is shown with its reason and never reaches the bus.
- **Vehicle screen (M3).** Reads VIN, supported PIDs, MIL state, stored/pending/permanent
  codes and readiness once, then polls a nine-value dashboard every two seconds. A PID the
  car does not answer shows a dash, never a zero. Freeze frames, mode 06 test results and
  calibration IDs are implemented in `ObdService` but not on screen yet.
  All of this is proven against the simulated car only; nothing has run on a real vehicle.

## Milestones

| # | Milestone | State |
| --- | --- | --- |
| M0 | Build, CI, protocol core, safety gate | Done, green in CI |
| M1 | Real adapter connection, self-test, raw terminal | Done, green in CI |
| M3 | Generic read path and vehicle screen | Core and first screen done, green in CI |
| M2/M4 | Manufacturer data packs, VIN decode, guided tests | Not started |

## Verification status

Proven by 152 unit tests against simulated ECUs: the protocol codecs, the command queue, the
safety gate, the adapter self-test, the read path, adapter line parsing and the terminal
rules. Pull requests run assemble, Android lint, detekt, ktlint and the tests.

Not proven anywhere yet: real Bluetooth adapters, real vehicles, and the Compose screens on
a device (the emulator workflow exists but has not been dispatched). The self-test report and
raw logs are the handoff artifacts for the first garage run.

## Licence

Private garage tool. See data-source licences in the data pack documentation before shipping.