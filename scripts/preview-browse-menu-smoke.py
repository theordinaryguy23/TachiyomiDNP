#!/usr/bin/env python3
"""Actual native Browse menu regression in normal and compact preview viewports."""
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

output = pathlib.Path(sys.argv[1])
package = "eu.kanade.tachiyomi.dnp.preview"


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=30)


def dump():
    adb("shell", "uiautomator", "dump", "/sdcard/preview-menu-smoke.xml")
    return ET.fromstring(adb("exec-out", "cat", "/sdcard/preview-menu-smoke.xml"))


def nodes(tree, rid):
    return [n for n in tree.iter("node") if n.get("resource-id", "").endswith("/" + rid) and n.get("package") == package]


def tap(node):
    bounds = [int(v) for v in re.findall(r"\d+", node.get("bounds", ""))]
    assert len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1], bounds
    adb("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))


def wait_for(predicate, label, timeout=45):
    deadline = time.monotonic() + timeout
    tree = None
    while time.monotonic() < deadline:
        try:
            tree = dump()
        except (subprocess.SubprocessError, ET.ParseError):
            time.sleep(1)
            continue
        if predicate(tree):
            return tree
        # Only handle the disposable emulator's system notification permission.
        for node in tree.iter("node"):
            if node.get("package") == "com.google.android.permissioncontroller" and node.get("resource-id", "").endswith("/permission_deny_button"):
                tap(node)
                break
        time.sleep(1)
    if tree is not None:
        (output / (label + "-FAILED.xml")).write_text(ET.tostring(tree, encoding="unicode"))
    (output / (label + "-FAILED.png")).write_bytes(adb("exec-out", "screencap", "-p"))
    raise AssertionError(label)


def capture(tree, label):
    (output / (label + ".xml")).write_text(ET.tostring(tree, encoding="unicode"))
    (output / (label + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))


def check(label):
    tree = wait_for(lambda t: nodes(t, "nav_browse"), label + "-navigation")
    if not nodes(tree, "source_health"):
        tap(nodes(tree, "nav_browse")[0])
    tree = wait_for(lambda t: nodes(t, "action_more") and nodes(t, "action_filter") and nodes(t, "source_health"), label + "-browse")
    capture(tree, label + "-browse")
    assert len(nodes(tree, "action_more")) == 1, "Expected exactly one explicit global More action"
    assert len(nodes(tree, "action_filter")) == 1, "Expected direct filter action"
    unexpected = [
        (n.get("resource-id"), n.get("content-desc"))
        for n in tree.iter("node")
        if n.get("package") == package
        and (n.get("content-desc", "").strip().casefold() == "more options" or n.get("resource-id", "").endswith("/action_source_health"))
    ]
    assert not unexpected, f"Unexpected second overflow menu: {unexpected}"
    tap(nodes(tree, "source_health")[0])
    tree = wait_for(lambda t: nodes(t, "health_summary") and nodes(t, "copy_diagnostics"), label + "-source-health")
    capture(tree, label + "-source-health")
    adb("shell", "input", "keyevent", "4")
    wait_for(lambda t: nodes(t, "source_health"), label + "-return-browse")
    print(f"PASS {label}: one global More, direct filter, no native overflow, direct Source Health screen")


check("preview-normal")
# 320dp compact width, keeping both action buttons directly reachable.
try:
    adb("shell", "wm", "size", "640x1280")
    adb("shell", "wm", "density", "320")
    time.sleep(5)
    check("preview-compact")
finally:
    adb("shell", "wm", "size", "reset")
    adb("shell", "wm", "density", "reset")
