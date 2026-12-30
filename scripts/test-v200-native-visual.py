#!/usr/bin/env python3
"""Host tests for the visual fixture and native PNG evidence parsing."""
import importlib.util
from pathlib import Path
import sqlite3
import struct
import unittest
import tempfile
import xml.etree.ElementTree as ET

def load(name):
    spec=importlib.util.spec_from_file_location(name,Path(__file__).with_name(name+".py"))
    module=importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module
fixture=load("v200-visual-fixture")
native=load("v200-native-visual-smoke")
upgrade=load("upgrade-library-fixture")
base_test=load("test-upgrade-library-fixture")

class VisualTest(unittest.TestCase):
    def test_png_marker_detector(self):
        color=fixture.PAGE_MARKER
        data=fixture.png_bytes(90,60,lambda x,y:color if x<45 else (255,255,255))
        self.assertEqual(native.png_dimensions(data),(90,60))
        count=native.marker_counts(data,[color])
        self.assertEqual(count[color],300)
        self.assertEqual(native.marker_counts(data,[(0,0,0)])[(0,0,0)],0)

    def test_exact_rgb565_markers_are_unique_and_observed(self):
        variants=native.marker_variant_map(native.MARKERS)
        self.assertEqual(native.rgb565_roundtrip(native.MARKERS[4]),(58,130,90))
        self.assertEqual(native.rgb565_roundtrip(native.MARKERS[6]),(74,142,74))
        self.assertEqual(len(set(variants.values())),9)
        for color in native.MARKERS:
            rendered=native.rgb565_roundtrip(color)
            data=fixture.png_bytes(30,30,lambda x,y:rendered)
            counts=native.marker_counts(data)
            self.assertEqual(counts[color],100)
            self.assertEqual(sum(counts.values()),100)
        with self.assertRaises(ValueError):
            native.marker_variant_map([(63,130,88),(58,130,90)])

    def test_repo_actual_rows_exclude_explanatory_help_structure(self):
        policy=load("extension-repo-policy-smoke")
        root=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/cat_layout" bounds="[0,0][96,96]"><node><node resource-id="x:id/help_icon"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/title" text="Explanatory help" bounds="[0,0][96,96]"/></node><node><node resource-id="x:id/reorder"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/title" text="Add repo" bounds="[0,0][96,96]"/></node><node><node resource-id="x:id/reorder"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/title" text="https://example.invalid/qa-extension-repo/index.pb" bounds="[0,0][96,96]"/></node></node></hierarchy>')
        self.assertEqual(policy.repo_row_titles(root),["Add repo",policy.DISPLAY])

    def test_repo_policy_preference_preserves_exact_explicit_set(self):
        policy=load("extension-repo-policy-smoke")
        unset=ET.fromstring('<map><boolean name="other" value="true"/></map>')
        self.assertEqual(policy.preference_repos(unset),[])
        explicit=ET.fromstring('<map><set name="extension_repos"><string>https://example.invalid/qa-extension-repo</string></set></map>')
        self.assertEqual(policy.preference_repos(explicit),[policy.SYNTHETIC])
        with self.assertRaises(AssertionError):
            policy.preference_repos(ET.fromstring('<map><string name="extension_repos">bad</string></map>'))
        with self.assertRaises(AssertionError):
            policy.preference_repos(ET.fromstring('<map><set name="extension_repos"/><set name="extension_repos"/></map>'))

    def test_resume_action_rejects_card_under_actual_app_bar(self):
        root=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/app_bar" bounds="[0,0][720,160]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/resume_card" bounds="[32,0][688,92]"><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/resume_title" text="A Paper Garden" bounds="[152,0][576,15]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/resume_chapter" text="Chapter 02" bounds="[152,15][576,48]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/resume_page" text="Page 2 of 3" bounds="[152,48][576,81]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/resume_button" content-desc="Resume A Paper Garden, Chapter 02" clickable="true" bounds="[592,0][688,66]"/></node></hierarchy>')
        ET.SubElement(root,"node",{"package":native.PACKAGE,"resource-id":"x:id/library_layout","bounds":"[0,0][720,1600]"})
        self.assertTrue(native.has_resume(root))
        self.assertFalse(native.resume_action_ready(root))
        card=root.find("node[@resource-id='x:id/resume_card']")
        card.set("bounds","[32,280][688,460]")
        for node,ranges in zip(card,("[152,290][576,330]","[152,330][576,364]","[152,364][576,402]","[592,306][688,402]")):
            node.set("bounds",ranges)
        self.assertTrue(native.resume_action_ready(root))

    def test_browse_toolbar_rejects_duplicate_and_requires_actual_header(self):
        root=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/toolbar" bounds="[0,0][320,48]"><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/action_filter" clickable="true" bounds="[220,0][260,48]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/action_more" content-desc="More" clickable="true" bounds="[260,0][300,48]"/><node package="eu.kanade.tachiyomi.dnp" content-desc="More options" clickable="true" bounds="[300,0][320,48]"/></node><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/source_health" text="Source Health Center" clickable="true" enabled="true" bounds="[0,80][320,128]"/><node package="eu.kanade.tachiyomi.dnp" content-desc="More options" clickable="true" bounds="[0,200][40,248]"/></hierarchy>')
        self.assertEqual(native.browse_toolbar_state(root),{"direct_more":1,"platform_overflow":1,"filter":1,"source_health_header":1})
        self.assertFalse(native.single_browse_toolbar(root))
        toolbar=root.find("node[@resource-id='x:id/toolbar']")
        toolbar.remove(toolbar.find("node[@content-desc='More options']"))
        self.assertTrue(native.single_browse_toolbar(root))
        toolbar.remove(toolbar.find("node[@resource-id='x:id/action_more']"))
        self.assertFalse(native.single_browse_toolbar(root))
        ET.SubElement(toolbar,"node",{"package":native.PACKAGE,"resource-id":"x:id/action_more","clickable":"true","bounds":"[260,0][300,48]"})
        root.find("node[@resource-id='x:id/source_health']").set("enabled","false")
        self.assertFalse(native.single_browse_toolbar(root))

    def test_generated_page_marker_is_unique(self):
        self.assertEqual(fixture.PAGE_MARKER,native.EXPECTED_RESUME_MARKER)
        self.assertEqual(len(set(native.MARKERS)),9)
        for i in range(9):
            self.assertEqual(fixture.page_marker(i),native.MARKERS[i])

    def test_png_bad_input(self):
        with self.assertRaises(ValueError):
            native.png_dimensions(b"not png")

    def test_semantic_review(self):
        root=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" clickable="true" bounds="[0,0][40,40]" resource-id="one"/><node package="eu.kanade.tachiyomi.dnp" clickable="true" bounds="[0,0][96,96]"><node text="Named child"/></node></hierarchy>')
        report=native.accessibility_summary(root,320)
        self.assertEqual(report["visible_clickable"],2)
        self.assertEqual(len(report["small_bounds_review"]),1)
        self.assertEqual(report["unlabeled_container_review"],["one"])


    def test_grid_title_does_not_match_resume_header(self):
        root=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="eu.kanade.tachiyomi.dnp:id/resume_title" text="A Paper Garden" bounds="[0,0][90,30]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="eu.kanade.tachiyomi.dnp:id/title" text="A Paper Garden" bounds="[1,30][90,60]"/></hierarchy>')
        self.assertEqual(len(native.real_grid_title(root)),1)
        self.assertTrue(native.real_grid_title(root)[0].get("resource-id").endswith("/title"))

    def test_immersive_hint_exact_os_information(self):
        r=ET.fromstring('<hierarchy><node package="android" resource-id="android:id/immersive_cling_title" text="Viewing full screen"/><node package="android" resource-id="android:id/ok" text="Got it" clickable="true" bounds="[0,0][96,96]"/></hierarchy>')
        self.assertTrue(native.immersive_hint_ok(r).get("resource-id")=="android:id/ok")
        r.find("node[@text='Viewing full screen']").set("text","Other confirmation")
        self.assertIsNone(native.immersive_hint_ok(r))

    def test_notification_warning_exact_copy(self):
        r=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/alertTitle" text="Warning" bounds="[0,0][96,96]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/message" text="Allowing notifications is recommended to keep your library and app up to date." bounds="[0,0][96,96]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/button1" text="OK" clickable="true" bounds="[0,0][96,96]"/></hierarchy>')
        self.assertTrue(native.notification_warning_ok(r).get("resource-id").endswith("/button1"))
        r.find("node[@resource-id='x:id/message']").set("text","Delete everything?")
        self.assertIsNone(native.notification_warning_ok(r))

    def test_notification_permission_only_declines_exact_app_prompt(self):
        r=ET.fromstring('<hierarchy><node package="com.google.android.permissioncontroller" resource-id="com.google.android.permissioncontroller:id/permission_message" text="Allow TachiyomiDNP to send you notifications?"/><node package="com.google.android.permissioncontroller" resource-id="com.google.android.permissioncontroller:id/permission_deny_button" clickable="true" bounds="[0,0][96,96]"/></hierarchy>')
        self.assertTrue(native.notification_deny_control(r).get("resource-id").endswith("permission_deny_button"))
        r.find("node[@text]").set("text","Allow TachiyomiDNP to access your photos?")
        self.assertIsNone(native.notification_deny_control(r))

    def test_baseline_error_requires_exact_observed_screen(self):
        r=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/manga_frame_layout" bounds="[0,0][96,96]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/toolbar_title" text="A Paper Garden" bounds="[0,0][96,96]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/snackbar_text" text="Not used" bounds="[0,0][96,96]"/></hierarchy>')
        self.assertTrue(native.baseline_local_error(r))
        self.assertFalse(native.detail_header(r))
        r.find("node[@text='Not used']").set("text","Unexpected error")
        self.assertFalse(native.baseline_local_error(r))
        r.remove(r.find("node[@resource-id='x:id/snackbar_text']"))
        recycler=ET.SubElement(r,"node",{"package":native.PACKAGE,"resource-id":"x:id/recycler","bounds":"[0,0][96,96]"})
        self.assertTrue(native.baseline_empty_local_detail(r))
        ET.SubElement(recycler,"node",{"package":native.PACKAGE,"resource-id":"x:id/chapter","bounds":"[0,0][96,96]"})
        self.assertFalse(native.baseline_empty_local_detail(r))

    def test_actual_card_requires_clickable_manga_parent(self):
        r=ET.fromstring('<hierarchy><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/resume_title" text="A Paper Garden" bounds="[0,0][90,30]"/><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/manga_layout" clickable="true" bounds="[1,30][90,60]"><node package="eu.kanade.tachiyomi.dnp" resource-id="x:id/title" text="A Paper Garden" bounds="[1,30][90,60]"/></node></hierarchy>')
        self.assertTrue(native.actual_manga_card(r).get("resource-id").endswith("/manga_layout"))
        r.find("node[@clickable='true']").set("clickable","false")
        self.assertIsNone(native.actual_manga_card(r))

    def test_resume_requires_known_total_and_accessible_action(self):
        def make(page, description, clickable):
            root=ET.Element("hierarchy")
            for rid,label in (("resume_title","A Paper Garden"),("resume_chapter","Chapter 02"),("resume_page",page),("resume_button","")):
                ET.SubElement(root,"node",{"package":native.PACKAGE,"resource-id":native.PACKAGE+":id/"+rid,"text":label,"bounds":"[0,0][96,96]","clickable":clickable if rid=="resume_button" else "false","content-desc":description if rid=="resume_button" else ""})
            return root
        self.assertTrue(native.has_resume(make("Page 2 of 3","Resume A Paper Garden, Chapter 02","true")))
        self.assertFalse(native.has_resume(make("Saved page 2","Resume A Paper Garden, Chapter 02","true")))
        self.assertFalse(native.has_resume(make("Page 2 of 3","Resume","true")))
        self.assertFalse(native.has_resume(make("Page 2 of 3","Resume A Paper Garden, Chapter 02","false")))

    def test_native_png_filters_rgba(self):
        import zlib
        width,height=30,30
        row=bytearray(fixture.PAGE_MARKER+(255,))*width
        prev=bytearray(len(row))
        raw=bytearray()
        for y in range(height):
            filt=y%5
            raw.append(filt)
            for i,b in enumerate(row):
                a=row[i-4] if i>=4 else 0
                top=prev[i]
                c=prev[i-4] if i>=4 else 0
                pred=0 if filt==0 else a if filt==1 else top if filt==2 else (a+top)//2 if filt==3 else native.paeth(a,top,c)
                raw.append((b-pred)&255)
            prev=row
        png=(b"\x89PNG\r\n\x1a\n"
             +fixture.chunk(b"IHDR",struct.pack(">IIBBBBB",width,height,8,6,0,0,0))
             +fixture.chunk(b"IDAT",zlib.compress(raw))
             +fixture.chunk(b"IEND",b""))
        self.assertEqual(native.marker_counts(png)[fixture.PAGE_MARKER],100)

    def test_visual_seed_preserves_all_upgrade_fixture(self):
        # Host schema mirrors the base fixture and adds the documented
        # manga metadata columns. CI also tests the actual Android DB schema.
        db=sqlite3.connect(":memory:")
        db.executescript(base_test.SCHEMA)
        for name in ("author","artist","description","genre","thumbnail_url"):
            db.execute(f"ALTER TABLE mangas ADD COLUMN {name} TEXT")
        upgrade.seed(db)
        with tempfile.TemporaryDirectory() as tmp:
            fixture.seed(db,Path(tmp))
            self.assertTrue((Path(tmp)/"QAVISUAL200-00"/"Chapter 02"/"02.png").is_file())
            self.assertEqual(db.execute("SELECT COUNT(*) FROM mangas").fetchone()[0],5012)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM chapters").fetchone()[0],23)
            upgrade.verify(db)

if __name__=="__main__":
    unittest.main()
