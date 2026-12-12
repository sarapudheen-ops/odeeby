# Odeeby

Professional Android OBD-II diagnostic application for a multi-brand independent garage.

- **Adapter:** Vgate vLinker MC+ (Bluetooth Classic SPP + BLE)
- **Scope:** generic OBD-II/EOBD read path (live data, codes, readiness, mode 06, mode 09)
- **Model:** offline-first, read-only by default, sideloaded APK — no cloud, no analytics, no Play Store

## Build

- `ci.yml` — pushes to `main` and `arena/**` and PRs to `main` build the debug APK,
  compile the instrumented tests, run lint, detekt, ktlint and the JVM tests, and run the
  **full Compose suite, including the app launch test**, on API 26 and 35 emulators.
- `instrumented.yml` — CI calls this workflow on each revision. The same suite also runs
  manually, on the weekly schedule or with the `run-ui-tests` PR label.
- `tools/ci_report_tests.py --verify-units` checks Gradle JUnit XML separately for each
  module and variant. `tools/ci_failing_tests.py` checks each emulator outcome and requires
  the actual launcher and bundled catalog methods and every screen suite. Missing, malformed
  or skipped-only results fail the check. The build has read-only repository access. Counts,
  failures and the debug APK SHA-256 appear on the corresponding check, not in commit comments.
- `odeeby-debug-apk` includes `SHA256SUMS` (run `sha256sum -c SHA256SUMS` after extraction).
  Debug APKs are for testing only. Their package name and signing key are not a release path.
- A separate job builds two minified versions from the same source and tests a signed
  in-place update on API 35 with a disposable certificate and a workshop edit. It publishes
  no release APK. See the [private update checklist](docs/RELEASE.md) for the limits of
  this rehearsal, permanent signing, backup requirements and hardware acceptance.

