#!/usr/bin/env python3
"""Read-only UI smoke for a fresh English Android CI emulator after candidate install.

Do not run on a personal device: this expects the app on its initial library screen.
Checks real search navigation, results, no-match state, clearing the query and preference
navigation through Android accessibility nodes (not hard-coded screen coordinates).
"""
import argparse
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "eu.kanade.tachiyomi.dnp"
ACTIVE_DUMP = "/sdcard/tachi-settings-search-smoke.xml"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=30)


def dump():
    adb("shell", "uiautomator", "dump", ACTIVE_DUMP)
    return ET.fromstring(adb("shell", "cat", ACTIVE_DUMP).strip())


def find(root, resource=None, text=None):
    return [
        node
        for node in root.iter("node")
        if (resource is None or node.get("resource-id", "").endswith("/" + resource))
        and (text is None or node.get("text") == text or node.get("content-desc") == text)
        and node.get("package") == PACKAGE
    ]


def wait_for(predicate, label, output):
    deadline = time.monotonic() + 35
    last = None
    while time.monotonic() < deadline:
        try:
            last = dump()
        except (subprocess.SubprocessError, ET.ParseError):
            time.sleep(1)
            continue
        if predicate(last):
            ET.ElementTree(last).write(output / (label + ".xml"), encoding="utf-8")
            return last
        time.sleep(1)
    if last is not None:
        ET.ElementTree(last).write(output / (label + "-failed.xml"), encoding="utf-8")
    raise AssertionError("Expected " + label)


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
    if x2 <= x1 or y2 <= y1:
        raise AssertionError("Node is not visible: " + str(node.attrib))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)

    if adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        raise RuntimeError("Refusing to run outside an Android emulator")

    more = wait_for(lambda root: find(root, "action_more"), "library-menu", args.output)
    tap(find(more, "action_more")[0])

    settings = wait_for(lambda root: find(root, "settings_item"), "overflow-settings", args.output)
    tap(find(settings, "settings_item")[0])

    # On the actual 320x640 emulator Settings presents a large search card,
    # not a visible action_search menu item. Support both genuine UI modes.
    def search_entry(root):
        return find(root, "card_title", "Search settings") or find(root, "action_search")

    search = wait_for(search_entry, "settings-menu", args.output)
    tap(search_entry(search)[0])

    prompt = wait_for(
        lambda root: find(root, "search_src_text")
        and find(root, "text_label", "Search by setting name or category."),
        "empty-query-prompt",
        args.output,
    )
    tap(find(prompt, "search_src_text")[0])
    adb("shell", "input", "text", "zzznomatchsettingzz")
    wait_for(
        lambda root: find(root, "text_label", "No results found") and not find(root, "title_wrapper"),
        "no-match",
        args.output,
    )

    root = wait_for(lambda current: find(current, "search_close_btn"), "clear-query", args.output)
    tap(find(root, "search_close_btn")[0])
    prompt = wait_for(
        lambda current: find(current, "text_label", "Search by setting name or category.")
        and not find(current, "title_wrapper"),
        "cleared-prompt",
        args.output,
    )
    tap(find(prompt, "search_src_text")[0])
    adb("shell", "input", "text", "Create%sbackup")

    results = wait_for(
        lambda root: find(root, "title_wrapper") and find(root, "search_result_pref_title", "Create backup"),
        "matching-preferences",
        args.output,
    )
    tap(find(results, "search_result_pref_title", "Create backup")[0])
    def backup_destination(root):
        return (
            not find(root, "title_wrapper")
            and not find(root, "search_src_text")
            and find(root, text="Backup and restore")
            and find(root, text="Create backup")
        )

    # Backup settings request storage access on a clean Android 11+ emulator.
    # The test only navigates to the preference and does not grant storage
    # access or create a backup. Handle exactly the observed app dialog.
    def known_permission_prompt(root):
        return find(root, "alertTitle", "File permissions required") and find(root, "button2", "Cancel")

    destination = wait_for(
        lambda root: backup_destination(root) or known_permission_prompt(root),
        "matching-preference-destination-or-permission",
        args.output,
    )
    if known_permission_prompt(destination):
        tap(find(destination, "button2", "Cancel")[0])

    wait_for(backup_destination, "open-matching-preference", args.output)

    print("PASS: actual Settings search prompt, no-match, clear, results and preference navigation.")


if __name__ == "__main__":
    main()
