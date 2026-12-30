#!/usr/bin/env python3
"""Synthetic private state on CI emulator only. The old app creates its own DB schema."""
import importlib.util
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(filename))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

fixture = load("library_fixture", "upgrade-library-fixture.py")
repos = load("repo_policy", "extension-repo-policy-smoke.py")
native = repos.native
PACKAGE = native.PACKAGE
BASE = "/data/user/0/" + PACKAGE
DB = BASE + "/databases/tachiyomi.db"
PREFS = BASE + "/" + repos.PREFS
SENTINEL = BASE + "/files/ci-legacy-sentinel"
SYNTHETIC = repos.SYNTHETIC
KEY = repos.KEY

def require(ok, message):
    if not ok:
        raise AssertionError(message)

def adb(*args, **kwargs):
    return native.adb(*args, **kwargs)

def shell(command, **kwargs):
    return adb("shell", "-T", command, **kwargs)

def guard():
    native.ensure_ci()
    require(adb("shell", "id", "-u").strip() == "0", "CI emulator root required")
    shell("iptables -C OUTPUT '!' -o lo -j REJECT")
    shell("ip6tables -C OUTPUT '!' -o lo -j REJECT")

def exists(path):
    result = shell("if test -e " + path + "; then echo yes; else echo no; fi").strip()
    require(result in {"yes", "no"}, "Cannot determine fixture file existence")
    return result == "yes"

def force_stop():
    adb("shell", "am", "force-stop", PACKAGE)

def install(apk):
    output = adb("install", "--no-streaming", "-r", str(apk), timeout=180)
    print(output.strip())
    require("Success" in output, "IN_PLACE_INSTALL_FAILED")

def identity(expected_version, expected_code):
    dump = adb("shell", "dumpsys", "package", PACKAGE)
    require(re.search(r"versionCode=" + str(expected_code) + r"(?:\s|$)", dump), "Installed versionCode mismatch")
    require(re.search(r"versionName=" + re.escape(expected_version) + r"(?:\s|$)", dump), "Installed versionName mismatch")
    first = re.search(r"firstInstallTime=(.+)", dump)
    data_uid = shell("stat -c %u " + BASE).strip()
    require(first and data_uid.isdecimal(), "Cannot read installation identity")
    return {"firstInstallTime": first.group(1).strip(), "uid": data_uid}

def launch(label, logs):
    adb("logcat", "-b", "crash", "-c")
    force_stop()
    output = adb("shell", "am", "start", "-W", "-n", native.MAIN, timeout=60)
    (logs / (label + "-start.log")).write_text(output)
    require("Status: ok" in output, label + " launch failed")
    time.sleep(8)
    require(re.search(r"\d+", adb("shell", "pidof", PACKAGE)), label + " process not running")
    crash = adb("logcat", "-b", "crash", "-d")
    (logs / (label + "-crash.log")).write_text(crash)
    require("Process: " + PACKAGE + "," not in crash, label + " crashed")

def snapshot(target):
    force_stop()
    require(exists(DB), "SCHEMA_ERROR: real application DB missing")
    target.write_bytes(shell("cat " + DB, binary=True))
    require(target.stat().st_size > 0, "SCHEMA_ERROR: empty DB")
    wal = Path(str(target) + "-wal")
    if exists(DB + "-wal"):
        wal.write_bytes(shell("cat " + DB + "-wal", binary=True))
    return target

def schema_check(conn):
    required = {
        "categories": {"_id", "name", "sort", "flags", "manga_order"},
        "mangas": {"_id", "source", "url", "title", "status", "favorite", "initialized", "viewer", "hideTitle", "chapter_flags", "date_added"},
        "mangas_categories": {"_id", "manga_id", "category_id"},
        "chapters": {"_id", "manga_id", "url", "name", "read", "bookmark", "last_page_read", "pages_left", "chapter_number", "source_order", "date_fetch", "date_upload"},
        "history": {"history_id", "history_chapter_id", "history_last_read", "history_time_read"},
    }
    versions = conn.execute("PRAGMA user_version").fetchone()[0]
    for table, fields in required.items():
        actual = {row[1] for row in conn.execute("PRAGMA table_info(" + table + ")")}
        require(fields <= actual, "SCHEMA_ERROR " + table + " missing " + str(fields - actual))
    return versions

def seed_db(path):
    with sqlite3.connect(path) as conn:
        schema_version = schema_check(conn)
        fixture.seed(conn)
        fixture.verify(conn)
    return schema_version

def verify_db(path):
    with sqlite3.connect(path) as conn:
        schema_version = schema_check(conn)
        fixture.verify(conn)
    return schema_version

