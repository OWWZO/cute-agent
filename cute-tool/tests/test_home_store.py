# -*- coding: utf-8 -*-
"""Home 索引/变更日志/副本水位线（home_file/home_change/home_replica）回归。"""
import sqlite3
import tempfile
import unittest
from pathlib import Path

from cute_tool.home import HomeStore


class HomeStoreTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.db_path = Path(self._tmp.name) / ".cute" / "home.db"
        self.store = HomeStore(self.db_path)
        self.addCleanup(self.store.close)

    def test_lazy_read_does_not_create_db(self):
        self.assertEqual(0, self.store.home_version("u1"))
        self.assertIsNone(self.store.get_file("u1", "a.txt"))
        self.assertEqual([], self.store.changes_since("u1", 0))
        self.assertIsNone(self.store.get_replica("u1", "r1"))
        self.assertFalse(self.db_path.exists())

    def test_record_upsert_delete_and_home_version(self):
        first = self.store.record_upsert(
            "u1",
            "workspace/a.txt",
            size=12,
            mtime_ns=100,
            file_hash="hash-a",
            source_session_id="s1",
        )
        self.assertEqual(1, first["seq"])
        self.assertEqual(1, first["version"])
        row = self.store.get_file("u1", "workspace/a.txt")
        self.assertEqual("hash-a", row["hash"])
        self.assertEqual(0, row["deleted"])
        self.assertEqual(1, self.store.home_version("u1"))
        self.assertEqual(0, self.store.home_version("other"))

        second = self.store.record_upsert(
            "u1", "workspace/a.txt", size=13, mtime_ns=200, file_hash="hash-b"
        )
        self.assertEqual(2, second["version"])
        row = self.store.get_file("u1", "workspace/a.txt")
        self.assertEqual("hash-b", row["hash"])
        self.assertEqual(2, row["updated_seq"])

        deleted = self.store.record_delete(
            "u1", "workspace/a.txt", source_session_id="s2"
        )
        self.assertEqual(3, deleted["seq"])
        row = self.store.get_file("u1", "workspace/a.txt")
        self.assertEqual(1, row["deleted"])
        self.assertEqual("hash-b", row["hash"])  # 墓碑保留最后状态供对账
        self.assertEqual(3, self.store.home_version("u1"))

    def test_changes_since_order_and_limit(self):
        self.store.record_upsert("u1", "a.txt", file_hash="1")
        self.store.record_upsert("u2", "b.txt", file_hash="2")
        self.store.record_delete("u1", "a.txt")
        changes = self.store.changes_since("u1", 0)
        self.assertEqual(["upsert", "delete"], [c["op"] for c in changes])
        self.assertEqual([1, 3], [c["seq"] for c in changes])
        self.assertEqual(1, len(self.store.changes_since("u1", 0, limit=1)))
        self.assertEqual([], self.store.changes_since("u1", 3))

    def test_get_files_batch(self):
        self.store.record_upsert("u1", "a.txt", file_hash="1")
        self.store.record_upsert("u1", "b.txt", file_hash="2")
        rows = self.store.get_files("u1", ["a.txt", "missing.txt", "b.txt"])
        self.assertEqual({"a.txt", "b.txt"}, set(rows))

    def test_replica_upsert_preserves_unspecified_fields(self):
        created = self.store.upsert_replica(
            "u1",
            "sandbox-1",
            sandbox_id="sbx-1",
            generation=1,
            last_pushed_seq=5,
            last_pulled_seq=4,
            scope_json="{}",
            state="active",
        )
        self.assertEqual("sbx-1", created["sandbox_id"])
        self.assertEqual(5, created["last_pushed_seq"])

        advanced = self.store.upsert_replica(
            "u1", "sandbox-1", last_pushed_seq=9
        )
        self.assertEqual(9, advanced["last_pushed_seq"])
        self.assertEqual(4, advanced["last_pulled_seq"])  # 未传字段保留
        self.assertEqual("sbx-1", advanced["sandbox_id"])
        self.assertEqual(advanced, self.store.get_replica("u1", "sandbox-1"))
        self.assertEqual(1, len(self.store.list_replicas("u1")))

    def test_schema_tables_and_wal(self):
        self.store.record_upsert("u1", "a.txt", file_hash="1")
        conn = sqlite3.connect(str(self.db_path))
        try:
            tables = {
                row[0]
                for row in conn.execute(
                    "SELECT name FROM sqlite_master WHERE type='table'"
                )
            }
            self.assertTrue(
                {"home_file", "home_change", "home_replica"} <= tables
            )
            mode = conn.execute("PRAGMA journal_mode").fetchone()[0]
            self.assertEqual("wal", mode.lower())
            columns = {
                row[1] for row in conn.execute("PRAGMA table_info(home_file)")
            }
            self.assertEqual(
                {
                    "owner_id",
                    "path",
                    "size",
                    "mtime_ns",
                    "hash",
                    "version",
                    "deleted",
                    "updated_seq",
                },
                columns,
            )
        finally:
            conn.close()


if __name__ == "__main__":
    unittest.main()
