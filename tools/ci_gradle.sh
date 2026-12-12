#!/usr/bin/env bash
# Report the failing invocation in its own check without a write-capable token.
set -euo pipefail
log=$(mktemp)
trap 'rm -f "$log"' EXIT
if ./gradlew "$@" --stacktrace 2>&1 | tee "$log"; then exit 0; fi

python3 - "$log" <<'PY'
from pathlib import Path
import re
import sys

lines = Path(sys.argv[1]).read_text(errors="replace").splitlines()
# Prefer the original compiler, lint and test diagnostics over Gradle's stack trace.
issue = re.compile(r"^e: |\.kts?:\d+[: ]|[Ee]rror:|^Execution failed| FAILED$|^> (?!Task )|^Could not |^Caused by:")
details = [line for line in lines if issue.search(line)]
for line in (details[:16] or lines[-12:]):
    print("::error title=Gradle::" + line[:900].replace("%", "%25"))
PY
exit 1
