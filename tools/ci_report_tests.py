"""Prints only the tests that genuinely failed, from Gradle's JUnit XML.

Used by CI so a build failure comment names the failing tests and reasons
without guessing from log text.
"""

import glob
import sys
import xml.etree.ElementTree as ET

FAULTS = ("failure", "error")


def main() -> int:
    total = 0
    for path in sorted(glob.glob("**/build/test-results/**/TEST-*.xml", recursive=True)):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            for tag in FAULTS:
                node = case.find(tag)
                if node is None:
                    continue
                total += 1
                name = f"{case.get('classname', '?')} > {case.get('name', '?')}"
                message = (node.get("message") or node.text or "").strip().splitlines()
                print(f"FAILED {name}")
                if message:
                    print(f"  reason: {message[0][:400]}")
    if total == 0:
        print("No failing test cases found in JUnit XML (the failure was not a test assertion).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
