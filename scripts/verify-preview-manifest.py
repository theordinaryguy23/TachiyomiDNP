#!/usr/bin/env python3
"""Fail closed if preview can own production links, install shared APKs or reuse authorities."""
import sys
import xml.etree.ElementTree as ET

ns = "{http://schemas.android.com/apk/res/android}"
root = ET.parse(sys.argv[1]).getroot()
package = "eu.kanade.tachiyomi.dnp.preview"
assert root.get("package") == package
app = root.find("application")
assert app is not None and app.get(ns + "allowBackup") == "false"
for perm in root.findall("uses-permission") + root.findall("uses-permission-sdk-23"):
    name = perm.get(ns + "name", "")
    assert name not in {
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.REQUEST_INSTALL_PACKAGES",
        "android.permission.REQUEST_DELETE_PACKAGES",
        "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
        "android.permission.QUERY_ALL_PACKAGES",
    }, name
authorities = [a for provider in app.findall("provider") for a in provider.get(ns + "authorities", "").split(";")]
assert package + ".provider" in authorities
assert all(a.startswith(package + ".") for a in authorities), authorities
assert not any(a.get(ns + "scheme") in {"tachiyomi", "tachiyomidnp"} for a in app.iter("data"))
activities = {a.get(ns + "name"): a for a in app.findall("activity")}
for name, activity in activities.items():
    if name.endswith("LoginActivity") or name.endswith("ExtensionInstallActivity"):
        raise AssertionError(f"Unexpected external account/shared-install activity: {name}")
    if name.endswith(("SearchActivity", "ReaderActivity")):
        assert activity.get(ns + "exported") == "false"
main = next(a for n, a in activities.items() if n.endswith(".ui.main.MainActivity"))
assert any(
    a.get(ns + "name") == "android.intent.action.MAIN"
    for intent in main.findall("intent-filter") for a in intent.findall("action")
)
print("PASS preview manifest:", package, authorities)
