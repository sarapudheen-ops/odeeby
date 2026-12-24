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

## The interface

Five tabs — Adapter, Vehicle, Self-test, Terminal, Database — always in the bar, so nothing
the app can do is more than one tap away. The current tab survives rotation and process death,
because losing your place mid-diagnosis is worse than a slightly stale screen.

One design system sits under all of them, in `app/src/main/java/com/odeeby/app/ui/`:
`theme/Theme.kt` holds the colour tokens (`Odeeby`), the type scale (`OdeebyType`, from a
2.4sp-tracked wordmark down to 11.5sp monospace), the spacing (`Space`) and corner steps;
`components/Kit.kt` holds the cards, headings, label/value rows, meters and buttons;
`components/OdeebyIcon.kt` is a 16-icon vector set drawn to one stroke weight;
`components/Gauge.kt` draws the RPM dial. Screens compose those parts instead of carrying
their own colours and padding, which is why a warning looks the same on every tab.

Dark is the default. The theme follows the system, and light tokens exist and are used, but
dark was designed first: this is a tool used in a garage, often under a car.

**The screen's wording is part of its contract.** Headings and labels render exactly the
sentence the screen specifies, and the instrumented tests pin those sentences. Styling lives in
`TextStyle`; case belongs to the text. The one exception, the terminal's protocol lines, is
commented where it happens.

The app includes the complete offline vehicle catalog as a roughly 31 MB compressed asset in
`core/data/src/main/assets/vehicle_catalog.db.gz`. On first use it is unpacked to a writable,
approximately 139 MB database in app-private storage. The bundled asset is never modified.

Open the **Database** tab to:

- Browse 189 brands, 2,863 models, 1,338 profiles and 128,915 PIDs.
- Look up 51,294 DTC descriptions, with multiple sources shown separately.
- Add or rename brands and models.
- Create custom profiles and add, edit or delete their PIDs.
- Delete brands, models, profiles and trouble-code descriptions. A profile that other models
  share is only taken off the chosen model.
- Add DTC descriptions when a code is missing.

The **Data packs** tab imports and exports validated JSON manufacturer packs with atomic local
writes. Each pack retains its provenance. Generic and UDS PID formulas are evaluated on-device,
and an on-demand Read uses the current adapter with protocol/header state restored afterwards.

Custom profiles use shard 90 so they cannot collide with bundled profiles. Changes are committed
to the writable copy and survive restarts and app updates. A compressed baseline of the last
bundled database sits beside it; updates use a three-way merge so bundled corrections arrive while
user additions, renames, edits and deletions are preserved. Keep `vehicle_catalog.db` and
`vehicle_catalog.base.gz` together in backup/restore. `VehicleCatalogTest` exercises editing and
persistence against a real SQLite database, and `CatalogMergeTest` covers the update merge. The raw
extraction artifacts under `carscanner_raw_db/` are reference data only and are not loaded by the app.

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
  "Module identity". VIN WMI, manufacturer, model-year candidates and check digit are decoded
  offline; no VIN is sent to a server.
  All of this is proven against the simulated car only; nothing has run on a real vehicle.

## Milestones

| # | Milestone | State |
| --- | --- | --- |
| M0 | Build, CI, protocol core, safety gate | Done, green in CI |
| M1 | Real adapter connection, self-test, raw terminal | Done, green in CI |
| M3 | Generic read path and vehicle screen | Core and first screen done, green in CI |
| M2 | Manufacturer data-pack import/export and formula reads | Done, green in CI |
| M4 | Offline VIN decode | Done, green in CI |
| M4 | Guided tests | Done, sequential data-pack runs with progress and Stop |

## Verification status

Proven by 231 unit tests across 19 classes against simulated ECUs, and 9 Compose UI tests on an
emulator: the protocol codecs, the command queue, the safety gate, the adapter self-test, the
read path, adapter response assembly and the terminal rules. Pull requests run assemble,
a compile of the instrumented sources, Android lint, detekt, ktlint and the unit tests, then the
emulator matrix.

The read path was corrected against real adapter output. A vLinker MC+ prints an ISO-TP PCI
byte and padding on CAN (`7E8 04 41 0C 1A F8`) and splits long answers into first and
consecutive frames; the legacy protocols print a three-byte header and a check byte
(`48 6B 10 41 0C 5F 40 AF`). The app now assembles both shapes, verifies the legacy check
byte instead of trusting it, and reads the bus family from `ATDPN` rather than guessing. The
simulator emits the same shapes, so the unit tests exercise real framing.

The Compose UI tests run on an emulator in CI: the instrumented workflow has run green on
API 26 and API 35. A green run states how many tests passed, so "green" means the tests ran
rather than that nothing reported; a red one names each failing test and its assertion in the
check-run annotations, because the job log and the report artifact were not always readable
from outside the runner. Still unproven: real Bluetooth adapters and real vehicles. Nothing
here has been run against a car. The self-test report, with its raw captures of the standard
reads, is the handoff artifact for that first garage run.

## Licence

Private garage tool. See data-source licences in the data pack documentation before shipping.