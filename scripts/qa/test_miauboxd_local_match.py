"""Disposable SQLite test of the exact checked-in SQLDelight lookup statements."""
import pathlib
import re
import sqlite3
import unittest


SQL = (pathlib.Path(__file__).resolve().parents[2] /
       "data/src/main/sqldelight/tachiyomi/data/mangas.sq").read_text(encoding="utf-8")


def statement(name):
    return re.search(r"(?ms)^" + re.escape(name) + r":\s*(.*?);", SQL).group(1)


class LocalMatchTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            create table mangas (_id integer primary key, title text, favorite integer);
            create table manga_sync (manga_id integer, sync_id integer, remote_id integer);
            insert into mangas values (1,'Obra',1),(2,'Obra 2',1),(3,'Obra',0),
                (4,'漫畫',1),(5,'Obra - edição especial',1);
            insert into manga_sync values (1,1,42),(2,2,42),(3,1,42),(4,3,42);
        """)

    def title(self, value):
        return [row[0] for row in self.db.execute(
            statement("findUniqueMiauboxdFavoriteByTitle"), {"query": value})]

    def catalog(self, tracker, remote):
        return [row[0] for row in self.db.execute(
            statement("findUniqueMiauboxdFavoriteByCatalogId"),
            {"trackerId": tracker, "remoteId": remote})]

    def test_title_exact_favorite_only_and_duplicate(self):
        self.assertEqual(self.title(" obra "), [1])
        self.assertEqual(self.title("obr"), [])
        self.assertEqual(self.title("Obra 2"), [2])
        self.assertEqual(self.title("漫畫"), [4])
        self.db.execute("insert into mangas values (6,'OBRA',1)")
        self.assertEqual(self.title("obra"), [1, 6])
        self.db.execute("insert into mangas values (7,'Obra',1)")
        self.assertEqual(len(self.title("obra")), 2)

    def test_qualified_id_keeps_namespaces_and_duplicate_editions(self):
        self.assertEqual(self.catalog(1, 42), [1])
        self.assertEqual(self.catalog(2, 42), [2])
        self.assertEqual(self.catalog(3, 42), [4])
        self.assertEqual(self.catalog(1, 99), [])
        self.db.execute("insert into manga_sync values (5,1,42)")
        self.assertEqual(self.catalog(1, 42), [1, 5])
        self.db.execute("insert into manga_sync values (5,1,43)")
        self.assertEqual(self.catalog(1, 42), [])


if __name__ == "__main__":
    unittest.main()
