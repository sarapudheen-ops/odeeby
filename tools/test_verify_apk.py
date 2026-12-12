"""Reject bad updates before the emulator or a release operator installs them."""

from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

from verify_apk import check_metadata, verify

BADGING = """package: name='com.odeeby.app' versionCode='2' versionName='0.2.0' platformBuildVersionName='15'
sdkVersion:'26'
targetSdkVersion:'35'
launchable-activity: name='com.odeeby.app.MainActivity' label='Odeeby'
"""
PIN = "ac" * 32
CERT = f"Signer #1 certificate SHA-256 digest: {PIN}\n"


class ApkVerificationTest(unittest.TestCase):
    def test_signer_and_strictly_increasing_version(self):
        self.assertEqual(2, check_metadata(BADGING, CERT, ":".join(["AC"] * 32), 1))
        for last in (-1, 2, 3):
            with self.assertRaises(ValueError):
                check_metadata(BADGING, CERT, PIN, last)

    def test_invalid_missing_multiple_or_changed_certificates(self):
        for proof in ("", CERT.replace(PIN, "fa" * 32), CERT + CERT.replace("#1", "#2")):
            with self.assertRaises(ValueError):
                check_metadata(BADGING, proof, PIN, 1)
        with patch("verify_apk.subprocess.check_output", side_effect=subprocess.CalledProcessError(1, "apksigner", output=CERT)):
            with self.assertRaises(subprocess.CalledProcessError):
                verify(Path("invalid.apk"), PIN, 1)

    def test_wrong_package_launcher_debug_test_only_and_internet_are_rejected(self):
        for data in (
            BADGING.replace("app'", "app.debug'"), BADGING.replace("MainActivity", "DifferentActivity"),
            BADGING + "application-debuggable\n", BADGING + "application-testOnly\n",
            BADGING + "uses-permission: name='android.permission.INTERNET'\n",
        ):
            with self.subTest(badging=data), self.assertRaises(ValueError):
                check_metadata(data, CERT, PIN, 1)

    def test_fixture_is_not_a_candidate_even_for_a_first_install(self):
        fixture = BADGING.replace("0.2.0", "0.1.0-fixture").replace("versionCode='2'", "versionCode='1'")
        self.assertEqual(1, check_metadata(fixture, CERT, PIN, 0, fixture=True))
        with self.assertRaises(ValueError):
            check_metadata(fixture, CERT, PIN, 0)
        with self.assertRaises(ValueError):
            check_metadata(BADGING, CERT, PIN, 0, fixture=True)
