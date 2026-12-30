#!/usr/bin/env python3
"""Validate matched native evidence manifests and create an unedited image pair viewer."""
import argparse
import html
import json
from pathlib import Path

FULL = ("library","manga-detail","reader-canvas","reader-controls","activity","browse","settings")
REDUCED = ("library","manga-detail","browse")
MATRIX = {"normal-light":FULL, "normal-dark":FULL,
          "compact-large-text":REDUCED, "expanded-light":REDUCED}


def compare(root):
    summary = {"pairs":[], "performance":{}, "review_flags":[]}
    sections = []
    for case, screens in MATRIX.items():
        manifests = [json.loads((root/phase/case/"evidence.json").read_text(encoding="utf-8"))
                     for phase in ("baseline","candidate")]
        for field in ("requested_viewport_px","density_dpi","font_scale","night_mode"):
            assert manifests[0][field] == manifests[1][field], f"unmatched {case} {field}"
        assert manifests[1]["detail_content_status"]=="loaded", f"Candidate detail failed in {case}"
        base_status=manifests[0]["detail_content_status"]
        assert base_status in ("loaded","baseline-local-source-error: Not used","baseline-local-source-error: empty detail after bounded wait")
        if base_status!="loaded":
            assert manifests[0]["baseline_known_defect_evidence"]
        summary.setdefault("detail_content",{})[case]={"baseline":base_status,"candidate":"loaded"}
        wanted_browse={"direct_more":1,"platform_overflow":0,"filter":1,"source_health_header":1}
        assert manifests[1]["browse_toolbar"]==wanted_browse, f"Duplicate/missing Browse toolbar actions in {case}"
        summary.setdefault("browse_toolbar",{})[case]={"baseline":manifests[0]["browse_toolbar"],
                                                       "candidate":manifests[1]["browse_toolbar"]}
        sections.append(f"<h2>{html.escape(case)}</h2>")
        for screen in screens:
            for phase in ("baseline","candidate"):
                assert (root/phase/case/(screen+".png")).stat().st_size > 1500, f"Missing real screenshot {phase}/{case}/{screen}"
                assert (root/phase/case/(screen+".xml")).stat().st_size > 100, f"Missing semantic XML {phase}/{case}/{screen}"
            a,b=(manifest[screen] for manifest in manifests)
            assert a["pixels"] == b["pixels"], f"Native screen sizes differ: {case}/{screen}"
            summary["pairs"].append({"case":case,"screen":screen,"actual_px":a["pixels"],
                "baseline_sha256":a["png_sha256"],"candidate_sha256":b["png_sha256"],
                "baseline_accessibility":a["accessibility"],"candidate_accessibility":b["accessibility"]})
            base_label="baseline (known LocalSource error)" if screen=="manga-detail" and base_status!="loaded" else "baseline"
            if screen.startswith("reader-") and not manifests[0].get("resume_fixture_marker_observed"):
                base_label="baseline (different chapter/page; UI comparison only)"
            label={"baseline":base_label, "candidate":"candidate"}
            links=[f'<figure><figcaption>{label[p]}</figcaption><img src="{p}/{case}/{screen}.png" loading="lazy"></figure>'
                   for p in ("baseline","candidate")]
            sections.append(f"<h3>{html.escape(screen)}</h3><section>{''.join(links)}</section>")
        if case in ("normal-light","normal-dark"):
            assert manifests[1]["browse_health_header_opened"], f"Source Health header not verified in {case}"
            assert manifests[1]["browse_global_more_settings_opened"], f"Browse global More→Settings not verified in {case}"
            for screen in ("candidate-browse-source-health","candidate-browse-global-more"):
                assert (root/"candidate"/case/(screen+".png")).stat().st_size>1500
                assert (root/"candidate"/case/(screen+".xml")).stat().st_size>100
                sections.append(f'<h3>{html.escape(screen)}</h3><figure><img src="candidate/{case}/{screen}.png" loading="lazy"></figure>')
            summary["browse_toolbar"][case]["header_opened"]=True
            summary["browse_toolbar"][case]["global_more_settings_opened"]=True
            assert manifests[1]["reader_entry"]=="real manga detail Start/Resume"
            summary.setdefault("reader_entry",{})[case]=[m["reader_entry"] for m in manifests]
            assert manifests[1]["resume_fixture_marker_observed"], "Candidate did not prove seeded resume page"
            summary.setdefault("resume",{})[case]={"baseline":manifests[0]["resume_fixture_marker_observed"],
                                                   "candidate":manifests[1]["resume_fixture_marker_observed"],
                                                   "reader_content_matched":manifests[0]["resume_fixture_marker_observed"],
                                                   "note":"Different chapter/page, UI-only comparison" if not manifests[0]["resume_fixture_marker_observed"] else "Matched expected synthetic page"}
        if case=="normal-light":
            a,b=[m["performance"] for m in manifests]
            summary["performance"]={"baseline":a,"candidate":b}
            metrics=[("median_launch_ms",1.35,150),("frame_p95_ms",1.30,5),("pss_kib",1.25,32768)]
            for key, ratio, absolute in metrics:
                if b[key]>a[key]*ratio and b[key]-a[key]>absolute:
                    summary["review_flags"].append(f"{key}: baseline {a[key]}, candidate {b[key]}; repeat benchmark and review")
            if b["jank_pct"] > a["jank_pct"] + 10:
                summary["review_flags"].append(f"jank percentage: {a['jank_pct']} -> {b['jank_pct']}; repeat benchmark and review")
    assert len(summary["pairs"])==20
    candidate_light=json.loads((root/"candidate"/"normal-light"/"evidence.json").read_text(encoding="utf-8"))
    assert candidate_light["library_resume_exact_page"], "Missing real Library Continue Reading proof"
    assert candidate_light["library_search_actual_ui"], "Missing actual Library search proof"
    assert all(candidate_light["smart_shelves_actual_ui"].values()), "Missing Smart Shelf route proof"
    summary["new_library_journey"]={
        "resume_exact_page":candidate_light["library_resume_exact_page"],
        "search":candidate_light["library_search_actual_ui"],
        "shelves":candidate_light["smart_shelves_actual_ui"],
    }
    sections.append("<h2>New library controls (candidate-only QA)</h2>")
    for screen in ("candidate-library-resume-action","candidate-library-resume-reader",
                   "candidate-shelf_reading","candidate-shelf_unread","candidate-shelf_completed",
                   "candidate-shelf-all-reset","candidate-library-search-match"):
        assert (root/"candidate"/"normal-light"/(screen+".png")).stat().st_size>1500
        assert (root/"candidate"/"normal-light"/(screen+".xml")).stat().st_size>100
        sections.append(f'<h3>{html.escape(screen)}</h3><figure><img src="candidate/normal-light/{screen}.png" loading="lazy"></figure>')
    (root/"comparison.json").write_text(json.dumps(summary,indent=2),encoding="utf-8")
    (root/"compare.html").write_text("""<!doctype html><meta charset="utf-8">
<title>TachiyomiDNP native Android screenshot review</title>
<style>body{font:15px system-ui;margin:24px;background:#f7f5f0;color:#202124}section{display:flex;gap:24px;align-items:flex-start}figure{margin:0;width:min(48%,700px)}img{width:100%;height:auto;border:1px solid #b2b8c2}figcaption{margin:8px 0}h3{text-transform:capitalize}</style>
<h1>Native baseline / candidate screenshot pairs</h1><p>Android 35 CI emulator. Same synthetic data, viewport and theme mode; images unedited. When v1.9.9's known LocalSource detail error is reproduced, the baseline reader uses an actual Library Start Reading action or, when that action does not open the reader, an actual History row. The candidate must load details and its actual CTA. PAPER_INK compared with previous DEFAULT theme. No claim of real-phone speed or comprehensive accessibility certification.</p>
<p>See comparison.json for exact dimensions, hashes, semantic review and raw same-run performance checks.</p>"""
    + "".join(sections),encoding="utf-8")
    print("PASS:", len(summary["pairs"]), "matched native screenshot pairs")
    print("Performance comparison:",json.dumps(summary["performance"]))
    print("Performance review flags:",json.dumps(summary["review_flags"]))
    # Do not disguise noisy emulator figures as a hardware SLA. The raw files
    # and flags must be evaluated during candidate QA; a repeatable degradation
    # is a release blocker, not an automatic claim of zero regressions.
    return summary


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("directory", type=Path)
    compare(p.parse_args().directory)