def write_private(path, data, original=None):
    # Owner/group copied from the existing real app data. Restore app SELinux labeling after rename.
    require(path in {DB, PREFS, SENTINEL}, "Unexpected private path")
    reference = original or (path if exists(path) else BASE)
    owner = shell("stat -c %u:%g " + reference).strip()
    require(re.fullmatch(r"\d+:\d+", owner), "Unknown app file owner")
    label = shell("ls -Zd " + reference).split()[0]
    require(re.fullmatch(r"u:object_r:app_data_file:s0(?::c[0-9, c]+)?", label) and " " not in label, "Unknown app SELinux label")
    stage = path + ".ci-stage"
    parent = str(Path(path).parent)
    if not exists(parent):
        shell("mkdir -p " + parent + "; chown " + owner + " " + parent + "; chmod 700 " + parent + "; restorecon " + parent)
    shell("umask 077; cat > " + stage, stdin=data)
    import hashlib
    require(shell("sha256sum " + stage).split()[0] == hashlib.sha256(data).hexdigest(), "Fixture transfer hash mismatch")
    shell("chown " + owner + " " + stage + "; chmod 600 " + stage + "; mv -f " + stage + " " + path + "; restorecon " + path)
    require(shell("sha256sum " + path).split()[0] == hashlib.sha256(data).hexdigest(), "Fixture published hash mismatch")
    # Label must match the baseline app's real MLS/MCS category, not just type.
    if shell("ls -Zd " + path).split()[0] != label:
        shell("chcon " + label + " " + path)
    require(shell("ls -Zd " + path).split()[0] == label, "App fixture label invalid")
    require(shell("stat -c %u:%g " + path).strip() == owner, "App fixture owner invalid")

def preferences():
    if not exists(PREFS):
        return ET.Element("map")
    return ET.fromstring(shell("cat " + PREFS, binary=True))

def repo_entries():
    root = preferences()
    values = repos.preference_repos(root)
    present = any(n.get("name") == KEY for n in root)
    return present, values

def seed_preferences(mode):
    root = preferences()
    for node in list(root):
        if node.get("name") == KEY:
            root.remove(node)
    if mode == "explicit":
        entry = ET.SubElement(root, "set", {"name": KEY})
        ET.SubElement(entry, "string").text = SYNTHETIC
    write_private(PREFS, ET.tostring(root, encoding="utf-8", xml_declaration=True), PREFS if exists(PREFS) else BASE)
    assert_repo(mode, baseline=True)

def assert_repo(mode, baseline=False):
    present, values = repo_entries()
    if mode == "explicit":
        require(present and values == [SYNTHETIC], "EXPLICIT_REPO_NOT_PRESERVED")
    else:
        require(values == [], "IMPLICIT_REPO_MATERIALIZED")
        if baseline:
            require(not present, "Legacy implicit case must actually be unset")

def main():
    baseline, candidate = map(Path, sys.argv[1:3])
    version, code, mode, native_repo = sys.argv[3:7]
    logs = Path(sys.argv[7]); logs.mkdir(parents=True, exist_ok=True)
    guard()
    require("package:" + PACKAGE not in adb("shell", "pm", "list", "packages", PACKAGE), "Baseline emulator not clean")
    install(baseline)
    before = identity(version, int(code))
    launch("baseline", logs)
    old_db = snapshot(logs / "fixture.db")
    schema_before = seed_db(old_db)
    # Close the host SQLite connection and checkpoint before publishing the staged DB.
    stage_data = old_db.read_bytes()
    write_private(DB, stage_data)
    shell("rm -f " + DB + "-wal " + DB + "-shm")
    seed_preferences(mode)
    marker = ("legacy-upgrade:" + version + ":" + mode).encode()
    write_private(SENTINEL, marker)
    launch("baseline-fixture", logs)
    require(verify_db(snapshot(logs / "baseline-readback.db")) == schema_before, "Old app schema changed after seed")
    assert_repo(mode, baseline=True)
    require(shell("cat " + SENTINEL, binary=True) == marker, "Baseline sentinel mismatch")

    # Deliberately same installed package, same data directory, no reset/uninstall.
    install(candidate)
    after = identity("2.0.0", 129)
    require(before == after, "Installed identity or first-install time changed")
    launch("candidate", logs)
    schema_after = verify_db(snapshot(logs / "candidate-readback.db"))
    assert_repo(mode)
    require(shell("cat " + SENTINEL, binary=True) == marker, "Private install sentinel lost")
    if native_repo == "true":
        output = logs / "repo-ui"
        output.mkdir(exist_ok=True)
        # Native helper opens the actual Settings > Browse > Extension repos list.
        titles = repos.open_repos(output, [SYNTHETIC] if mode == "explicit" else [])
        force_stop()
        assert_repo(mode)
        print("PASS rendered repo rows", titles)
    result = {"baseline": version, "mode": mode, "candidate": "2.0.0",
              "identity": before, "schema_before": schema_before, "schema_after": schema_after,
              "native_repo": native_repo == "true", "titles": fixture.TITLE_COUNT,
              "chapters_history_bookmarks": fixture.CHAPTER_COUNT}
    (logs / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print("PASS actual signed in-place upgrade", result)

if __name__ == "__main__":
    main()

