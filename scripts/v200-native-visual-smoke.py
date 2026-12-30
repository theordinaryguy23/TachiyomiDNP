#!/usr/bin/env python3
"""Native Android visual/screen journey QA, on the CI-owned emulator only.

Outputs unedited screencap PNGs, semantic XML, actual activity/viewport evidence,
and raw launch/gfxinfo/memory measurements. No public sources/accounts queried.
The measurement is comparable within the same runner, not real-phone FPS.
"""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import statistics
import struct
import subprocess
import time
import xml.etree.ElementTree as ET
import zlib

PACKAGE = "eu.kanade.tachiyomi.dnp"
SERIAL = "emulator-5554"
MAIN = PACKAGE + "/eu.kanade.tachiyomi.ui.main.MainActivity"
READER = "eu.kanade.tachiyomi.ui.reader.ReaderActivity"
TITLE = "A Paper Garden"
MARKERS = [(31+i*8, 110+i*5, 116-i*7) for i in range(9)]
EXPECTED_RESUME_MARKER = MARKERS[4]
DUMP = "/sdcard/tachi-v200-visual.xml"
MATRIX = [
    ("normal-light", 720, 1600, 320, 1.0, "no", True),
    ("normal-dark", 720, 1600, 320, 1.0, "yes", True),
    ("compact-large-text", 640, 1280, 320, 1.3, "no", False),
    ("expanded-light", 1760, 1200, 320, 1.0, "no", False),
]


def adb(*args, binary=False, stdin=None, timeout=45):
    cmd = ["adb", "-s", SERIAL, *args]
    result = subprocess.run(cmd, input=stdin, capture_output=True, timeout=timeout, check=True)
    return result.stdout if binary else result.stdout.decode("utf-8", errors="replace")


def ensure_ci():
    if os.environ.get("GITHUB_ACTIONS") != "true":
        raise RuntimeError("This script is exclusively for disposable GitHub Actions emulators")
    if not any(adb("shell", "getprop", k).strip() == "1" for k in ("ro.kernel.qemu", "ro.boot.qemu")):
        raise RuntimeError("Not an Android emulator")


def write_app_file(path, data):
    if not re.fullmatch(r"[a-zA-Z0-9_/.\-]+", path):
        raise ValueError("unsafe fixture path")
    # Only exact CI fixture paths, in the app-private run-as sandbox.
    adb("shell", "-T", "run-as", PACKAGE, "sh", "-c",
        f"'umask 077; mkdir -p {Path(path).parent}; cat > {path}'", stdin=data)
    found = adb("shell", "run-as", PACKAGE, "sha256sum", path).split()[0]
    assert found == hashlib.sha256(data).hexdigest(), "fixture preference hash mismatch"


def set_theme(name):
    adb("shell", "am", "force-stop", PACKAGE)
    prefs = f"shared_prefs/{PACKAGE}_preferences.xml"
    try:
        root = ET.fromstring(adb("shell", "-T", "run-as", PACKAGE, "cat", prefs, binary=True))
    except subprocess.CalledProcessError:
        root = ET.Element("map")
    for key, tag, value in [
        ("light_theme", "string", name), ("dark_theme", "string", name),
        ("night_mode", "int", "-1"), ("pref_theme_dark_amoled_key", "boolean", "false"),
    ]:
        for old in list(root):
            if old.get("name") == key:
                root.remove(old)
        child = ET.SubElement(root, tag, {"name": key})
        if tag == "string":
            child.text = value
        else:
            child.set("value", value)
    write_app_file(prefs, ET.tostring(root, encoding="utf-8", xml_declaration=True))


def ui():
    adb("shell", "uiautomator", "dump", DUMP, timeout=25)
    return ET.fromstring(adb("shell", "cat", DUMP))


def nodes(root, resources=(), texts=()):
    return [n for n in root.iter("node") if n.get("package") == PACKAGE
            and (not resources or n.get("resource-id", "").split("/")[-1] in resources)
            and (not texts or n.get("text", "") in texts or n.get("content-desc", "") in texts)
            and n.get("visible-to-user", "true") == "true"
            and len(re.findall(r"-?\d+", n.get("bounds", ""))) == 4
            and (lambda b: b[2] > b[0] and b[3] > b[1])(list(map(int, re.findall(r"-?\d+", n.get("bounds", "")))))]


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
    assert x2 > x1 and y2 > y1
    adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))


def foreground():
    # mResumedActivity may be replaced by topResumedActivity on API 35.
    lines = adb("shell", "dumpsys", "activity", "activities").splitlines()
    return "\n".join(line.strip() for line in lines if
                    re.search(r"(topResumedActivity|mResumedActivity|ResumedActivity)", line))


def notification_deny_control(root):
    # Only the standard exact notification prompt observed on a disposable
    # API 35 CI emulator. Never auto-grant or click arbitrary OS dialogs.
    package="com.google.android.permissioncontroller"
    prompt=any(n.get("package")==package
               and n.get("resource-id","").endswith(":id/permission_message")
               and n.get("text")=="Allow TachiyomiDNP to send you notifications?"
               for n in root.iter("node"))
    if prompt:
        return next((n for n in root.iter("node")
                     if n.get("package")==package
                     and n.get("resource-id","").endswith(":id/permission_deny_button")
                     and n.get("clickable")=="true"),None)
    return None


