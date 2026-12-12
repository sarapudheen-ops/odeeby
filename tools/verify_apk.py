"""Verify a signed Odeeby APK using Android SDK build-tools on PATH.

The expected certificate comes from the owner's independent signing record,
not the file being checked. This tool never needs a private key or password.
"""

import argparse
from hashlib import sha256
from pathlib import Path
import re
from ssl import PEM_cert_to_DER_cert
import subprocess

PACKAGE = "com.odeeby.app"


def check_metadata(badging: str, certificates: str, expected_signer: str, last_code: int, *, fixture=False) -> int:
    signer = expected_signer.strip().lower().replace(":", "")
    if not re.fullmatch(r"[0-9a-f]{64}", signer):
        raise ValueError("Invalid pinned certificate SHA-256")
    # SDK tools vary their human-readable signer labels and SDK ranges. Hash
    # the verified certificate bytes, just as keytool -exportcert does.
    blocks = re.findall(r"^-----BEGIN CERTIFICATE-----$.*?^-----END CERTIFICATE-----$", certificates, re.MULTILINE | re.DOTALL)
    if len(blocks) != 1:
        raise ValueError(f"Expected exactly one verified certificate; received {len(blocks)}")
    actual = sha256(PEM_cert_to_DER_cert(blocks[0])).hexdigest()
    if actual != signer:
        raise ValueError("APK signing certificate does not match the pinned certificate")
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.MULTILINE)
    if not package or package[1] != PACKAGE or f"launchable-activity: name='{PACKAGE}.MainActivity'" not in badging:
        raise ValueError("Wrong package or launcher")
    if package[3].endswith("-fixture") != fixture:
        raise ValueError("An upgrade fixture cannot be used in place of the normal release")
    if "application-debuggable" in badging or "application-testOnly" in badging:
        raise ValueError("Debug and test-only APKs are not updates")
    if "android.permission.INTERNET" in badging:
        raise ValueError("Unexpected Internet permission in the merged manifest")
    code = int(package[2])
    if not 0 <= last_code < code <= 2_100_000_000:
        raise ValueError(f"Version code {code} must be greater than the last distributed code ({last_code})")
    return code


def verify(apk: Path, expected_signer: str, last_code: int, *, fixture=False) -> int:
    # Do not parse the certificate output unless the signature itself verified.
    certificates = subprocess.check_output(["apksigner", "verify", "--print-certs-pem", apk], text=True)
    badging = subprocess.check_output(["aapt", "dump", "badging", apk], text=True)
    code = check_metadata(badging, certificates, expected_signer, last_code, fixture=fixture)
    digest = sha256()
    with apk.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    print(f"{PACKAGE} versionCode={code}, signing certificate verified")
    print(f"{digest.hexdigest()}  {apk.name}")
    return code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--signer-sha256", required=True, help="certificate SHA-256 from the trusted signing record")
    parser.add_argument("--last-code", required=True, type=int, help="last distributed versionCode; 0 only for a first release")
    args = parser.parse_args()
    try:
        verify(args.apk, args.signer_sha256, args.last_code)
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"APK verification failed: {error}\n")


if __name__ == "__main__":
    main()
