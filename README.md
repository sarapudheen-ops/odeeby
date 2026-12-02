# Odeeby

Professional Android OBD-II diagnostic application for a multi-brand independent garage.

- **Adapter:** Vgate vLinker MC+ (Bluetooth Classic SPP + BLE)
- **Scope:** generic OBD-II/EOBD, UDS, KWP2000, KWP1281 (when supported), J1939, raw CAN
- **Model:** offline-first, read-only by default, sideloaded APK — no cloud, no analytics, no Play Store

## Build

Everything is built, tested and released by GitHub Actions. There is no local Android SDK.

- `ci.yml` — assemble debug APK, lint, detekt, ktlint, unit tests
- Artifacts: debug APK and test/lint reports on every run

## Modules

| Module | Purpose |
| --- | --- |
| `:app` | Application shell and navigation |
| `:core:obd` | Pure-Kotlin protocol model, command queue, safety gate |
| `:core:simulator` | Fake vLinker MC+ and stateful simulated ECUs for tests |
| `:core:transport-bt` | Bluetooth Classic SPP (preferred) and BLE transports |
| `:core:data` | Room user data, DataStore settings |
| `:feature:hello` | M0 smoke-test screen |

## Safety

Read-only by default. Every non-read request must pass `SafetyGate` with a one-shot,
request-bound `WriteGrant`. Clearing codes, actuator tests and coding are separately gated.
Identification DIDs are read-only except F198/F199. The raw terminal cannot obtain a grant.

## Verification status

M0 is proven by unit tests against simulated ECUs. **Nothing is verified on a real vehicle yet.**
The adapter self-test report and raw logs are the handoff artifacts for the first garage run.

## Licence

Private garage tool. See data-source licences in the data pack documentation before shipping.