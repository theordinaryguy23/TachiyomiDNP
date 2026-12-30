#!/usr/bin/env python3
"""Generate disposable local covers/pages and populate a dedicated visual-QA fixture.
Never runs on personal devices; caller must use the separately guarded CI emulator.
All images are original deterministic geometric test assets, not actual manga art.
"""
import argparse
import json
import math
from pathlib import Path
import sqlite3
import struct
import zlib

BASE = 2_000_000
LIBRARY_FIXTURE_CATEGORY = 1_000_000
CATEGORY = BASE
TIMESTAMP = 1_700_000_000_000
LOCAL = "/sdcard/Tachiyomi/local"
TITLE = "A Paper Garden"
TITLES = (TITLE, "Blue Lantern", "Coast of Quiet Hours", "Drift Island",
          "Evening Archive", "Folded Sky", "Glass Orchard", "Harbor Echo",
          "Ink River", "Jade Window", "Kite Season", "Last Train")
PALETTES = (
    ((39, 73, 85), (217, 171, 104), (238, 231, 210)),
    ((32, 63, 101), (108, 172, 196), (244, 221, 158)),
    ((47, 80, 72), (176, 113, 82), (231, 234, 212)),
    ((94, 52, 72), (211, 128, 105), (238, 211, 180)),
    ((46, 54, 87), (179, 155, 215), (232, 225, 209)),
    ((96, 65, 42), (226, 165, 104), (240, 219, 171)),
)
def page_marker(i):
    return (31 + i * 8, 110 + i * 5, 116 - i * 7)

PAGE_MARKER = page_marker(4)  # Chapter 02, page 02 (zero-based index 4)


def chunk(kind, payload):
    return (struct.pack(">I", len(payload)) + kind + payload
            + struct.pack(">I", zlib.crc32(kind + payload) & 0xffffffff))


def png_bytes(width, height, pixel):
    rows = bytearray()
    for y in range(height):
        rows.append(0)
        for x in range(width):
            rows.extend(pixel(x, y))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 6)) + chunk(b"IEND", b""))


def cover_bytes(i):
    bg, accent, paper = PALETTES[i % len(PALETTES)]
    def pixel(x, y):
        # A repeatable geometric cover: border, circular "moon", horizon, and lines.
        if x < 10 or x > 229 or y < 10 or y > 329:
            return paper
        if (x - (83 + 11 * (i % 6))) ** 2 + (y - 105) ** 2 < 49 ** 2:
            return accent
        if y > 189 + int(25 * math.sin((x + i * 23) / 36.0)):
            return accent
        if 26 < x < 203 and y in range(283, 290):
            return paper
        if 28 < x < 166 and y in range(300, 305):
            return paper
        return bg
    return png_bytes(240, 340, pixel)


def page_bytes(i):
    # High-contrast, original abstract comic panels; marker color proves actual
    # image content loaded in native reader, rather than merely seeing its toolbar.
    marker = page_marker(i)
    def pixel(x, y):
        if x < 24 or x > 575 or y < 24 or y > 875 or 278 < y < 301 or 579 < y < 602:
            return (248, 246, 238)
        panel = 0 if y < 290 else 1 if y < 590 else 2
        if panel == 0:
            if (x - 260 - i * 12) ** 2 + (y - 145) ** 2 < 83 ** 2:
                return (231, 171, 94)
            return marker
        if panel == 1:
            return (42, 42, 49) if (x + y + i * 40) // 36 % 2 else (225, 222, 208)
        if (x - 390) ** 2 + (y - 731) ** 2 < 71 ** 2:
            return marker
        return (194, 170, 132)
    return png_bytes(600, 900, pixel)


def seed(connection, directory):
    directory.mkdir(parents=True, exist_ok=True)
    connection.execute("PRAGMA foreign_keys=ON")
    with connection:
        connection.execute("INSERT INTO categories (_id,name,sort,flags,manga_order) VALUES (?,?,?,?,?)",
                           (CATEGORY, "Visual shelf", 0, 0, ""))
        connection.execute("UPDATE categories SET sort=1 WHERE _id=?", (LIBRARY_FIXTURE_CATEGORY,))
        for i, title in enumerate(TITLES):
            manga_id = BASE + i
            slug = f"QAVISUAL200-{i:02}"
            folder = directory / slug
            folder.mkdir(exist_ok=True)
            (folder / "cover.png").write_bytes(cover_bytes(i))
            (folder / "info.json").write_text(json.dumps({
                "title": title, "author": "QA Studio", "artist": "Fixture Artist",
                "description": "An original offline fixture for visual and accessibility checks.",
                "genre": ["Slice of Life", "Adventure"], "status": 1, "lang": "en"
            }), encoding="utf-8")
            connection.execute("""INSERT INTO mangas
                (_id,source,url,title,author,artist,description,genre,thumbnail_url,
                 status,favorite,initialized,viewer,hideTitle,chapter_flags,date_added)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                (manga_id, 0, slug, title, "QA Studio", "Fixture Artist",
                 "An original offline fixture for visual and accessibility checks.",
                 "Slice of Life, Adventure", f"{LOCAL}/{slug}/cover.png",
                 1, 1, 1, 0, 0, 0, TIMESTAMP + 100 + i))
            # Make nearby existing fixture rows' placeholder covers visible even if
            # the baseline defaults to the previous category. No title/progress/
            # category membership in the strict fixture is changed.
            connection.execute("UPDATE mangas SET thumbnail_url=? WHERE _id=?",
                               (f"{LOCAL}/{slug}/cover.png", LIBRARY_FIXTURE_CATEGORY+i))
            connection.execute("INSERT INTO mangas_categories (_id,manga_id,category_id) VALUES (?,?,?)",
                               (manga_id, manga_id, CATEGORY))
        first_folder = directory / "QAVISUAL200-00"
        for i in range(3):
            chapter_name = f"Chapter {i+1:02}"
            chapter = first_folder / chapter_name
            chapter.mkdir(exist_ok=True)
            for j in range(3):
                (chapter / f"{j+1:02}.png").write_bytes(page_bytes(i * 3 + j))
            connection.execute("""INSERT INTO chapters
                (_id,manga_id,url,name,read,bookmark,last_page_read,pages_left,chapter_number,source_order,date_fetch,date_upload)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""",
                (BASE+i, BASE, f"QAVISUAL200-00/{chapter_name}", chapter_name,
                 int(i == 0), int(i == 1), 1 if i == 1 else 0, 2 if i == 1 else 3,
                 float(i+1), i, TIMESTAMP, TIMESTAMP))
        # Seed genuine partial-reading history for this title only. The existing
        # 5,000-title fixture rows remain unchanged and separately verified.
        connection.execute("INSERT INTO history (history_id,history_chapter_id,history_last_read,history_time_read) VALUES (?,?,?,?)",
                           (BASE+1, BASE+1, TIMESTAMP + 99999, 1000))
    assert connection.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
    assert connection.execute("PRAGMA foreign_key_check").fetchall() == []
    connection.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    connection.execute("PRAGMA journal_mode=DELETE")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    if not args.database.is_file():
        raise SystemExit("Existing seeded DB required")
    with sqlite3.connect(args.database) as db:
        seed(db, args.directory)
    print("Seeded 12 original local QA cover titles and 3 chapters with 9 original abstract PNG pages.")
