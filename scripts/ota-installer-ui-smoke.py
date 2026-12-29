#!/usr/bin/env python3
"""Exercise a real notification PendingIntent and Android installer UI in CI only."""
import argparse
import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument("--package", required=True)
parser.add_argument("--version", required=True, type=int)
parser.add_argument("--output", required=True, type=pathlib.Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=True)
SERIAL = "emulator-5554"

def adb(*command):
    return subprocess.check_output(["adb", "-s", SERIAL, *command], text=True, timeout=40)

assert adb("shell", "getprop", "ro.kernel.qemu").strip() == "1" or adb("shell", "getprop", "ro.boot.qemu").strip() == "1"
assert args.package == "eu.kanade.tachiyomi.dnp"

def dump(label):
    adb("shell", "uiautomator", "dump", "/sdcard/ci-ota-ui.xml")
    xml = adb("shell", "cat", "/sdcard/ci-ota-ui.xml")
    (args.output / (label + ".xml")).write_text(xml)
    return ET.fromstring(xml)

def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))

def version_ok():
    return re.search(r"\bversionCode=" + str(args.version) + r"\b", adb("shell", "dumpsys", "package", args.package)) is not None

adb("shell", "cmd", "statusbar", "expand-notifications")
time.sleep(2)
for attempt in range(8):
    root = dump(f"shade-{attempt}")
    nodes = [n for n in root.iter("node") if n.get("text", "").casefold() == "update ready to install"]
    if nodes:
        tap(nodes[0])
        break
    time.sleep(1)
else:
    raise SystemExit("Ready-to-install notification absent after process restart")

allowed_installer = {"com.android.packageinstaller", "com.google.android.packageinstaller",
                     "com.android.permissioncontroller", "com.google.android.permissioncontroller"}
confirmed = False
for attempt in range(15):
    time.sleep(2)
    root = dump(f"installer-{attempt}")
    buttons = [n for n in root.iter("node") if n.get("package") in allowed_installer
               and n.get("text", "").casefold() in {"update", "install"}
               and n.get("enabled") == "true"]
    if buttons:
        tap(buttons[0])
        confirmed = True
        print("PASS: tapped actual Android package installer confirmation")
        break
    if version_ok():
        raise SystemExit("Fixture was installed without observed required user confirmation")
if not confirmed:
    raise SystemExit("Android system install confirmation UI not observed")
for attempt in range(45):
    if version_ok():
        print("PASS: verified OTA fixture updated app through system UI, without adb install")
        break
    time.sleep(2)
else:
    dump("installer-timeout")
    raise SystemExit("System-confirmed OTA did not finish")
