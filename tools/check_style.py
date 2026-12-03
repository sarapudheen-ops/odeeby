#!/usr/bin/env python3
"""Local pre-flight for the two ktlint rules that bite most often.

Not a replacement for ktlint: it catches import order, blank lines inside the
import block, duplicates, long lines and a missing final newline before a push,
so a round trip through CI is not wasted. Run it from the repo root.
"""
import os
import sys

MAX_LINE = 140
SKIP = {".git", ".gradle", "build", ".idea", "node_modules", "out", "dist"}


def kotlin_files():
    for root, dirs, files in os.walk("."):
        dirs[:] = [d for d in dirs if d not in SKIP]
        for name in files:
            if name.endswith((".kt", ".kts")):
                yield os.path.join(root, name)


def import_key(line: str):
    name = line.split()[1]
    return (name.split(".")[0] in ("java", "javax", "kotlin"), name)


def main() -> int:
    problems = []
    for path in kotlin_files():
        text = open(path, encoding="utf-8").read()
        lines = text.split("\n")
        if not text.endswith("\n"):
            problems.append(f"{path}: no newline at end of file")
        if text.endswith("\n\n"):
            problems.append(f"{path}: blank line at end of file")
        for number, line in enumerate(lines, 1):
            if len(line) > MAX_LINE:
                problems.append(f"{path}:{number}: line is {len(line)} chars (max {MAX_LINE})")
            if line.rstrip() != line:
                problems.append(f"{path}:{number}: trailing whitespace")
            if line == "" and number < len(lines) and lines[number] == "}":
                problems.append(f"{path}:{number}: blank line before closing brace")
        indexes = [i for i, line in enumerate(lines) if line.startswith("import ")]
        if indexes:
            imports = [lines[i] for i in indexes]
            if imports != sorted(set(imports), key=import_key):
                problems.append(f"{path}: imports are not ordered (java/kotlin last)")
            if len(imports) != len(set(imports)):
                problems.append(f"{path}: duplicate import")
            for i in range(indexes[0], indexes[-1]):
                if lines[i].strip() == "":
                    problems.append(f"{path}: blank line inside the import block")
                    break
    if problems:
        print("\n".join(problems))
        return 1
    print("style pre-flight OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
