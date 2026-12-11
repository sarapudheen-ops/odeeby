# Odeeby

Professional Android OBD-II diagnostic application for a multi-brand independent garage.

- **Adapter:** Vgate vLinker MC+ (Bluetooth Classic SPP + BLE)
- **Scope:** generic OBD-II/EOBD read path (live data, codes, readiness, mode 06, mode 09)
- **Model:** offline-first, read-only by default, sideloaded APK — no cloud, no analytics, no Play Store

## Build

Everything is built, tested and released by GitHub Actions. There is no local Android SDK.

- `ci.yml` — assemble debug APK, lint, detekt, ktlint, unit tests
- `instrumented.yml` — Compose UI tests on an Android emulator (API 26 and 35). Run it by
  hand, weekly on a schedule, or by labelling a PR `run-ui-tests`. It needs the workflow to
  exist on the default branch before GitHub can dispatch it.
- Artifacts: debug APK and test/lint reports on every run
- `tools/ci_report_tests.py` — the only script in the repo; it turns the Gradle XML
  results into the CI summary.

## Modules

| Module | Purpose |
| --- | --- |
| `:app` | Application shell, screens, foreground adapter service |
| `:core:obd` | Pure-Kotlin protocol model, command queue, safety gate |
| `:core:simulator` | Fake vLinker MC+ and stateful simulated ECUs for tests |
| `:core:transport-bt` | Bluetooth Classic SPP (preferred) and BLE transports |
| `:core:data` | Room user data, DataStore settings, bundled editable vehicle catalog |

Exceptions kept on purpose: `.editorconfig` (ktlint rules) and
`config/detekt/detekt.yml` (detekt thresholds). `tools/ci_report_tests.py` is the only script
in `tools/`; it turns the Gradle XML results into the CI summary.

## Safety

Read-only, enforced by what the app can do rather than by what it promises. Every data
service the app sends is a read (mode 01-0A, UDS 0x22/0x19/0x3E, KWP 0x1A/0x21), and the raw
terminal refuses anything else with a reason.

`SafetyGate` exists and is tested but is **not yet wired**: no write feature ships, so no code
path can reach a write at all, and nothing in the app mints a `WriteGrant`. Clearing codes,
actuator tests, coding and ECU resets are unbuilt (M6). The gate becomes load-bearing the day
the first write feature lands, and not before.

## Vehicle catalog

The app includes the complete offline vehicle catalog as a roughly 31 MB compressed asset in
`core/data/src/main/assets/vehicle_catalog.db.gz`. On first use it is unpacked to a writable,
approximately 139 MB database in app-private storage. The bundled asset is never modified.

Open **Vehicle database** on the adapter screen to:

- Browse 189 brands, 2,863 models, 1,338 profiles and 128,915 PIDs.
- Look up 51,294 DTC descriptions, with multiple sources shown separately.
- Add or rename brands and models.
- Create custom profiles and add, edit or delete their PIDs.
- Add DTC descriptions when a code is missing.

Custom profiles use shard 90 so they cannot collide with bundled profiles. Changes are committed
to the writable copy and survive restarts and app updates. `VehicleCatalogTest` exercises editing
and persistence against a real SQLite database. The raw extraction artifacts under
`carscanner_raw_db/` are reference data only and are not loaded by the app.

## What works today

- **Connection (M1).** Bonded Bluetooth Classic adapters and BLE Vgate adapters are listed,
  the app waits for permissions, and one connection is shared by every screen and by the
  foreground adapter service.
- **Adapter self-test (M1).** The app runs the full read-only preset sweep, shows progress,
  and exports the report as text or JSON for the first garage visit. The JSON carries the raw
  adapter lines of the standard reads (`schemaVersion` 1.1), which is what makes it usable as
  a handoff.
- **Headers.** `ATH1` is on for the whole session and is not changed per read. ECU ids are
  needed to keep two modules apart and to merge their codes, and ISO-TP reassembly needs the
  frames grouped by ECU. The read path also accepts headers-off output (bare `0N ...` frames,
  and an STN length line with `n:` segments), so the setting can be reversed without breaking
  the screen, but one policy — headers on — is what the app actually runs.
- **Raw terminal (M1).** Expert-only, read-only terminal: adapter commands and read-only
  diagnostic messages only. Every refusal is shown with its reason and never reaches the bus.
- **Vehicle screen (M3).** Reads VIN, supported PIDs, MIL state, stored/pending/permanent
  codes, readiness, the freeze frame, the mode 06 monitoring tests and the module identity
  once, then polls a nine-value dashboard every two seconds. A PID the car does not answer
  shows a dash, never a zero. Calibration IDs, CVNs and the ECU name appear under
  "Module identity".
  All of this is proven against the simulated car only; nothing has run on a real vehicle.

## Milestones

| # | Milestone | State |
| --- | --- | --- |
| M0 | Build, CI, protocol core, safety gate | Done, green in CI |
| M1 | Real adapter connection, self-test, raw terminal | Done, green in CI |
| M3 | Generic read path and vehicle screen | Core and first screen done, green in CI |
| M2/M4 | Manufacturer data packs, VIN decode, guided tests | Not started |

## Verification status

Proven by 212 unit tests against simulated ECUs, and 11 Compose UI tests on an emulator: the
protocol codecs, the command queue, the safety gate, the adapter self-test, the read path,
adapter response assembly and the terminal rules. Pull requests run assemble, Android lint,
detekt, ktlint and the unit tests.

The read path was corrected against real adapter output. A vLinker MC+ prints an ISO-TP PCI
byte and padding on CAN (`7E8 04 41 0C 1A F8`) and splits long answers into first and
consecutive frames; the legacy protocols print a three-byte header and a check byte
(`48 6B 10 41 0C 5F 40 AF`). The app now assembles both shapes, verifies the legacy check
byte instead of trusting it, and reads the bus family from `ATDPN` rather than guessing. The
simulator emits the same shapes, so the unit tests exercise real framing.

The Compose UI tests run on an emulator in CI: the instrumented workflow has run green on
API 26 and API 35. Still unproven: real Bluetooth adapters and real vehicles. Nothing here
has been run against a car. The self-test report, with its raw captures of the standard reads,
is the handoff artifact for that first garage run.

## Licence

Private garage tool. See data-source licences in the data pack documentation before shipping.