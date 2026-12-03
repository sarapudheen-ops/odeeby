"""Prints only the tests that genuinely failed, from Gradle's JUnit XML.

Used by CI so a build failure comment names the failing tests and reasons
without guessing from log text.
"""

import glob
import sys
import xml.etree.ElementTree as ET

FAULTS = ("failure", "error")


# JVM unit tests and instrumented tests write their XML to different places.
RESULT_GLOBS = (
    "**/build/test-results/**/TEST-*.xml",
    "**/build/outputs/androidTest-results/**/TEST-*.xml",
)


def collect():
    """Returns (failed, total) by scanning Gradle's JUnit XML."""
    failed = []
    total = 0
    paths = sorted({p for pattern in RESULT_GLOBS for p in glob.glob(pattern, recursive=True)})
    for path in paths:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            total += 1
            for tag in FAULTS:
                node = case.find(tag)
                if node is None:
                    continue
                failed.append((case.get("classname", "?"), case.get("name", "?"), node))
    return failed, total


def main() -> int:
    failed, total = collect()
    if "--summary" in sys.argv:
        print(f"{total} test cases, {len(failed)} failed.")
        return 1 if failed else 0
    for classname, name, node in failed:
        message = (node.get("message") or node.text or "").strip().splitlines()
        print(f"FAILED {classname} > {name}")
        if message:
            print(f"  reason: {message[0][:400]}")
    if total == 0:
        print("No JUnit XML found (the failure was not a test assertion).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
