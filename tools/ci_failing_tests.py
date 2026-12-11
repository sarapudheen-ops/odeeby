"""Prints the failing instrumented tests and the reason each one failed.

Two sources, because either can be the only trace left behind:
  * the Gradle log, which prints one "<class> > <test> FAILED" line per test,
  * the JUnit XML, which carries the assertion message or the stack head.

The output is one line per failing test, ready to publish as an annotation.
The job log, the step summary and the report artifact were all unreadable from
outside for a red emulator run, which is why this exists.

A green run prints one passing-test line instead, so a reader of the check run
can tell "everything passed" from "nothing ran" without opening the job. The
script is handed the Gradle exit status as the optional second argument for
exactly that reason: no failures plus a failing build is a real problem, while
no failures plus a passing build is the good case and must not be reported as
a missing test run.
"""

import glob
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

GRADLE_FAILED = re.compile(r"^([A-Za-z0-9_.]+) > (.*?) FAILED$")


def from_gradle_log(path: pathlib.Path) -> list[str]:
    if not path.exists():
        return []
    seen = []
    for line in path.read_text(errors="replace").splitlines():
        line = line.strip()
        match = GRADLE_FAILED.match(line)
        if match:
            text = f"{match.group(1)} > {match.group(2)}"
            if text not in seen:
                seen.append(text)
    return seen


def junit_cases() -> tuple[list[str], int]:
    """Returns (failure lines, number of test cases the XML records)."""
    reasons = {}
    total = 0
    for path in glob.glob("**/build/outputs/androidTest-results/**/TEST-*.xml", recursive=True):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue
        for case in root.iter("testcase"):
            total += 1
            for tag in ("failure", "error"):
                node = case.find(tag)
                if node is None:
                    continue
                message = (node.get("message") or node.text or "").strip().splitlines()
                reason = message[0][:700] if message else "no message"
                reasons[f"{case.get('classname', '?')} > {case.get('name', '?')}"] = reason
    return [f"{name} :: {reason}" for name, reason in reasons.items()], total


def main() -> int:
    gradle_log = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "/tmp/gradle.log")
    gradle_status = sys.argv[2] if len(sys.argv) > 2 else ""
    reported, cases = junit_cases()
    failed = from_gradle_log(gradle_log)
    # JUnit lines carry the reason, so prefer them; add any Gradle-only failure.
    lines = list(reported)
    for name in failed:
        if not any(line.startswith(name) for line in lines):
            lines.append(f"{name} :: no JUnit detail")
    for line in lines:
        print(line)
    if lines:
        return 0
    if gradle_status not in ("", "0"):
        print("the emulator run failed before any test reported; see the gradle annotation")
    elif cases:
        print(f"all {cases} instrumented tests passed")
    else:
        print("no instrumented test reported; check the Run instrumented tests step")
    return 0


if __name__ == "__main__":
    sys.exit(main())
