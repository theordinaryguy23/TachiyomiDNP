#!/usr/bin/env python3
"""Exercise fixture verification on an emulated schema, including corrupted fixture state."""
import importlib.util
import sqlite3
import unittest
from pathlib import Path

module_path = Path(__file__).with_name("upgrade-library-fixture.py")
spec = importlib.util.spec_from_file_location("fixture", module_path)
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)
SCHEMA = """
CREATE TABLE mangas(_id INTEGER PRIMARY KEY,source INTEGER NOT NULL,url TEXT NOT NULL,
 title TEXT NOT NULL,status INTEGER NOT NULL,favorite INTEGER NOT NULL,initialized INTEGER NOT NULL,
 viewer INTEGER NOT NULL,hideTitle INTEGER NOT NULL,chapter_flags INTEGER NOT NULL,date_added LONG);
CREATE TABLE categories(_id INTEGER PRIMARY KEY,name TEXT NOT NULL,sort INTEGER NOT NULL,flags INTEGER NOT NULL,manga_order TEXT NOT NULL);
CREATE TABLE mangas_categories(_id INTEGER PRIMARY KEY,manga_id INTEGER REFERENCES mangas(_id),category_id INTEGER REFERENCES categories(_id));
CREATE TABLE chapters(_id INTEGER PRIMARY KEY,manga_id INTEGER REFERENCES mangas(_id),url TEXT NOT NULL,name TEXT NOT NULL,
 read BOOLEAN,bookmark BOOLEAN,last_page_read INT,pages_left INT,chapter_number FLOAT,source_order INTEGER,date_fetch LONG,date_upload LONG);
CREATE TABLE history(history_id INTEGER PRIMARY KEY,history_chapter_id INTEGER UNIQUE REFERENCES chapters(_id),
 history_last_read LONG,history_time_read LONG);
"""

class LibraryFixtureTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.executescript(SCHEMA)
        fixture.seed(self.db)

    def tearDown(self):
        self.db.close()

    def test_fixture_round_trip(self):
        fixture.verify(self.db)

    def test_missing_manga_rejected(self):
        self.db.execute("DELETE FROM mangas_categories WHERE manga_id=?", (fixture.FIRST+1,))
        self.db.execute("DELETE FROM mangas WHERE _id=?", (fixture.FIRST+1,))
        with self.assertRaises(AssertionError):
            fixture.verify(self.db)

    def test_bookmark_progress_regression_rejected(self):
        self.db.execute("UPDATE chapters SET last_page_read=999 WHERE _id=?", (fixture.FIRST,))
        with self.assertRaises(AssertionError):
            fixture.verify(self.db)

    def test_history_regression_rejected(self):
        self.db.execute("DELETE FROM history WHERE history_chapter_id=?", (fixture.FIRST,))
        with self.assertRaises(AssertionError):
            fixture.verify(self.db)

if __name__ == "__main__":
    unittest.main()
