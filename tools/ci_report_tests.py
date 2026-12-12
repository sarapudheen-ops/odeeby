"""Read Gradle JUnit reports for CI. A missing or unreadable run is not a pass."""

import argparse
from dataclasses import dataclass, field
import glob
import sys
import xml.etree.ElementTree as ET

UNIT_RESULTS = "**/build/test-results/**/TEST-*.xml"
ANDROID_RESULTS = "**/build/outputs/androidTest-results/**/TEST-*.xml"


# Every Gradle test task must produce its own evidence. A passing debug suite
# or another module must not mask a missing release run. Keep this list explicit
# so deleting or disabling a suite cannot silently lower the bar in CI.
UNIT_SUITES = {
    "app": (
        "app.adapter.BluetoothDiscoveryTest", "app.diagnostics.DiagnosticContractsTest",
        "app.diagnostics.DiagnosticsRepositoryTest", "app.service.AdapterNotificationTextTest",
        "app.ui.database.DatabaseControllerTest", "app.ui.terminal.TerminalTranscriptTest",
    ),
    "core/data": ("core.data.vehicle.VehicleCatalogTest", "core.data.vehicle.WorkshopBackupTest"),
    "core/transport-bt": (
        "core.transportbt.BleTransportTest", "core.transportbt.SppTransportTest", "core.transportbt.BluetoothSupportTest",
    ),
    "core/obd": (
        "core.obd.AdapterManagerTest", "core.obd.CommandQueueTest", "core.obd.DataPackTest", "core.obd.ExchangeTest",
        "core.obd.FramingIntegrityTest", "core.obd.HexTest", "core.obd.IsoTpTest", "core.obd.J1939Test", "core.obd.KlineTest",
        "core.obd.ObdDecodeTest", "core.obd.ObdPidTest", "core.obd.OneShotGrantTest", "core.obd.ProtocolBoundaryTest",
        "core.obd.ProtocolsTest", "core.obd.ResponseAssemblerTest", "core.obd.SafetyGateTest", "core.obd.SelfTestJsonTest",
        "core.obd.TerminalTest", "core.obd.UdsTest",
    ),
    "core/simulator": (
        "core.simulator.AdapterManagerLinkTest", "core.simulator.AdapterSessionTest", "core.simulator.IdentityFramingTest",
        "core.simulator.ObdServiceTest", "core.simulator.SchemaContractTest", "core.simulator.SessionLifecycleTest",
        "core.simulator.UdsEcuTest",
    ),
}


@dataclass
class Results:
    executed: list[str] = field(default_factory=list)
    skipped: int = 0
    failures: dict[str, str] = field(default_factory=dict)
    problems: list[str] = field(default_factory=list)

    def require(self, expected):
        # Require either a specific class#method or any executed case in a class.
        seen = set(self.executed) | {name.split("#", 1)[0] for name in self.executed}
        for name in expected:
            if name not in seen:
                self.problems.append(f"required test did not execute: {name}")

    def summary(self) -> str:
        return f"{len(self.executed)} executed, {len(self.failures)} failed, {self.skipped} skipped."


def collect(patterns=(UNIT_RESULTS, ANDROID_RESULTS)) -> Results:
    results = Results()
    paths = sorted({p for pattern in patterns for p in glob.glob(pattern, recursive=True)})
    for path in paths:
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError, LookupError) as error:
            results.problems.append(f"{path}: unreadable JUnit report: {error}")
            continue
        if root.tag not in ("testsuite", "testsuites"):
            results.problems.append(f"{path}: not a JUnit report")
            continue
        for case in root.iter("testcase"):
            classname, name = case.get("classname"), case.get("name")
            if not (classname or "").strip() or not (name or "").strip():
                results.problems.append(f"{path}: missing testcase class or name")
                continue
            fault = case.find("failure")
            if fault is None:
                fault = case.find("error")
            if fault is not None:
                message = (fault.get("message") or fault.text or "").strip().splitlines()
                results.failures[f"{classname} > {name}"] = message[0][:700] if message else "no message"
            elif case.find("skipped") is not None:
                results.skipped += 1
                continue
            results.executed.append(f"{classname}#{name}")
    if not results.executed:
        results.problems.append(f"no tests executed ({results.skipped} skipped)")
    return results


def unit_tasks():
    for module, suites in UNIT_SUITES.items():
        tasks = ("test",) if module in ("core/obd", "core/simulator") else ("testDebugUnitTest", "testReleaseUnitTest")
        for task in tasks:
            yield module, task, [f"com.odeeby.{suite}" for suite in suites]


def verify_units() -> int:
    failed = False
    total = Results()
    for module, task, expected in unit_tasks():
        results = collect((f"{module}/build/test-results/{task}/TEST-*.xml",))
        results.require(expected)
        print(f"{module}:{task}: {results.summary()}")
        for problem in results.problems:
            print(f"{module}:{task}: {problem}")
        for name, reason in results.failures.items():
            print(f"{module}:{task}: FAILED {name}: {reason}")
        failed |= bool(results.problems or results.failures)
        total.executed.extend(results.executed)
        total.skipped += results.skipped
        total.failures.update({f"{module}:{task}:{key}": value for key, value in results.failures.items()})
    print(f"Total by task: {total.summary()}")
    return int(failed)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--summary", action="store_true", help="summarize any local JUnit reports")
    mode.add_argument("--verify-units", action="store_true", help="require every CI unit test suite by module and variant")
    args = parser.parse_args()
    if args.verify_units:
        return verify_units()
    results = collect()
    for problem in results.problems:
        print(problem)
    if args.summary:
        print(results.summary())
    else:
        for name, reason in results.failures.items():
            print(f"FAILED {name}\n  reason: {reason}")
    return int(bool(results.problems or results.failures))


if __name__ == "__main__":
    sys.exit(main())
