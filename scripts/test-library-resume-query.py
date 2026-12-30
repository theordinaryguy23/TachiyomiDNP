#!/usr/bin/env python3
"""Check the native Resume candidate query against the legacy 50-title semantics."""
import random
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/eu/kanade/tachiyomi"
SCHEMA = """
CREATE TABLE mangas(_id INTEGER PRIMARY KEY, favorite INTEGER NOT NULL, title TEXT NOT NULL, url TEXT);
CREATE TABLE chapters(_id INTEGER PRIMARY KEY, manga_id INTEGER NOT NULL, read INTEGER NOT NULL, url TEXT);
CREATE TABLE history(history_id INTEGER PRIMARY KEY, history_chapter_id INTEGER UNIQUE NOT NULL, history_last_read LONG);
CREATE INDEX chapters_manga_id_index ON chapters(manga_id);
CREATE INDEX history_history_chapter_id_index ON history(history_chapter_id);
"""

def constants(table):
    text = (SOURCE / "data/database/tables" / (table + ".kt")).read_text()
    values = {}
    for name, value in re.findall(r'const val (\w+) = "([^"]*)"', text):
        values[name] = re.sub(r'\$\{(\w+)\}', lambda m: values[m[1]], value)
    return values

def query():
    text = (SOURCE / "ui/library/LibraryResumeCandidateQuery.kt").read_text()
    sql = re.search(r'get\(\) = """(.*?)"""\.trimIndent\(\)', text, re.S)[1]
    names = {name: constants(name) for name in ("MangaTable", "ChapterTable", "HistoryTable")}
    return re.sub(r'\$\{(\w+)\.(\w+)\}', lambda m: names[m[1]][m[2]], sql)

# The legacy SQL shape: all recent titles are grouped by last read; only afterward
# does the app filter favorites/unfinished rows while mapping all Manga/Chapter/History objects.
LEGACY = """
SELECT m._id, c._id, m.favorite, c.read, h.history_last_read
FROM mangas m JOIN chapters c ON m._id = c.manga_id
JOIN history h ON c._id = h.history_chapter_id
JOIN (
    SELECT chapters.manga_id, chapters._id AS history_chapter_id, MAX(history.history_last_read) AS last_read
    FROM chapters JOIN history ON chapters._id = history.history_chapter_id
    GROUP BY chapters.manga_id
) AS max_last_read ON c.manga_id = max_last_read.manga_id
  AND max_last_read.history_chapter_id = h.history_chapter_id AND max_last_read.last_read > 0
  AND lower(m.title) LIKE '%%'
ORDER BY max_last_read.last_read DESC LIMIT 50
"""

class ResumeQueryTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.executescript(SCHEMA)

    def tearDown(self):
        self.db.close()

    def manga(self, mid, favorite=1):
        self.db.execute("INSERT INTO mangas VALUES(?,?,?,?)", (mid, favorite, "Series", "same-url"))

    def chapter(self, mid, cid, read, last_read):
        self.db.execute("INSERT INTO chapters VALUES(?,?,?,?)", (cid, mid, read, "same-url"))
        self.db.execute("INSERT INTO history VALUES(?,?,?)", (cid, cid, last_read))

    def compare(self):
        old_rows = list(self.db.execute(LEGACY))
        expected = [(mid, cid) for mid, cid, favorite, read, time in old_rows if favorite and not read and time > 0]
        actual = list(self.db.execute(query()))
        self.assertEqual(expected, actual)
        return actual

    def test_latest_completed_does_not_resurface_old_unfinished(self):
        self.manga(1)
        self.chapter(1, 11, 0, 100)
        self.chapter(1, 12, 1, 200)
        self.manga(2)
        self.chapter(2, 21, 0, 150)
        self.assertEqual([(2, 21)], self.compare())

    def test_nonfavorite_and_completed_still_count_toward_cap(self):
        for mid in range(1, 52):
            self.manga(mid, favorite=int(mid % 2 == 0))
            self.chapter(mid, mid, int(mid % 2 == 0), 1000 - mid)
        self.db.execute("UPDATE mangas SET favorite=1 WHERE _id=51")
        self.assertEqual([], self.compare())

    def test_null_zero_and_orphan_history_excluded(self):
        self.manga(1)
        self.chapter(1, 11, 0, None)
        self.chapter(1, 12, 0, 0)
        self.manga(2)
        self.chapter(2, 21, 0, 50)
        self.db.execute("INSERT INTO history VALUES(999,999,900)")
        self.chapter(12345, 55, 0, 999)
        self.assertEqual([(2, 21)], self.compare())

    def test_randomized_unique_timestamps_match_legacy(self):
        rng = random.Random(229)
        stamp = 10
        for mid in range(1, 151):
            self.manga(mid, favorite=rng.randrange(2))
            for chapter in range(rng.randint(1, 5)):
                stamp += 1
                self.chapter(mid, mid * 10 + chapter, rng.randrange(2), stamp)
        actual = self.compare()
        self.assertGreater(len(actual), 0)

    def test_tied_timestamp_returns_valid_exact_chapter(self):
        self.manga(1)
        self.chapter(1, 11, 0, 100)
        self.chapter(1, 12, 0, 100)
        actual = self.compare()
        self.assertIn(actual, ([(1,11)], [(1,12)]))

if __name__ == "__main__":
    unittest.main()
