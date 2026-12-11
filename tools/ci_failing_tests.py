"""Verify an emulator run and print one line per failure for check-run annotations.

Usage: ci_failing_tests.py [gradle.log [exit_status [required_class#method]]]
Gradle's log can be the only trace of a crash. Prefer the XML assertion when
both are present, but require an actual launcher result even on Gradle success.
"""

import pathlib
import re
import sys

from ci_report_tests import ANDROID_RESULTS, collect

GRADLE_FAILED = re.compile(r"^([A-Za-z0-9_.]+) > (.*?) FAILED$")


def main() -> int:
    gradle_log = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "/tmp/gradle.log")
    gradle_status = sys.argv[2] if len(sys.argv) > 2 else "0"
    required = sys.argv[3] if len(sys.argv) > 3 else None
    results = collect((ANDROID_RESULTS,))
    if gradle_log.exists():
        for line in gradle_log.read_text(errors="replace").splitlines():
            match = GRADLE_FAILED.match(line.strip())
            if match:
                name = f"{match.group(1)} > {match.group(2)}"
                results.failures.setdefault(name, "no JUnit detail")
    if required is not None and required not in results.executed:
        results.problems.append(f"required test did not execute: {required}")
    if gradle_status != "0":
        results.problems.append("emulator run failed; see the Gradle annotation")
    for problem in results.problems:
        print(problem)
    for name, reason in results.failures.items():
        print(f"{name} :: {reason}")
    if results.failures or results.problems:
        return 1
    if required:
        print(f"PASS {required}")
    print(f"Instrumented tests: {len(results.executed)} passed, {results.skipped} skipped")
    return 0


if __name__ == "__main__":
    sys.exit(main())
