#!/usr/bin/env python3
"""Seed/verify deterministic offline disposable database fixture on a debug emulator."""
import argparse
import sqlite3

FIRST = 1_000_000
TITLE_COUNT = 5000
CHAPTER_COUNT = 20
CATEGORY = FIRST
PREFIX = "QA198-"
TIMESTAMP = 1_700_000_000_000


def seed(db):
    db.execute("PRAGMA foreign_keys=ON")
    with db:
        db.execute("INSERT INTO categories (_id,name,sort,flags,manga_order) VALUES (?,?,?,?,?)",
                   (CATEGORY, PREFIX + "category", 0, 0, ""))
        db.executemany(
            """INSERT INTO mangas
            (_id,source,url,title,status,favorite,initialized,viewer,hideTitle,chapter_flags,date_added)
            VALUES (?,?,?,?,?,?,?,?,?,?,?)""",
            [(FIRST + i, 0, PREFIX + f"manga-{i}", PREFIX + f"Title {i:04}", 0, 1, 1, 0, 0, 0, TIMESTAMP)
             for i in range(TITLE_COUNT)],
        )
        db.executemany("INSERT INTO mangas_categories (_id,manga_id,category_id) VALUES (?,?,?)",
                       [(FIRST + i, FIRST + i, CATEGORY) for i in range(TITLE_COUNT)])
        db.executemany(
            """INSERT INTO chapters (_id,manga_id,url,name,read,bookmark,last_page_read,pages_left,
            chapter_number,source_order,date_fetch,date_upload) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""",
            [(FIRST + i, FIRST, PREFIX + f"ch-{i}", f"Chapter {i+1}", int(i < 10), int(i % 2 == 0),
              i, CHAPTER_COUNT - i, float(i + 1), i, TIMESTAMP, TIMESTAMP)
             for i in range(CHAPTER_COUNT)])
        db.executemany("INSERT INTO history (history_id,history_chapter_id,history_last_read,history_time_read) VALUES (?,?,?,?)",
                       [(FIRST+i, FIRST+i, TIMESTAMP+i, 1000+i) for i in range(CHAPTER_COUNT)])
    db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    db.execute("PRAGMA journal_mode=DELETE")


def require(actual, expected, name):
    if actual != expected:
        raise AssertionError(f"{name}: unexpected fixture data (expected {len(expected)} rows, got {len(actual)})")


def verify(db):
    require(db.execute("PRAGMA integrity_check").fetchall(), [("ok",)], "integrity")
    require(db.execute("PRAGMA foreign_key_check").fetchall(), [], "foreign keys")
    require(db.execute("SELECT _id,title,favorite FROM mangas WHERE url LIKE ? ORDER BY _id",
                       (PREFIX+"manga-%",)).fetchall(),
            [(FIRST+i, PREFIX+f"Title {i:04}", 1) for i in range(TITLE_COUNT)], "manga")
    require(db.execute("SELECT _id,name FROM categories WHERE _id=?", (CATEGORY,)).fetchall(),
            [(CATEGORY, PREFIX+"category")], "category")
    require(db.execute("SELECT manga_id,category_id FROM mangas_categories WHERE category_id=? ORDER BY manga_id",
                       (CATEGORY,)).fetchall(), [(FIRST+i,CATEGORY) for i in range(TITLE_COUNT)], "category membership")
    require(db.execute("""SELECT _id,read,bookmark,last_page_read,pages_left FROM chapters
                         WHERE manga_id=? ORDER BY _id""", (FIRST,)).fetchall(),
            [(FIRST+i,int(i<10),int(i%2==0),i,CHAPTER_COUNT-i) for i in range(CHAPTER_COUNT)], "chapters")
    require(db.execute("""SELECT history_chapter_id,history_last_read,history_time_read
                         FROM history WHERE history_chapter_id BETWEEN ? AND ? ORDER BY history_chapter_id""",
                       (FIRST,FIRST+CHAPTER_COUNT-1)).fetchall(),
            [(FIRST+i,TIMESTAMP+i,1000+i) for i in range(CHAPTER_COUNT)], "history")
    print(f"PASS: {TITLE_COUNT} library and category rows, {CHAPTER_COUNT} chapter progress/bookmarks/history rows, integrity and foreign keys")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("seed", "verify"))
    parser.add_argument("database")
    args = parser.parse_args()
    with sqlite3.connect(args.database) as conn:
        if args.action == "seed":
            seed(conn)
        verify(conn)
