"""Read Gradle JUnit reports for CI. A missing or unreadable run is not a pass."""

from dataclasses import dataclass, field
import glob
import sys
import xml.etree.ElementTree as ET

UNIT_RESULTS = "**/build/test-results/**/TEST-*.xml"
ANDROID_RESULTS = "**/build/outputs/androidTest-results/**/TEST-*.xml"


@dataclass
class Results:
    executed: list[str] = field(default_factory=list)
    skipped: int = 0
    failures: dict[str, str] = field(default_factory=dict)
    problems: list[str] = field(default_factory=list)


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
            if not classname or not name:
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


def main() -> int:
    results = collect()
    for problem in results.problems:
        print(problem)
    if "--summary" in sys.argv:
        print(f"{len(results.executed)} executed, {len(results.failures)} failed, {results.skipped} skipped.")
    else:
        for name, reason in results.failures.items():
            print(f"FAILED {name}\n  reason: {reason}")
    return 1 if results.problems or results.failures else 0


if __name__ == "__main__":
    sys.exit(main())
