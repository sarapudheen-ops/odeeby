"""Black-box test of two signed, minified APKs on a fresh, disposable emulator.

Drive the real launcher and workshop editor over Android accessibility. No
instrumentation, debug-only entry point, private-file access or data clearing.
"""

from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

from verify_apk import PACKAGE, verify

MARKER = "000odeebyupgrade"  # sorts ahead of the first bundled brand


def adb(*args, timeout=30):
    # Never use an attached phone. Refuse ambiguous targets.
    return subprocess.check_output(["adb", "-e", *args], timeout=timeout, text=True, stderr=subprocess.STDOUT).strip()


def screen():
    # Only read fresh hierarchies. The IME and dialog transitions can briefly
    # make the window unavailable to UI Automator.
    path = "/sdcard/odeeby-smoke.xml"
    adb("shell", "rm", "-f", path)
    adb("shell", "uiautomator", "dump", path)
    try:
        return list(ET.fromstring(adb("exec-out", "cat", path)).iter("node"))
    except (subprocess.CalledProcessError, ET.ParseError):
        return []


def wait_for(label, *, tap=False, timeout=40):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        nodes = screen()
        for node in nodes:
            if node.get("package") != PACKAGE or node.get("enabled") != "true":
                continue
            values = (node.get("text", ""), node.get("content-desc", ""), node.get("class", ""))
            if not any(value == label or value.startswith(label + "\n") or value.startswith(label + " · ") for value in values):
                continue
            if tap:
                x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            return
        time.sleep(0.5)
    visible = [n.get("text") for n in nodes if n.get("text")]
    raise RuntimeError(f"Did not find {label!r}; screen: {visible[:14]}")


def launch_catalog(code):
    installed = adb("shell", "dumpsys", "package", PACKAGE)
    if not re.search(rf"\bversionCode={code}\b", installed):
        raise RuntimeError(f"Expected installed versionCode={code}")
    # Launch the exact component already checked in both APK manifests. A
    # package-only implicit start can require CATEGORY_DEFAULT, which a
    # MAIN/LAUNCHER activity does not have to advertise.
    adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
        "-c", "android.intent.category.LAUNCHER", "-n", f"{PACKAGE}/.MainActivity")
    wait_for("ODEEBY")
    wait_for("Database", tap=True)


def check_upgrade(folder):
    fixture, candidate = folder / "fixture.apk", folder / "candidate.apk"
    signer = (folder / "certificate.sha256").read_text().strip()
    before = verify(fixture, signer, 0, fixture=True)
    after = verify(candidate, signer, before)
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("A disposable Android emulator is required")
    if f"package:{PACKAGE}" in adb("shell", "pm", "list", "packages").splitlines():
        raise RuntimeError("Refusing to overwrite an existing installation")

    adb("install", "-R", "-g", fixture, timeout=120)
    launch_catalog(before)
    wait_for("189 brands", timeout=120)
    wait_for("Add brand", tap=True)
    wait_for("android.widget.EditText", tap=True)
    adb("shell", "input", "text", MARKER)
    wait_for("Save", tap=True)
    wait_for("190 brands")
    wait_for(MARKER)

    adb("shell", "am", "force-stop", PACKAGE)
    adb("install", "-r", "-g", candidate, timeout=120)
    launch_catalog(after)
    wait_for("190 brands")
    wait_for(MARKER)
    wait_for("Backup", tap=True)
    wait_for("1 workshop edit")
    print(f"::notice title=Release rehearsal::Minified upgrade {before} to {after}: same temporary signer, workshop edit retained")


if __name__ == "__main__":
    try:
        check_upgrade(Path(sys.argv[1]))
    except (ValueError, RuntimeError, OSError, subprocess.SubprocessError) as error:
        detail = getattr(error, "output", None) or str(error)
        print("::error title=Release rehearsal::" + str(detail)[:900].replace("%", "%25").replace("\n", "%0A"))
        raise