def notification_warning_ok(root):
    # App follow-up after the observed user-denied notifications dialog.
    # Dismiss the exact warning, not arbitrary buttons labelled OK.
    if (nodes(root,resources=("alertTitle",),texts=("Warning",))
            and nodes(root,resources=("message",),texts=("Allowing notifications is recommended to keep your library and app up to date.",))):
        return next((n for n in nodes(root,resources=("button1",),texts=("OK",))
                     if n.get("clickable")=="true"),None)
    return None


def immersive_hint_ok(root):
    # Exact Android first-use fullscreen information panel visible on the
    # tested API35 emulator. This is not a permission or security decision.
    known=any(n.get("package")=="android" and n.get("resource-id")=="android:id/immersive_cling_title"
              and n.get("text")=="Viewing full screen" for n in root.iter("node"))
    if known:
        return next((n for n in root.iter("node") if n.get("package")=="android"
                     and n.get("resource-id")=="android:id/ok" and n.get("text")=="Got it"
                     and n.get("clickable")=="true"),None)
    return None


def await_ui(predicate, label, output, timeout=40):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            last = ui()
            decline=notification_deny_control(last)
            if decline is not None:
                ET.ElementTree(last).write(output/(label+"-notification-denied.xml"),encoding="utf-8")
                tap(decline)
                time.sleep(.5)
                continue
            warning=notification_warning_ok(last)
            if warning is not None:
                ET.ElementTree(last).write(output/(label+"-notification-warning-dismissed.xml"),encoding="utf-8")
                tap(warning)
                time.sleep(.5)
                continue
            immersive=immersive_hint_ok(last)
            if immersive is not None:
                ET.ElementTree(last).write(output/(label+"-fullscreen-hint-dismissed.xml"),encoding="utf-8")
                tap(immersive)
                time.sleep(.5)
                continue
            if predicate(last):
                return last
        except (ET.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(0.5)
    if last is not None:
        ET.ElementTree(last).write(output / (label + "-FAILED.xml"), encoding="utf-8")
    (output / (label + "-FAILED.png")).write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    raise AssertionError(f"Failed to reach {label}: {foreground()}")


def png_dimensions(png):
    if png[:8] != b"\x89PNG\r\n\x1a\n" or png[12:16] != b"IHDR":
        raise ValueError("Not a real PNG")
    return struct.unpack(">II", png[16:24])


def paeth(a, b, c):
    p = a + b - c
    pa, pb, pc = abs(p-a), abs(p-b), abs(p-c)
    return a if pa <= pb and pa <= pc else b if pb <= pc else c


def rgb565_roundtrip(color):
    # Actual Android reader screenshots use RGB565-decoded page bitmaps.
    # Expand exact encoded bit values to 8-bit channels; no fuzzy tolerance.
    return tuple(round((c >> shift) * 255 / max_value)
                 for c,shift,max_value in zip(color,(3,2,3),(31,63,31)))


def marker_variant_map(colors):
    variants={}
    for color in colors:
        for variant in (color,rgb565_roundtrip(color)):
            if variant in variants and variants[variant]!=color:
                raise ValueError("Ambiguous page marker under RGB565")
            variants[variant]=color
    return variants


def marker_counts(png, colors=MARKERS):
    """Read native 8-bit RGB/RGBA screenshot scanlines (no imaging dependency)."""
    width, height = png_dimensions(png)
    _, _, depth, mode, _, _, interlace = struct.unpack(">IIBBBBB", png[16:29])
    if depth != 8 or mode not in (2, 6) or interlace:
        raise ValueError(f"Unsupported screencap format: depth={depth}, mode={mode}")
    bpp = 3 if mode == 2 else 4
    cursor = 8
    compressed = bytearray()
    while cursor+12 <= len(png):
        length, kind = struct.unpack(">I4s", png[cursor:cursor+8])
        payload = png[cursor+8:cursor+8+length]
        if kind == b"IDAT":
            compressed.extend(payload)
        cursor += 12 + length
        if kind == b"IEND":
            break
    raw = zlib.decompress(compressed)
    stride = width * bpp
    if len(raw) != height*(stride+1):
        raise ValueError("Malformed screenshot rows")
    prev = bytearray(stride)
    counts = Counter()
    targets = marker_variant_map(colors)
    # Native screenshots are lossless; sample every third pixel and row, but
    # reconstruct each scanline to handle arbitrary PNG filter algorithms.
    for y in range(height):
        start = y*(stride+1)
        filter_type = raw[start]
        row = bytearray(raw[start+1:start+1+stride])
        if filter_type not in range(5):
            raise ValueError("Unknown screenshot PNG filter")
        if filter_type:
            for x in range(stride):
                a = row[x-bpp] if x >= bpp else 0
                b = prev[x]
                c = prev[x-bpp] if x >= bpp else 0
                d = a if filter_type == 1 else b if filter_type == 2 else ((a+b)//2) if filter_type == 3 else paeth(a,b,c)
                row[x] = (row[x]+d) & 255
        if y % 3 == 0:
            for x in range(0, stride, bpp * 3):
                color = tuple(row[x:x+3])
                if color in targets:
                    counts[targets[color]] += 1
        prev = row
    return counts


def accessibility_summary(root, density):
    counts = Counter()
    small = []
    unlabeled = []
    for n in root.iter("node"):
        if n.get("package") != PACKAGE or n.get("clickable") != "true":
            continue
        b = list(map(int, re.findall(r"-?\d+", n.get("bounds", ""))))
        if len(b) != 4 or b[2] <= b[0] or b[3] <= b[1]:
            continue
        counts["visible_clickable"] += 1
        width, height = (b[2]-b[0])*160/density, (b[3]-b[1])*160/density
        if width < 48 or height < 48:
            small.append({"id": n.get("resource-id"), "width_dp": round(width, 1), "height_dp": round(height, 1)})
        # Clickable containers can legitimately derive names from child semantics.
        if not any(child.get("text") or child.get("content-desc") for child in n.iter("node")):
            unlabeled.append(n.get("resource-id"))
    return {"visible_clickable": counts["visible_clickable"], "small_bounds_review": small,
            "unlabeled_container_review": unlabeled, "not_a_TalkBack_or_contrast_certification": True}


def capture(output, name, root, width, height, density, report, read_marker=False):
    if PACKAGE not in foreground():
        raise AssertionError("Refusing to capture non-app foreground: " + foreground())
    png = adb("exec-out", "screencap", "-p", binary=True)
    dims = png_dimensions(png)
    # Expected logical landscape may be returned rotated. Retain actual dimensions.
    if dims not in ((width,height), (height,width)):
        raise AssertionError(f"Wrong viewport for {name}: {dims} not {width}x{height}")
    (output / (name + ".png")).write_bytes(png)
    ET.ElementTree(root).write(output / (name + ".xml"), encoding="utf-8")
    state = {"pixels": dims, "foreground": foreground(), "png_sha256": hashlib.sha256(png).hexdigest(),
             "accessibility": accessibility_summary(root,density)}
    if read_marker:
        counts = marker_counts(png)
        state["native_page_marker_counts"] = {"%d,%d,%d" % c: n for c,n in counts.items()}
        if sum(counts.values()) < (dims[0]*dims[1]//9)*0.005:
            raise AssertionError("Reader canvas did not show an original fixture page")
    report[name] = state
    print("PASS native capture", name, dims)


def launch_library():
    adb("shell", "am", "force-stop", PACKAGE)
    result = adb("shell", "am", "start", "-W", "-a", "eu.kanade.tachiyomi.SHOW_LIBRARY", "-n", MAIN, timeout=70)
    if "Error:" in result or "Exception" in result:
        raise AssertionError(result)
    return result


def open_settings_overflow(output):
    # The old comparator can retain an expanded Library filter sheet. The
    # actual LibraryController handleBack() collapses it; only use Back when
    # its expanded Display options row is visible. Fresh stable toolbar
    # coordinates avoid tapping the Filter target during layout transitions.
    library=lambda r: nodes(r,resources=("library_layout",))
    expanded=lambda r: nodes(r,resources=("view_options",),texts=("Display options",))
    for attempt in range(3):
        r=await_ui(lambda t:library(t) and nodes(t,resources=("action_more",)),
                   "settings-entry",output)
        if expanded(r):
            ET.ElementTree(r).write(output/f"settings-expanded-sheet-{attempt}.xml",encoding="utf-8")
            adb("shell","input","keyevent","4")
            await_ui(lambda t:library(t) and not expanded(t),"settings-sheet-collapsed",output)
        time.sleep(1.0)
        r=ui()
        if expanded(r):
            continue
        more=[n for n in nodes(r,resources=("action_more",),texts=("More",))
              if n.get("clickable")=="true"]
        if not more:
            continue
        ET.ElementTree(r).write(output/f"settings-toolbar-tap-{attempt}.xml",encoding="utf-8")
        tap(more[0])
        try:
            return await_ui(lambda t:nodes(t,resources=("settings_item",)),
                            f"settings-menu-attempt-{attempt}",output,timeout=12)
        except AssertionError:
            if not library(ui()):
                raise
    raise AssertionError("Actual Library More action did not open settings menu after bounded taps")


def browse_toolbar_state(root):
    # Only root toolbar descendants. A real Android overflow is labeled
    # "More options" and has no stable id; unrelated menu actions elsewhere
    # must not count. Positive visible bounds are enforced by nodes().
    toolbars=nodes(root,resources=("toolbar",))
    members=[n for toolbar in toolbars for n in nodes(toolbar)]
    members=list(dict.fromkeys(members))
    global_more=[n for n in members if n.get("resource-id","").split("/")[-1]=="action_more"
                 and n.get("clickable")=="true"]
    overflow=[n for n in members if n.get("content-desc")=="More options"
              and n.get("clickable")=="true"]
    filters=[n for n in members if n.get("resource-id","").split("/")[-1]=="action_filter"
             and n.get("clickable")=="true"]
    header=[n for n in nodes(root,resources=("source_health",),texts=("Source Health Center",))
            if n.get("clickable")=="true" and n.get("enabled","true")=="true"]
    return {"direct_more":len(global_more),"platform_overflow":len(overflow),
            "filter":len(filters),"source_health_header":len(header)}


def single_browse_toolbar(root):
    return browse_toolbar_state(root)=={"direct_more":1,"platform_overflow":0,
                                         "filter":1,"source_health_header":1}


def browse_menu_journey(output,width,height,density,report):
    # Health Center opens offline without initiating any real source request.
    # Test the actual header and the single direct global More action.
    r=await_ui(single_browse_toolbar,"browse-single-toolbar",output)
    time.sleep(.7)
    r=ui()
    if not single_browse_toolbar(r):
        raise AssertionError("Browse toolbar/header changed before actual tap")
    tap(nodes(r,resources=("source_health",),texts=("Source Health Center",))[0])
    r=await_ui(lambda t:nodes(t,texts=("Source Health Center",))
               and nodes(t,resources=("health_summary",))
               and nodes(t,resources=("search_input",))
               and nodes(t,resources=("copy_diagnostics",))
               and nodes(t,resources=("empty",),texts=("No installed online catalogue sources.",)),
               "browse-health-header-destination",output)
    capture(output,"candidate-browse-source-health",r,width,height,density,report)
    report["browse_health_header_opened"]=True
    adb("shell","input","keyevent","4")
    r=await_ui(single_browse_toolbar,"browse-back-from-source-health",output)
    time.sleep(1)
    r=ui()
    if not single_browse_toolbar(r):
        raise AssertionError("Browse lost its single global More affordance")
    tap(nodes(r,resources=("action_more",),texts=("More",))[0])
    r=await_ui(lambda t:nodes(t,resources=("settings_item",)),
               "browse-global-more-menu",output)
    capture(output,"candidate-browse-global-more",r,width,height,density,report)
    tap(nodes(r,resources=("settings_item",))[0])
    r=await_ui(lambda t:nodes(t,texts=("Search settings",)) or
               nodes(t,resources=("action_search",)) and nodes(t,texts=("Settings",)),
               "browse-global-more-settings",output)
    report["browse_global_more_settings_opened"]=True
    return r


def via_nav(root, ids, fallback_action=None):
    matches = nodes(root, resources=ids)
    if matches:
        tap(matches[0])
        return "tap"
    # Existing explicit app shortcuts are used only when the larger adaptive
    # layout doesn't expose the nav resource id in the accessibility tree.
    if fallback_action:
        adb("shell", "am", "start", "-W", "-a", "eu.kanade.tachiyomi." + fallback_action, "-n", MAIN)
        return "app shortcut"
    raise AssertionError("Expected navigation target " + str(ids))


def measure_scroll(output, width, height):
    launches = []
    for _ in range(3):
        result = launch_library()
        match = re.search(r"TotalTime:\s*(\d+)", result)
        if "Status: ok" in result and match:
            launches.append(int(match.group(1)))
        time.sleep(2)
    if len(launches) < 2:
        raise AssertionError("Insufficient actual successful am start timing samples")
    await_ui(lambda r: nodes(r, resources=("library_layout","library_grid_recycler","bottom_nav")),
             "perf-library", output)
    adb("shell", "dumpsys", "gfxinfo", PACKAGE, "reset")
    for i in range(10):
        y1, y2 = int(height*0.70), int(height*0.36)
        if i % 5 == 4:
            y1,y2 = y2,y1
        adb("shell", "input", "swipe", str(width//2), str(y1), str(width//2), str(y2), "350")
    time.sleep(2)
    gfx = adb("shell", "dumpsys", "gfxinfo", PACKAGE)
    mem = adb("shell", "dumpsys", "meminfo", PACKAGE)
    (output/"launch-times.json").write_text(json.dumps(launches), encoding="utf-8")
    (output/"gfxinfo.txt").write_text(gfx, encoding="utf-8")
    (output/"meminfo.txt").write_text(mem, encoding="utf-8")
    def number(pattern,text,cast=int):
        m = re.search(pattern,text)
        return cast(m.group(1)) if m else None
    frames = number(r"Total frames rendered:\s*(\d+)",gfx)
    p95 = number(r"95th percentile:\s*(\d+(?:\.\d+)?)ms",gfx,float)
    jank = number(r"Janky frames:\s*(\d+)",gfx)
    pss = number(r"TOTAL PSS:\s*(\d+)",mem)
    if frames is None or frames < 10 or p95 is None or jank is None or pss is None:
        raise AssertionError("Insufficient real emulator perf measurements; see raw logs")
    return {"cold_launch_ms": launches, "median_launch_ms":statistics.median(launches),
            "frames":frames,"janky_frames":jank,"jank_pct":round(jank/frames*100,2),
            "frame_p95_ms":p95,"pss_kib":pss,
            "note":"same-run emulator measurements only; no physical device FPS claim"}



def real_grid_title(root, title=TITLE):
    # Continue-reading title uses its own resource ID and is not a grid click.
    return nodes(root,resources=("title","compact_title","manga_layout"),texts=(title,))


def loaded_reader_page(output, label, require_resume=False):
    deadline = time.monotonic() + 60
    tutorial_tapped=False
    last=None
    opened_at=None
    while time.monotonic() < deadline:
        if READER in foreground():
            if opened_at is None:
                opened_at=time.monotonic()
            try:
                last=ui()
            except (ET.ParseError,subprocess.SubprocessError):
                time.sleep(.5)
                continue
            immersive=immersive_hint_ok(last)
            if immersive is not None:
                ET.ElementTree(last).write(output/(label+"-fullscreen-hint-dismissed.xml"),encoding="utf-8")
                tap(immersive)
                time.sleep(.7)
                continue
            png=adb("exec-out","screencap","-p",binary=True)
            counts=marker_counts(png)
            if sum(counts.values()) > 300:
                if not require_resume or counts[EXPECTED_RESUME_MARKER] > 300:
                    return last
            # Exact diagnostic images showed both first-time reader tutorial
            # overlays darken the page markers while the real page is loaded.
            # The navigation overlay hides on a normal user tap; use the
            # center menu region to avoid turning the page. One tap, then
            # require the same strict unoccluded marker and preserve evidence.
            if (not tutorial_tapped and time.monotonic()-opened_at>3
                    and nodes(last,resources=("reader_layout","viewer_container"))
                    and not nodes(last,resources=("please_wait",))):
                (output/(label+"-before-tutorial-tap.png")).write_bytes(png)
                ET.ElementTree(last).write(output/(label+"-before-tutorial-tap.xml"),encoding="utf-8")
                w,h=png_dimensions(png)
                adb("shell","input","tap",str(w//2),str(h//2))
                tutorial_tapped=True
                time.sleep(1.5)
                continue
        time.sleep(.5)
    if last is not None:
        ET.ElementTree(last).write(output/(label+"-FAILED.xml"),encoding="utf-8")
    (output/(label+"-FAILED.png")).write_bytes(adb("exec-out","screencap","-p",binary=True))
    raise AssertionError(f"{label}: reader did not display the expected synthetic page")


def seek_shelf(root, target, width, output):
    for _ in range(5):
        found=nodes(root,resources=(target,))
        if found:
            return found[0]
        group=nodes(root,resources=("shelf_group",))
        if not group:
            group=nodes(root,resources=("shelf_all","shelf_reading","shelf_unread","shelf_downloaded","shelf_completed"))
        if not group:
            root=await_ui(lambda t:nodes(t,resources=("shelf_group","shelf_reading","shelf_completed")),
                          "smart-shelf-header",output)
            continue
        b=list(map(int,re.findall(r"-?\d+",group[0].get("bounds",""))))
        y=(b[1]+b[3])//2
        x1,x2=int(width*.82),int(width*.20)
        if target=="shelf_all":
            x1,x2=x2,x1
        adb("shell","input","swipe",str(x1),str(y),str(x2),str(y),"350")
        time.sleep(.3)
        root=ui()
    raise AssertionError("Smart shelf chip did not become visible: "+target)


def checked(root, resource):
    return any(n.get("checked")=="true" or n.get("selected")=="true" for n in nodes(root,resources=(resource,)))


def has_resume(root):
    # R2 renders the known total from the real fixture: zero-based page 1,
    # two pages remaining (including current) = displayed Page 2 of 3.
    return (nodes(root,resources=("resume_title",),texts=(TITLE,))
            and nodes(root,resources=("resume_chapter",),texts=("Chapter 02",))
            and nodes(root,resources=("resume_page",),texts=("Page 2 of 3",))
            and any(n.get("clickable")=="true" and n.get("content-desc")=="Resume A Paper Garden, Chapter 02"
                    for n in nodes(root,resources=("resume_button",))))


def resume_action_ready(root):
    # Positive uiautomator bounds can describe a recycler item clipped
    # underneath the system/search toolbar. The full Resume card and
    # action must be inside the Library viewport and below its app bar.
    if not has_resume(root):
        return False
    bars=nodes(root,resources=("app_bar",))
    cards=nodes(root,resources=("resume_card",))
    viewports=nodes(root,resources=("library_layout",))
    if not bars or len(cards)!=1 or len(viewports)!=1:
        return False
    def bounds(n):
        return tuple(map(int,re.findall(r"-?\d+",n.get("bounds",""))))
    toolbar_bottom=max(bounds(n)[3] for n in bars)
    x1,y1,x2,y2=bounds(cards[0])
    va,vb,vc,vd=bounds(viewports[0])
    if not (va<=x1<x2<=vc and max(vb,toolbar_bottom)<=y1<y2<=vd):
        return False
    for rid in ("resume_title","resume_chapter","resume_page","resume_button"):
        items=nodes(root,resources=(rid,))
        if len(items)!=1:
            return False
        a,b,c,d=bounds(items[0])
        if not (x1<=a<c<=x2 and y1<=b<d<=y2 and b>=toolbar_bottom):
            return False
    return True


def candidate_library_journey(output, width, height, density, report):
    # This is deliberately separate from the matched detail journey. The new
    # library Resume button itself must open real Chapter 02 page 02.
    r=reset_visual_library_top(output,"candidate",width,height)
    time.sleep(.7)
    r=ui()
    if not resume_action_ready(r):
        r=reset_visual_library_top(output,"candidate",width,height)
    if not resume_action_ready(r):
        raise AssertionError("Resume card is clipped by the actual app toolbar")
    capture(output,"candidate-library-resume-action",r,width,height,density,report)
    tap(nodes(r,resources=("resume_button",))[0])
    r=loaded_reader_page(output,"library-resume-reader",require_resume=True)
    capture(output,"candidate-library-resume-reader",r,width,height,density,report,read_marker=True)
    report["library_resume_exact_page"]=True
    adb("shell","input","keyevent","4")
    r=await_ui(has_resume,"resume-back-library",output)
    for target in ("shelf_reading","shelf_unread","shelf_completed"):
        tap(seek_shelf(r,target,width,output))
        if target=="shelf_completed":
            # Selection replaces the dataset/header and can reset the row's
            # horizontal scroll. Require actual empty result first, then
            # reveal offscreen Completed again to inspect checked semantics.
            empty=lambda t: nodes(t,resources=("shelf_empty",)) and not nodes(t,resources=("manga_layout",))
            r=await_ui(empty,"completed-empty-content",output)
            for _ in range(3):
                seek_shelf(r,target,width,output)
                r=ui()
                if empty(r) and checked(r,target):
                    break
            else:
                raise AssertionError("Completed shelf was empty but selected chip could not be observed")
        else:
            predicate=lambda t: checked(t,target) and real_grid_title(t) and not nodes(t,resources=("resume_title",))
            r=await_ui(predicate,target,output)
        capture(output,"candidate-"+target,r,width,height,density,report)
    tap(seek_shelf(r,"shelf_all",width,output))
    all_content=lambda t: has_resume(t) and real_grid_title(t) and not nodes(t,resources=("shelf_empty",))
    r=await_ui(all_content,"smart-shelf-reset-content",output)
    for _ in range(3):
        seek_shelf(r,"shelf_all",width,output)
        r=ui()
        if all_content(r) and checked(r,"shelf_all"):
            break
    else:
        raise AssertionError("All shelf restored its content but selected chip could not be observed")
    capture(output,"candidate-shelf-all-reset",r,width,height,density,report)
    report["smart_shelves_actual_ui"]={"reading":True,"unread":True,"completed_empty":True,"reset":True}
    # Search by a true title through the existing search card/menu, then clear.
    entry=nodes(r,resources=("action_search","card_title","search_toolbar"))
    if not entry:
        raise AssertionError("Library search entry absent")
    tap(entry[0])
    r=await_ui(lambda t:nodes(t,resources=("search_src_text",)), "library-search-input", output)
    tap(nodes(r,resources=("search_src_text",))[0])
    adb("shell","input","text","A%sPaper%sGarden")
    r=await_ui(lambda t:real_grid_title(t) and not real_grid_title(t,"Blue Lantern")
               and not nodes(t,resources=("resume_title",)), "library-search-match",output)
    capture(output,"candidate-library-search-match",r,width,height,density,report)
    # Collapsing search with a known UI clear action and back keeps normal
    # shelf/category behavior. Keyboard may consume the first Back.
    clear=nodes(r,resources=("search_close_btn",))
    if clear:
        tap(clear[0])
    for _ in range(2):
        if not nodes(ui(),resources=("search_src_text",)):
            break
        adb("shell","input","keyevent","4")
    launch_library()
    r=await_ui(has_resume,"library-search-reset",output)
    report["library_search_actual_ui"]=True
    return r


def prepare_viewport(phase, width, height, density, font, night):
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "wm", "size", f"{width}x{height}")
    adb("shell", "wm", "density", str(density))
    adb("shell", "settings", "put", "system", "font_scale", str(font))
    adb("shell", "cmd", "uimode", "night", night)
    set_theme("DEFAULT" if phase == "baseline" else "PAPER_INK")
    launch_library()


def actual_manga_card(root, title=TITLE):
    parents={child:parent for parent in root.iter() for child in parent}
    for node in real_grid_title(root,title):
        current=node
        while current is not None:
            if current.get("resource-id","").split("/")[-1]=="manga_layout" and current.get("clickable")=="true":
                return current
            current=parents.get(current)
    return None


def detail_header(root):
    return nodes(root,resources=("manga_header_layout",)) and nodes(root,resources=("title",),texts=(TITLE,))


def baseline_local_error(root):
    return (nodes(root,resources=("manga_frame_layout",))
            and nodes(root,resources=("toolbar_title",),texts=(TITLE,))
            and nodes(root,resources=("snackbar_text",),texts=("Not used",))
            and not detail_header(root))


def baseline_empty_local_detail(root):
    # Observed independently on exact 1.9.9 baseline after transient error
    # disappeared: correct toolbar/frame, empty recycler, and no header.
    # Only recognized after a bounded content wait, never on a loading frame.
    recyclers=nodes(root,resources=("recycler",))
    return (nodes(root,resources=("manga_frame_layout",))
            and nodes(root,resources=("toolbar_title",),texts=(TITLE,))
            and recyclers and all(len(r)==0 for r in recyclers)
            and not nodes(root,resources=("manga_header_layout","manga_cover","start_reading_button","snackbar_text","progress")))


def open_fixture_detail(output, width, height):
    # Do not navigate from a pre-scroll accessibility snapshot. The real
    # baseline evidence showed an offscreen fixture title after the perf loop.
    # Fresh XML + the actual clickable manga_layout is required, not a text
    # hit or the shelf Resume heading. A bounded swipe reveals the first card
    # on compact viewports; returning to the top also undoes retained scroll.
    def detail(root):
        return nodes(root,texts=(TITLE,)) and nodes(root,resources=("manga_frame_layout","manga_header_layout","start_reading_button","manga_cover"))
    for attempt in range(8):
        r=ui()
        card=actual_manga_card(r)
        if card is not None:
            # Tap the actual card, not the text-only child. Keep it clear of
            # the visible play corner to enter details rather than reader.
            tap(card)
            try:
                return await_ui(detail,"detail-card-tap",output,timeout=12)
            except AssertionError:
                r=ui()
                if not nodes(r,resources=("library_layout","library_grid_recycler")):
                    raise
        y1,y2=int(height*.35),int(height*.72)
        # A resume header may occupy the first screen at very large fonts.
        # Reveal the grid with a brief upward swipe near the top, otherwise
        # restore the synthetic first category by scrolling back down.
        if nodes(r,resources=("resume_title","shelf_group")) and not nodes(r,resources=("manga_layout",)):
            y1,y2=y2,y1
        adb("shell","input","swipe",str(width//2),str(y1),str(width//2),str(y2),"450")
        time.sleep(.6)
    return await_ui(detail,"detail",output,timeout=10)


def reader_visible(root):
    return READER in foreground() and nodes(root,resources=("reader_layout","viewer_container"))


def baseline_history_reader(output):
    # Existing user-facing app history shortcut, not an injected Reader
    # intent. The historical row is still an actual UI tap.
    adb("shell","am","start","-W","-a","eu.kanade.tachiyomi.SHOW_RECENTLY_READ","-n",MAIN)
    def row_title(root):
        for node in nodes(root,resources=("recent_manga_layout",)):
            titles=nodes(node,resources=("title",),texts=(TITLE,))
            if titles:
                return titles[0]
        return None
    r=await_ui(lambda t: row_title(t) is not None,"baseline-history-title",output)
    time.sleep(1)
    r=ui()
    action=row_title(r)
    if action is None:
        raise AssertionError("Baseline history title no longer visible")
    ET.ElementTree(r).write(output/"baseline-history-reader-entry.xml",encoding="utf-8")
    (output/"baseline-history-reader-entry.png").write_bytes(adb("exec-out","screencap","-p",binary=True))
    tap(action)
    return loaded_reader_page(output,"baseline-history-reader",require_resume=False)


def baseline_read_from_library(output, width, height):
    # 1.9.9's actual LocalSource composite error was observed and captured
    # on this detail screen. Try its real card Start Reading button, not the
    # unclickable text child. A stable fresh tree avoids transition races.
    adb("shell","input","keyevent","4")
    for attempt in range(2):
        r=await_ui(lambda t: actual_manga_card(t) is not None,"baseline-library-reader-entry",output)
        time.sleep(1.3)
        r=ui()
        card=actual_manga_card(r)
        if card is None:
            continue
        parents=nodes(card,resources=("play_layout",))
        icons=nodes(card,resources=("play_button",),texts=("Start reading",))
        action=next((n for n in parents if n.get("clickable")=="true"),None)
        if action is None or not icons:
            raise AssertionError("Baseline fixture card Start Reading action absent")
        ET.ElementTree(r).write(output/f"baseline-grid-entry-{attempt}.xml",encoding="utf-8")
        (output/f"baseline-grid-entry-{attempt}.png").write_bytes(adb("exec-out","screencap","-p",binary=True))
        tap(icons[0])
        try:
            await_ui(reader_visible,f"baseline-grid-reader-open-{attempt}",output,timeout=10)
            return loaded_reader_page(output,"baseline-grid-reader",require_resume=False), "baseline real grid Start Reading (detail unavailable)"
        except AssertionError:
            # A real reader launch that cannot display the page remains a
            # failure, rather than silently substituting another route.
            if READER in foreground():
                raise
            if not nodes(ui(),resources=("library_layout","library_grid_recycler")):
                raise
    print("OBSERVED baseline grid Start Reading did not open Reader after two actual taps; using actual history row")
    return baseline_history_reader(output), "baseline real History row (detail and grid reader unavailable)"


def reset_visual_library_top(output,phase,width,height):
    # Preserve the real upgrade, but remove retained *scroll position* via
    # ordinary user gestures. After baseline performance the app remembered
    # QA198-category and the Continue Reading header was entirely offscreen.
    def at_top(root):
        if phase=="candidate":
            return resume_action_ready(root)
        return nodes(root,resources=("category_title",),texts=("Visual shelf",)) or real_grid_title(root)
    r=await_ui(lambda t:nodes(t,resources=("library_layout","library_grid_recycler"))
               and nodes(t,resources=("category_title","manga_layout","shelf_group")),"visual-library-loaded",output)
    for _ in range(12):
        if at_top(r):
            return r
        adb("shell","input","swipe",str(width//2),str(int(height*.25)),str(width//2),str(int(height*.77)),"450")
        time.sleep(.5)
        r=ui()
    return await_ui(at_top,"visual-library-first-category",output,timeout=12)


def run_case(output, phase, label, width, height, density, font, night, full):
    output.mkdir(parents=True,exist_ok=True)
    prepare_viewport(phase,width,height,density,font,night)
    report = {"requested_viewport_px": [width,height], "density_dpi":density,
              "font_scale":font,"night_mode":night,
              "theme":"DEFAULT" if phase=="baseline" else "PAPER_INK"}
    r=reset_visual_library_top(output,phase,width,height)
    capture(output,"library",r,width,height,density,report)
    if phase == "candidate" and label == "normal-light":
        r=candidate_library_journey(output,width,height,density,report)
    r=open_fixture_detail(output,width,height)
    report["detail_navigation"]="fresh clickable library manga card"
    # Only the baseline may show the already-observed LocalSource error.
    # An empty/loading header or any other error is not evidence of success.
    baseline_error=False
    detail_status="loaded"
    if phase=="baseline" and baseline_local_error(r):
        baseline_error=True
        detail_status="baseline-local-source-error: Not used"
    elif not detail_header(r):
        try:
            r=await_ui(lambda t: detail_header(t) or (phase=="baseline" and baseline_local_error(t)),
                       "detail-content",output)
            if phase=="baseline" and baseline_local_error(r):
                baseline_error=True
                detail_status="baseline-local-source-error: Not used"
        except AssertionError:
            r=ui()
            if phase!="baseline" or not baseline_empty_local_detail(r):
                raise
            baseline_error=True
            detail_status="baseline-local-source-error: empty detail after bounded wait"
    report["detail_content_status"]=detail_status
    if baseline_error:
        report["baseline_known_defect_evidence"]="Exact same 1.9.9 debug baseline: diagnostic run 52682922030, native artifact 18213182043 captured Not used; persistent empty detail independently observed in run 52683768364, artifact 18212369171."
    capture(output,"manga-detail",r,width,height,density,report)
    if full:
        if baseline_error:
            r,report["reader_entry"]=baseline_read_from_library(output,width,height)
        else:
            report["reader_entry"]="real manga detail Start/Resume"
            # Candidate must actually use its detail CTA, not a grid shortcut.
            for attempt in range(5):
                buttons=[n for n in nodes(r,resources=("start_reading_button",)) if n.get("clickable")=="true"]
                if buttons:
                    tap(buttons[0]); break
                adb("shell","input","swipe",str(width//2),str(int(height*.77)),str(width//2),str(int(height*.35)),"350")
                r=ui()
            else:
                raise AssertionError("Real detail Start/Resume action not visible")
            r=loaded_reader_page(output,"detail-reader",require_resume=(phase=="candidate"))
        capture(output,"reader-canvas",r,width,height,density,report,read_marker=True)
        actual = marker_counts((output/"reader-canvas.png").read_bytes())
        report["resume_fixture_expected_rgb"] = EXPECTED_RESUME_MARKER
        report["resume_fixture_marker_observed"] = actual[EXPECTED_RESUME_MARKER] > 300
        # The resume chapter and page are part of 2.0's acceptance target.
        # The baseline's observation remains an honest comparator; candidate
        # must actually display the resumed page in normal portrait.
        if phase=="candidate" and not report["resume_fixture_marker_observed"]:
            raise AssertionError("Candidate did not display seeded Chapter 02, page 02")
        if not nodes(r,resources=("page_seekbar","left_chapter","right_chapter")):
            actual_w,actual_h=png_dimensions((output/"reader-canvas.png").read_bytes())
            adb("shell","input","tap",str(actual_w//2),str(actual_h//2))
        r=await_ui(lambda root: nodes(root,resources=("page_seekbar","left_chapter","right_chapter")), "reader-controls",output)
        capture(output,"reader-controls",r,width,height,density,report,read_marker=True)
        adb("shell","input","keyevent","4")
        if baseline_error:
            expected_back=("recents_layout","recents_frame_layout") if "History row" in report["reader_entry"] else ("library_layout","library_grid_recycler")
            await_ui(lambda root: nodes(root,resources=expected_back),
                     "baseline-reader-back-to-entry",output)
        else:
            await_ui(detail_header,"reader-back-to-details",output)
    launch_library()
    r=await_ui(lambda root: nodes(root,resources=("library_layout","library_grid_recycler","manga_layout")), "return-library",output)
    if full:
        report["activity_navigation"]=via_nav(r,("nav_recents",),"SHOW_RECENTS")
        r=await_ui(lambda root: nodes(root,resources=("recents_layout","recents_empty_view","recents_frame_layout","download_bottom_sheet")),
                   "activity",output)
        capture(output,"activity",r,width,height,density,report)
    report["browse_navigation"]=via_nav(r,("nav_browse",),"SHOW_BROWSE")
    r=await_ui(lambda root: nodes(root,resources=("browse_layout","browse_frame_layout","source_recycler")),
               "browse",output)
    if phase=="candidate":
        r=await_ui(single_browse_toolbar,"browse-single-direct-more",output)
    report["browse_toolbar"]=browse_toolbar_state(r)
    capture(output,"browse",r,width,height,density,report)
    if full:
        if phase=="candidate":
            r=browse_menu_journey(output,width,height,density,report)
        else:
            launch_library()
            r=open_settings_overflow(output)
            tap(nodes(r,resources=("settings_item",))[0])
            r=await_ui(lambda root:nodes(root,texts=("Search settings",)) or
                       nodes(root,resources=("action_search",)) and nodes(root,texts=("Settings",)),
                       "settings",output)
        capture(output,"settings",r,width,height,density,report)
    (output/"evidence.json").write_text(json.dumps(report,indent=2),encoding="utf-8")


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--phase",choices=("baseline","candidate"),required=True)
    p.add_argument("--output",required=True,type=Path)
    args=p.parse_args()
    ensure_ci()
    try:
        for c in MATRIX:
            run_case(args.output/c[0],args.phase,*c)
        # Dedicated performance run *after* all navigation/captures. The
        # earlier scroll benchmark left the Library at later categories and
        # made real card selection race with the retained scroll position.
        label,width,height,density,font,night,_=MATRIX[0]
        normal=args.output/label
        prepare_viewport(args.phase,width,height,density,font,night)
        reset_visual_library_top(normal,args.phase,width,height)
        report=json.loads((normal/"evidence.json").read_text(encoding="utf-8"))
        report["performance"]=measure_scroll(normal,width,height)
        (normal/"evidence.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
    finally:
        adb("shell","am","force-stop",PACKAGE)
        adb("shell","wm","size","reset")
        adb("shell","wm","density","reset")
        adb("shell","settings","put","system","font_scale","1.0")
        adb("shell","cmd","uimode","night","no")


if __name__=="__main__":
    main()