To run the launch check locally, use JDK 17 and an Android SDK with a **fresh emulator**
(no saved permission grants). The test denies system prompts, then grants the debug
app's runtime permissions and leaves them granted until the app is uninstalled.

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.odeeby.app.MainActivityLaunchTest
```

## Modules

| Module | Purpose |
| --- | --- |
| `:app` | Application shell, screens, foreground adapter service |
| `:core:obd` | Pure-Kotlin protocol model, command queue, safety gate |
| `:core:simulator` | Fake vLinker MC+ and stateful simulated ECUs for tests |
| `:core:transport-bt` | Bluetooth Classic SPP (preferred) and BLE transports |
| `:core:data` | Writable SQLite vehicle catalog, installed from a bundled asset |

Formatting rules live in `.editorconfig` and detekt thresholds in `config/detekt/detekt.yml`.

## Safety

The terminal accepts exact adapter queries and bounded reads (OBD 01, 02, 03, 06, 07,
09 and 0A, selected UDS 19/22 and KWP 1A/21 requests on the corresponding buses).
It cannot switch sessions, keep them alive, change routing or set adapter parameters.
A lost command prompt retires the link; reconnect before attempting more reads.

`SafetyGate` is a policy model, **not a write feature**. It denies missing vehicle context,
non-finite or stale measurements and requests that don't match their declared operation.
Confirmation and consumption check fresh evidence. Tests cover revocation, mutation and
concurrent claims. No production caller issues or consumes a grant. Clearing codes, actuator
tests, coding and ECU resets are unbuilt (M6). Before any such work, the session owner must
supply trusted state, revoke on change and keep verification and dispatch exclusive.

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

The offline catalog source is `core/data/src/main/assets/vehicle_catalog.db.gz` (about 31 MB).
Android packaging can expose it as `vehicle_catalog.db` without the gzip suffix. On first use
the app streams either representation to a writable, approximately 139 MB database in app-private
storage. The bundled asset is never modified.

Open the **Database** tab to:

- Browse 189 brands, 2,863 models, 1,338 profiles and 128,915 PIDs.
- Look up 51,294 DTC descriptions, with multiple sources shown separately.
- Add or rename brands and models.
- Create a workshop profile, or use **Make copy** on a bundled profile, then add, edit or
  delete PIDs in that model's copy. Bundled profiles are shared and read-only.
- Add DTC descriptions without losing the source or replacing another manufacturer's entry.
- Use **Backup** to save and verify a private file of workshop edits or restore it on a
  fresh installation with the same base catalog.

Catalog records are reference data. Editing them does **not** change live diagnostics or send
commands. The figures above count definitions and descriptions, not distinct codes or verified
vehicle coverage. Empty profiles and unresolved resource labels exist in the source.

The app verifies the unpacked asset hash, SQLite integrity and foreign keys before installing it.
The migration from version 0 adds row revisions and repairs the source index. Version 2
adds a transactional edit journal. Workshop profiles use shard 90. A newer database is
refused, never replaced. The database is excluded from Android cloud backup. Android 12+
may transfer it directly to another device; this is not a guaranteed backup.

**Backup limits:** a new installation records its history from the verified base. A `.odeeby`
file contains edits, including changed and deleted text, not the whole catalog. Keep it private:
it is not encrypted or signed. The app checks the saved file by reading it back. Restore requires
explicit confirmation on an unedited, tracked installation and rolls back on any failed edit.
Older v0/v1 installations retain their records but cannot export a complete history or accept a
restore. There is no automatic merge or rebase. **Do not uninstall or clear app data.** See the
[recovery procedure](docs/RELEASE.md#workshop-backup-and-recovery) before updating.

`python3 tools/verify_catalog.py` reproduces the size, digest, SQLite and count checks with
about 140 MB of temporary storage. It also verifies both CSV inventories against the separate
`carscanner_raw_db/` reference snapshot, which the app does not load. The archived digest
list is unchanged: two README files and `manifest.csv` have checkout-specific hashes pinned
in the verifier. The old `misc/Resources.resources` path maps to the byte-identical
`misc/CarScannerMaui.Resources.resources`. This verifies the supplied snapshot, not its
original extraction, licensing or accuracy on any particular vehicle.

## What works today

- **Connection (M1).** Pair the vLinker in Android settings for Classic SPP. For BLE,
  **Scan for BLE** keeps paired adapters visible. Scans last up to 12 seconds and stop
  on command, on leaving Adapter or when connecting. **Refresh list** retries permission
  requests; **Settings** is available if access is denied or the radio is off. Android 8–11
  use location permission for discovery; Android 12+ use Nearby devices.
- **BLE limits.** Only the configured Vgate and Feasycom endpoint layouts are eligible.
  The connection waits for subscription, then each write callback, using chunks of at
  most 20 bytes. Failed or interrupted exchanges require a new connection. Tests use
  simulated callbacks and blocking sockets; hardware/firmware compatibility is unverified.
- **Adapter self-test (M1).** The sweep requires one unambiguous reading of at least 12 V.
  It verifies the original selector again after restoration and before each capture. A
  mismatch closes the connection. Alternative bus labels share a test, not independent
  confirmation of a pinout. Unverified VT macros are not sent. The screen offers a text
  or JSON preview (`schemaVersion` 1.1). The summary omits adapter identity,
  raw replies and captures. **Include raw replies** adds the adapter data and standard reads.
  They may contain the VIN. Review the preview before copying to a trusted destination.
- **Vehicle routing.** Setup requires acknowledgements for headers, automatic protocol
  selection and CAN auto-formatting before the fixed negotiation probe. If `ATDPN` then
  fails to identify a single automatic OBD protocol (A1–A9), adapter information is
  still available but vehicle reads are blocked. Check the vehicle and reconnect. A
  contradictory selector or unconfirmed routing change ends the session.
- **Headers.** `ATH1` is on for the whole session and is not changed per read. ECU ids are
  needed to keep two modules apart and to merge their codes, and ISO-TP reassembly needs the
  frames grouped by ECU. Some headerless shapes are recognized, but conflicting values
  without a source are rejected, not attributed to an assumed engine ECU.
- **Raw terminal (M1).** One exchange at a time, with read-only restrictions also applied to
  direct session calls. Clear and disconnect discard pending replies. The transcript retains
  at most 400 lines from the current session. Drag to pause scrolling, or tap **Follow latest**
  to resume. Copying defaults to commands and refusals only.
- **Clipboard.** Both previews require a separate **Copy now** action and flag copied text
  as sensitive. Older Android versions and other apps may not honor the flag. Do not share
  unredacted customer data without authorization.
- **Vehicle (M3).** Opening the tab starts a scan for the current connection. **Read again**
  starts another scan. Only a verified reply can show zero stored, pending or permanent
  codes. Unread, rejected, unanswered and partial results are identified separately;
  a successful live read cannot clear a code-scan warning. The evidence section identifies
  the reporting ECU where known. Mode 06 values are raw counts, not converted units.
- **Live readings.** After the scan the visible tab waits two seconds between polls of up
  to nine PIDs. Polling pauses during self-test. A failed PID or a value older than six
  seconds shows a dash, not zero. A scan has a 30-second budget; a live poll has 12 seconds.
  A scan can keep verified partial results on the same connection. Losing the connection
  clears its evidence. No readings carry over to the next connection.

## Milestones

| # | Milestone | State |
| --- | --- | --- |
| M0 | Build, CI, protocol core, safety gate | Implemented; see CI for this revision |
| M1 | Real adapter connection, self-test, raw terminal | Implemented; see CI for this revision |
| M3 | Generic read path and vehicle screen | Implemented; simulated inputs only |
| M2/M4 | Manufacturer data packs, VIN decode, guided tests | Not started |

## Verification status

The JVM tests cover protocol codecs, the command queue, the safety gate, adapter self-test,
read paths, adapter response assembly and terminal rules using simulated inputs. The CI
summary reports how many tests actually executed and how many were skipped.

The read path and simulator include common adapter output shapes: an ISO-TP PCI
byte on CAN (`7E8 04 41 0C 1A F8`), multi-frame answers, and legacy three-byte headers
with a check byte
(`48 6B 10 41 0C 5F 40 AF`). The app now assembles both shapes, verifies the legacy check
byte instead of trusting it, and reads the bus family from `ATDPN` rather than guessing. The
tests also inject malformed, conflicting, timed-out and cross-session replies.

`MainActivityLaunchTest` opens the installed debug app's launcher intent without supplying
any screen content. It checks the five selectable tabs, offline navigation with Bluetooth
permissions denied, returning to the app after granting permissions, launching again with
permissions granted and retaining a selection across activity recreation. The other Compose
tests exercise the Adapter, Self-test, Terminal, Vehicle and Database screens in isolation. `BundledCatalogTest`
installs the asset from the target APK into an isolated directory, edits a workshop copy,
reopens it and restores its edit history to a second isolated install. Robolectric tests cover
migration and restore rollback, low space and partial extraction.

Still unproven: real Bluetooth adapters and real vehicles. The self-test report, with its
raw captures of the standard reads, is the handoff artifact for that first garage run.

## Licence

Private garage tool. Redistribution rights for the third-party catalog and reference files
have not been established. Verify the sources and obtain permission before distribution.
