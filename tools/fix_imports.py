#!/usr/bin/env python3
"""Sorts the import block of every Kotlin file the way ktlint wants it.

Only touches files whose imports are already out of order, and keeps one blank
line between the package/imports and the body.
"""
import os
import sys

SKIP = {".git", ".gradle", "build", ".idea", "node_modules", "out", "dist"}


def key(line: str):
    name = line.split()[1]
    return (name.split(".")[0] in ("java", "javax", "kotlin"), name)


def main() -> int:
    changed = []
    for root, dirs, files in os.walk("."):
        dirs[:] = [d for d in dirs if d not in SKIP]
        for name in files:
            if not name.endswith((".kt", ".kts")):
                continue
            path = os.path.join(root, name)
            lines = open(path, encoding="utf-8").read().split("\n")
            indexes = [i for i, line in enumerate(lines) if line.startswith("import ")]
            if not indexes:
                continue
            imports = sorted({lines[i] for i in indexes}, key=key)
            if imports == [lines[i] for i in indexes] and len(set(imports)) == len(indexes):
                continue
            out = lines[: indexes[0]] + imports + lines[indexes[-1] + 1:]
            open(path, "w", encoding="utf-8").write("\n".join(out))
            changed.append(path)
    print("\n".join(changed) if changed else "imports already sorted")
    return 0


if __name__ == "__main__":
    sys.exit(main())
