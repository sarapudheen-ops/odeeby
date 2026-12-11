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

Read-only by default. Every non-read request must pass `SafetyGate` with a one-shot,
request-bound `WriteGrant`. Clearing codes, actuator tests and coding are separately gated.
Identification DIDs are read-only except F198/F199. The raw terminal cannot obtain a grant.

## Vehicle catalog

The app includes the complete offline vehicle catalog as a roughly 31 MB compressed asset in
`core/data/src/main/assets/vehicle_catalog.db.gz`. On first use it is unpacked to a writable,
approximately 139 MB database in app-private storage. The bundled asset is never modified.

Open **Vehicle database** from the adapter or vehicle screen to browse every bundled table:

- **Catalog:** 189 brands, 2,863 models, 6,058 brand/model profile links, 1,338 profiles,
  1,799 aliases and 128,915 PIDs. Brands and models can be added, renamed or deleted. Profiles
  the user creates live in shard 90 and can be deleted, linked/unlinked, given aliases and filled
  with PIDs. Bundled profiles and their PIDs are read-only reference rows: they can be browsed and
  watched on the diagnostics dashboard, but not edited. Long PID lists are loaded a page at a time.
- **DTC:** 43 sources, 51,294 descriptions and 22,040 translations. Search by code and filter by
  source or language. Descriptions and translations are editable, including add, edit, delete and
  validation; a new source name is created automatically when a description is added.
- **VAG:** 862 micro containers, 531,345 items, 145,245 strings, 12,247 F rows, 133,300 G rows
  and 89 model codes. Containers, items, strings and model codes are paginated; item detail
  resolves English, Russian, German, short English and code strings and shows the raw reference
  field, while model-code detail shows the decoded JSON.
- **Renault (54 ECUs) and embedded databases (131 databases, 1,733 entries):** read-only viewers.
  Renault detail shows request/response headers, identification data and pretty-printed JSON;
  embedded databases show their entries with UID, address and headers on demand.
- **Backup:** export the writable database through the system file picker, validate and import a
  backup, merge a newer bundled asset, or reset to the bundled copy.

Reference tables (VAG, Renault and embedded databases) are read-only viewers. Editable records are
brands, models, shard-90 profiles, their aliases, links and PIDs, and DTC descriptions/translations.
Bundled profiles and their PIDs are reference data and stay read-only, so custom profiles use shard
90 and cannot collide with them.

### Diagnostics integration

Reported trouble codes are annotated with every bundled description for that code. A profile can
be activated on the vehicle screen, and up to twelve of its PIDs explicitly selected as a custom
read-only dashboard. Every catalog request is checked against a read-service allowlist before it
reaches the adapter, so an edited catalog row cannot turn the dashboard into a writer; clear,
write, routine-control and tester-present services are refused. The default nine-value dashboard
and all pre-existing diagnostics behavior are unchanged.

### Persistence, backup and upgrade

Changes are committed to the writable copy and survive restarts. The bundled asset is immutable.
On startup the installer compares the compressed asset's SHA-256 (plus a metadata version when one
is present) with the values recorded at the last install. A changed asset is merged by primary key:
new asset rows are added, the writable copy's existing brands, models, DTC descriptions and
translations win, reference tables and bundled profiles are replaced, and shard 90 custom profiles
are never touched. Deleting a bundled brand, model or DTC row is kept in the writable copy, but a
later asset merge re-applies the asset's bundled rows, so that deletion can return; user-created
records and edits to rows that still exist are guaranteed across asset upgrades. A backup import is
validated for SQLite integrity and the required tables before it replaces the writable copy. The
raw extraction artifacts under `carscanner_raw_db/` are reference data only, are not packaged in the
APK and are not loaded by the app.

### Verification

The bundled asset (32,377,268 bytes, SHA-256 `9ae56d50…8684533`) decompresses to a database whose
`integrity_check` is `ok` and whose table counts match the source: 189 brands, 2,863 models, 1,338
profiles, 128,915 PIDs, 51,294 DTCs, 22,040 translations, 862 VAG containers, 531,345 VAG items,
145,245 VAG strings and 131 embedded databases. Robolectric tests cover CRUD and persistence for
every editable table, pagination, filters, duplicate keys, deletion dependencies, raw-JSON
preservation, backup/import validation, upgrade merging and the dashboard selection. Simulator
tests cover DTC enrichment and the read-only, bounded catalog dashboard. Instrumented Compose tests
cover the database shell and the diagnostics integration with state fixtures, so they do not unpack
the asset. CI builds, lints and runs the unit tests; see the checks on the pull request for the
current result.

Not verified: a real Vgate vLinker MC+ over Bluetooth Classic or BLE, any real vehicle, or the
on-device behavior of the complete database browsers and edit/backup flows. Those require the
garage checklist and must not be inferred from the simulator or CI.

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

Proven by 193 unit tests against simulated ECUs, and 5 Compose UI tests on an emulator: the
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