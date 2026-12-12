# Odeeby private update checklist

**Engineering build only. Do not distribute to customer vehicles.** The release variant is
minified, resource-shrunk and unsigned. The following checks do not confer rights to ship
any third-party data or establish compatibility with a physical adapter.

## What CI checks

* `com.odeeby.app.debug` is an independent test installation. Never use a runner's debug
  identity for a workshop installation. It may differ even across consecutive builds.
* On a fresh API 35 emulator the upgrade job builds the **same checkout twice**, with a
  lower code (`-Podeeby.upgradeFixture=true`, code 1) and the normal higher code. It uses
  one disposable certificate outside the checkout, verifies both APKs, installs the lower
  version, adds a brand through the real UI, stops the process, runs an in-place update
  and verifies the new version, brand count, saved brand and edit count. There is no clear, uninstall,
  debug entry point or data seeding. Neither test APK nor key is published.
* This checks packaging and update mechanics. It is **not** an upgrade from a previous
  distributed binary. The old SQLite format is separately exercised by migration and
  rollback tests in `VehicleCatalogTest`. A real upgrade must still use the exact archived
  field APK, the permanent signing certificate and representative prior data.

## Private signing and update gate

1. The owner must approve the commit, data rights, release version, device list, firmware
   and hardware evidence. Record the current highest distributed `versionCode` and the
   SHA-256 of the signing **certificate** from an independently trusted record. Keep a
   single private signing identity with restricted access and a tested offline recovery
   copy. Do not send keys or passwords to CI, chat or the repository. If the previous
   certificate cannot be matched, stop. Never generate a new key as an update workaround.
2. Keep the production application ID `com.odeeby.app`. Increase the normal code in
   `app/build.gradle.kts` for **every** distribution and choose a release name (no `-dev`
   or `-fixture`). Never enable the fixture flag for distribution. Check the CI result for
   the exact source and review per-module, per-variant and emulator counts and skips.
3. From an approved clean checkout with JDK 17 and the Android SDK, run
   `./gradlew clean :app:assembleRelease`. Archive the unsigned APK, its hash and
   `app/build/outputs/mapping/release/mapping.txt` privately with that revision. Transfer only
   the approved unsigned binary to the protected signer. Use the owner's established signer,
   not the CI script. For a local keystore the following prompts for passwords interactively;
   point the path and alias at the existing key. Put Android SDK build-tools 35.0.0 on `PATH`.

   ```sh
   apksigner sign --ks "$KEYSTORE_PATH" --ks-key-alias "$RELEASE_ALIAS" \
     --out odeeby.apk app-release-unsigned.apk
   python3 tools/verify_apk.py odeeby.apk \
     --signer-sha256 "$TRUSTED_CERT_SHA256" --last-code "$LAST_DISTRIBUTED_CODE"
   sha256sum odeeby.apk > SHA256SUMS
   ```

   Use `0` only for the first distribution. The verifier checks the actual APK signature,
   signer, package, launcher, version increase, debug/test flags and absence of Internet
   permission. Do not use the candidate to establish its own trusted certificate. Never
   alter the file after signing. Compare checksums after transfer.
4. On a **spare** device first install the previous approved APK, create representative
   offline edits (brand, model, model-local PID and DTC), record expected results and
   confirm a cold reopen. Check the installed version and signer. Run
   `adb install -r odeeby.apk` without downgrade or reset flags. Reopen and compare all records, aliases,
   counts, navigation and read-only behavior. Test a clean install as well. If it fails,
   stop and retain the old app and data for recovery. Do not clear storage or uninstall.
   Do not risk the only copy of real workshop data: a tested backup/restore procedure
   is required before updating it. Android device transfer is not a backup guarantee.
5. Archive the signed APK, hash, signer fingerprint, version, release notes, test counts,
   verified device/firmware combinations and known limits in a controlled location. Share
   integrity information via a trusted channel, separate from the APK. Keep keys, mappings,
   raw logs, VINs and customer records out of public artifacts.

## Workshop backup and recovery

1. **Before any update**, open **Database → Backup**. An earlier v0/v1 catalog may have
   edits made before tracking began. Such a catalog stays usable, but export and restore
   are intentionally unavailable: neither a partial backup nor an overwrite is safe.
   Keep that installation intact. Arrange a separate, tested recovery of those records
   before risking the only copy. Never clear app data or uninstall to enable restore.
2. For a tracked catalog with edits, use **Create backup**. Select a **new** file in trusted
   local storage. Odeeby requests local-only documents; the selected provider controls
   actual storage. Wait for **Backup saved and verified**. A failed operation can leave
   an empty or incomplete file: keep the previous known-good backup. Transfer a copy to
   secure offline storage. Protect it like customer data.
3. On a **separate device** with the same base catalog, open **Database → Backup** before
   making any edits. Select **Choose backup**, confirm the expected edit count, then choose
   **Restore edits**. Restore replays the reviewed bytes in one SQLite transaction and
   checks that the resulting journal matches. A failure does not partially merge data.
   Verify brands, models, aliases, PID changes and DTC descriptions after a cold reopen.
   Keep the original device and backup. There is no undo after a successful restore.

The v1 file contains the base SHA-256 and ordered edit history, **including earlier and
removed text**. A profile copy references the existing base instead of exporting all its
rows. The file does not include scans, terminal history, a database image or executable SQL.
The checksum detects accidental corruption, **not** tampering or ownership. Files are not
encrypted. Only use a trusted backup. The supported limits are 4 MiB of payload, 4,096 edits,
64 KiB per record and 50,000 copied PID rows. A history beyond these limits is not exportable;
keep the original data and arrange a separate recovery. Files cannot be restored over existing
edits or across different base digests. A hardware document provider and a field upgrade must
still be rehearsed by the owner.

## Controlled hardware acceptance

No physical combination is currently certified. Use an authorized stationary bench or
simulator first. Do not deliberately introduce faults on a customer's vehicle.

- Record Android version, adapter model, firmware, SPP or BLE, bus, headers and the
  independently verified reference result. Check permissions, connection, discovery stop,
  disconnect/reconnect and absence of stale values, transcripts or foreground service.
- Compare read-only RPM, status/readiness, stored/pending/permanent codes and identity by
  responding ECU against a trusted tool. Unknown or partial replies must stay unknown.
  Do not interpret an empty screen as zero codes.
- Test recovery and protocol transitions on a controlled bench. Compare the exact selector
  before and after the sweep. If restoration is not verifiable the session must end. Review
  summary exports first; keep authorized raw captures local and redact identifiers before
  sharing. Leave unverified buses and write operations out of release claims.
