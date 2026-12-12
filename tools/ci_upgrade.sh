#!/usr/bin/env bash
# Build a lower-version fixture and the normal unsigned release from this same
# checkout. The key lives only in this runner's temporary directory. Never use
# these packages for distribution, and never upload the signing directory.
set -euo pipefail
umask 077
out="${RUNNER_TEMP:?}/odeeby-upgrade"
mkdir "$out"
apk=app/build/outputs/apk/release/app-release-unsigned.apk
tools/ci_gradle.sh :app:assembleRelease -Podeeby.upgradeFixture=true
cp "$apk" "$out/fixture-unsigned.apk"
tools/ci_gradle.sh :app:assembleRelease
test -s app/build/outputs/mapping/release/mapping.txt

key="$out/drill.p12"
trap 'rm -f "$key"' EXIT
DRILL_PASSWORD=$(openssl rand -hex 32)
export DRILL_PASSWORD
keytool -genkeypair -keystore "$key" -storetype PKCS12 -storepass:env DRILL_PASSWORD \
  -alias drill -dname 'CN=Odeeby disposable emulator test' -keyalg RSA -keysize 3072 -validity 2
keytool -exportcert -keystore "$key" -storepass:env DRILL_PASSWORD -alias drill \
  | sha256sum | cut -d ' ' -f 1 > "$out/certificate.sha256"
apksigner sign --ks "$key" --ks-pass env:DRILL_PASSWORD --out "$out/fixture.apk" "$out/fixture-unsigned.apk"
apksigner sign --ks "$key" --ks-pass env:DRILL_PASSWORD --out "$out/candidate.apk" "$apk"
