"""Exercise the same CLI and Gradle report paths as the CI jobs."""

from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from ci_report_tests import unit_tasks

TOOLS = Path(__file__).resolve().parent
LAUNCH = '<testcase classname="App" name="launch"/>'
SKIPPED = '<testcase classname="App" name="launch"><skipped/></testcase>'
OTHER = '<testcase classname="App" name="screen"/>'


class ReportTest(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)
        self.xml = self.root / "app/build/outputs/androidTest-results/connected/debug/TEST-device.xml"
        self.xml.parent.mkdir(parents=True)

    def run_tool(self, script, *args):
        return subprocess.run(
            [sys.executable, TOOLS / script, *args], cwd=self.root, capture_output=True, text=True,
        )

    def verdict(self, status="0"):
        return self.run_tool("ci_failing_tests.py", "gradle.log", status, "App#launch")

    def test_missing_empty_unreadable_or_skipped_only_reports_fail_both_checks(self):
        for report in (None, "<testsuite/>", "<testsuite>", f"<testsuite>{SKIPPED}</testsuite>"):
            with self.subTest(report=report):
                if report is not None:
                    self.xml.write_text(report)
                self.assertEqual(1, self.verdict().returncode)
                self.assertEqual(1, self.run_tool("ci_report_tests.py", "--summary").returncode)

    def test_another_test_cannot_replace_the_launcher(self):
        self.xml.write_text(f"<testsuite>{SKIPPED}{OTHER}</testsuite>")
        result = self.verdict()
        self.assertEqual(1, result.returncode)
        self.assertIn("App#launch", result.stdout)

    def test_all_required_cases_must_run_on_each_emulator(self):
        for body in (LAUNCH, OTHER, SKIPPED + OTHER, LAUNCH + OTHER):
            with self.subTest(body=body):
                self.xml.write_text(f"<testsuite>{body}</testsuite>")
                result = self.run_tool("ci_failing_tests.py", "gradle.log", "0", "App#launch", "App#screen")
                self.assertEqual(0 if body == LAUNCH + OTHER else 1, result.returncode)

    def test_unit_reports_cannot_replace_device_results(self):
        unit = self.root / "app/build/test-results/testDebugUnitTest/TEST-App.xml"
        unit.parent.mkdir(parents=True)
        unit.write_text(f"<testsuite>{LAUNCH}</testsuite>")
        self.assertEqual(0, self.run_tool("ci_report_tests.py", "--summary").returncode)
        self.assertEqual(1, self.verdict().returncode)

    def test_launch_pass_counts_skipped_separately_and_requires_gradle_success(self):
        self.xml.write_text(f'<testsuite>{LAUNCH}<testcase classname="Other" name="test"><skipped/></testcase></testsuite>')
        result = self.verdict()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("1 passed, 1 skipped", result.stdout)
        self.assertEqual(1, self.verdict("1").returncode)
        (self.root / "gradle.log").write_text("App > launch FAILED\n")
        self.assertEqual(1, self.verdict().returncode)

    def test_passing_launch_does_not_hide_a_bad_report(self):
        self.xml.write_text(f"<testsuite>{LAUNCH}</testsuite>")
        for extra in (
            "<testsuite>",
            "<not-junit/>",
            "<testsuite><testcase/></testsuite>",
            '<testsuite><testcase classname="App" name="other"><error/></testcase></testsuite>',
            '<testsuite><testcase classname="App" name="other"><failure/></testcase></testsuite>',
        ):
            with self.subTest(extra=extra):
                self.xml.with_name("TEST-other.xml").write_text(extra)
                self.assertEqual(1, self.verdict().returncode)

    def test_expected_screen_suites_require_executed_cases(self):
        for body in (LAUNCH, SKIPPED, OTHER, OTHER + SKIPPED):
            with self.subTest(body=body):
                self.xml.write_text(f"<testsuite>{body}</testsuite>")
                result = self.run_tool("ci_failing_tests.py", "gradle.log", "0", "App")
                self.assertEqual(1 if body == SKIPPED else 0, result.returncode)
        self.assertEqual(1, self.run_tool("ci_failing_tests.py", "gradle.log", "0", "Other").returncode)

    def test_strict_units_require_each_suite_in_each_task(self):
        for module, task, suites in unit_tasks():
            folder = self.root / module / "build/test-results" / task
            folder.mkdir(parents=True)
            cases = "".join(f'<testcase classname="{suite}" name="one"/>' for suite in suites)
            (folder / "TEST-all.xml").write_text(f"<testsuite>{cases}</testsuite>")
        result = self.run_tool("ci_report_tests.py", "--verify-units")
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertIn("core/simulator:test:", result.stdout)
        report = self.root / "app/build/test-results/testReleaseUnitTest/TEST-all.xml"
        original = report.read_text()
        for xml in (original.replace("TerminalTranscriptTest", "OtherTest"),
                    original.replace('TerminalTranscriptTest" name="one"/>',
                                     'TerminalTranscriptTest" name="one"><skipped/></testcase>'),
                    "<testsuite>", None):
            with self.subTest(xml=xml):
                if xml is None:
                    report.unlink()
                else:
                    report.write_text(xml)
                result = self.run_tool("ci_report_tests.py", "--verify-units")
                self.assertEqual(1, result.returncode)
                self.assertIn("app:testReleaseUnitTest: required test did not execute: com.odeeby.app.ui.terminal.TerminalTranscriptTest",
                              result.stdout)
