#!/usr/bin/env python3
"""Offline, disposable Android CI verification of extension repository choices.

Seed one reserved .invalid URL on the old app, verify exact preference survival
and actual settings/repository list after in-place upgrade, and separately verify
a genuinely fresh install has no repository. No external URL is opened.
"""
import argparse
import importlib.util
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

_spec=importlib.util.spec_from_file_location("native_visual",Path(__file__).with_name("v200-native-visual-smoke.py"))
native=importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(native)
PACKAGE=native.PACKAGE
PREFS=f"shared_prefs/{PACKAGE}_preferences.xml"
KEY="extension_repos"
SYNTHETIC="https://example.invalid/qa-extension-repo"
DISPLAY=SYNTHETIC+"/index.pb"


def preference_repos(root):
    entries=[n for n in root if n.get("name")==KEY]
    if len(entries)>1 or any(n.tag!="set" for n in entries):
        raise AssertionError("Invalid extension_repos preference type or duplicate key")
    return [n.text or "" for n in entries[0]] if entries else []


def read_preferences():
    try:
        return ET.fromstring(native.adb("shell","-T","run-as",PACKAGE,"cat",PREFS,binary=True))
    except subprocess.CalledProcessError:
        # Confirm absence instead of treating a failed file read as empty.
        result=native.adb("shell","run-as",PACKAGE,"sh","-c",f"'if [ -e {PREFS} ]; then echo exists; else echo absent; fi'")
        if result.strip()!="absent":
            raise
        return ET.Element("map")


def seed():
    native.adb("shell","am","force-stop",PACKAGE)
    root=read_preferences()
    for n in list(root):
        if n.get("name")==KEY:
            root.remove(n)
    entry=ET.SubElement(root,"set",{"name":KEY})
    ET.SubElement(entry,"string").text=SYNTHETIC
    native.write_app_file(PREFS,ET.tostring(root,encoding="utf-8",xml_declaration=True))
    assert preference_repos(read_preferences())==[SYNTHETIC]
    print("PASS: exact reserved synthetic extension repo seeded on old app")


def record(root,label,output):
    ET.ElementTree(root).write(output/(label+".xml"),encoding="utf-8")
    (output/(label+".png")).write_bytes(native.adb("exec-out","screencap","-p",binary=True))


def repo_row_titles(root):
    cats=native.nodes(root,resources=("cat_layout",))
    if not cats:
        return []
    parents={child:parent for parent in cats[0].iter() for child in parent}
    rows=[]
    for title in native.nodes(cats[0],resources=("title",)):
        parent=parents.get(title)
        # Actual CategoriesItemBinding structurally has a sibling reorder
        # icon (Add repo's plus icon or stored repo icon). The explanatory
        # InfoRepoMessage instead has a help_icon, not reorder.
        if parent is not None and any(n.get("resource-id","").endswith("/reorder") for n in parent):
            rows.append(title.get("text",""))
    return rows


def open_repos(output,expected):
    native.launch_library()
    r=native.open_settings_overflow(output)
    native.tap(native.nodes(r,resources=("settings_item",))[0])
    entry=lambda t:native.nodes(t,resources=("card_title",),texts=("Search settings",)) or native.nodes(t,resources=("action_search",))
    r=native.await_ui(entry,"repo-policy-settings-search",output)
    native.tap(entry(r)[0])
    r=native.await_ui(lambda t:native.nodes(t,resources=("search_src_text",)),"repo-policy-search-input",output)
    native.tap(native.nodes(r,resources=("search_src_text",))[0])
    native.adb("shell","input","text","Extension%srepos")
    match=lambda t:native.nodes(t,resources=("search_result_pref_title",),texts=("Extension repos",))
    r=native.await_ui(match,"repo-policy-search-result",output)
    native.tap(match(r)[0])
    title=lambda t:native.nodes(t,resources=("title",),texts=("Extension repos",))
    summary="1 repo" if expected else "No repositories configured. Add a repository you trust."
    r=native.await_ui(lambda t:title(t) and native.nodes(t,texts=(summary,)),
                      "repo-policy-actual-summary",output)
    record(r,"repo-policy-actual-summary",output)
    native.tap(title(r)[0])
    titles=repo_row_titles
    required=["Add repo",DISPLAY] if expected else ["Add repo"]
    # Wait for actual rendered rows; preference check is separate and exact.
    r=native.await_ui(lambda t:sorted(titles(t))==sorted(required),
                      "repo-policy-actual-list",output)
    record(r,"repo-policy-actual-list",output)
    return titles(r)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode",choices=("seed","verify-explicit","fresh"),required=True)
    parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args()
    native.ensure_ci()
    args.output.mkdir(parents=True,exist_ok=True)
    # Wi-Fi and cellular transport were disabled in the parent CI shell.
    # The test does not navigate to an external URL or trigger manual checks.
    if args.mode=="seed":
        seed()
        return
    expected=[SYNTHETIC] if args.mode=="verify-explicit" else []
    assert preference_repos(read_preferences())==expected,"Unexpected persisted extension repository choices"
    titles=open_repos(args.output,expected)
    assert preference_repos(read_preferences())==expected,"Repository UI rewrote explicit preference"
    print("PASS: actual repo policy",args.mode,"rows",titles)


if __name__=="__main__":
    main()
