"""Keep the black-box update drill confined to a clean emulator and the verified launcher."""

from pathlib import Path
import unittest
from unittest.mock import call, patch

from smoke_upgrade import PACKAGE, check_upgrade, launch_catalog


class UpgradeDrillTest(unittest.TestCase):
    @patch('smoke_upgrade.wait_for')
    @patch('smoke_upgrade.adb')
    def test_launches_the_verified_component_not_a_package_only_intent(self, adb, wait):
        adb.side_effect = ['versionCode=2 minSdk=26', 'Status: ok']
        launch_catalog(2)
        adb.assert_called_with('shell', 'am', 'start', '-W', '-a', 'android.intent.action.MAIN',
                               '-c', 'android.intent.category.LAUNCHER', '-n', f'{PACKAGE}/.MainActivity')
        self.assertEqual([call('ODEEBY'), call('Database', tap=True)], wait.call_args_list)

    def test_refuses_the_wrong_installed_version_before_launch(self):
        with patch('smoke_upgrade.adb', return_value='versionCode=12 minSdk=26') as adb:
            with self.assertRaisesRegex(RuntimeError, 'versionCode=2'):
                launch_catalog(2)
            adb.assert_called_once_with('shell', 'dumpsys', 'package', PACKAGE)

    def test_never_installs_on_a_phone_or_over_an_existing_workshop(self):
        for replies, message in [(['0'], 'emulator'), (['1', f'package:{PACKAGE}'], 'existing installation')]:
            with self.subTest(replies=replies), patch.object(Path, 'read_text', return_value='pin'), \
                    patch('smoke_upgrade.verify', side_effect=[1, 2]), patch('smoke_upgrade.adb', side_effect=replies) as adb:
                with self.assertRaisesRegex(RuntimeError, message):
                    check_upgrade(Path('drill'))
                self.assertFalse(any('install' in c.args for c in adb.call_args_list))
