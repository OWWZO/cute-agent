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
        self.assertIsNone(self.store.min_change_seq("u1"))
        self.assertEqual([], self.store.list_files("u1"))
        self.assertEqual([], self.store.list_pending("u1"))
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
                {
                    "home_file",
                    "home_change",
                    "home_replica",
                    "home_sync_pending",
                }
                <= tables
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

    def test_changes_upto_bound_and_min_seq(self):
        self.store.record_upsert("u1", "a.txt", file_hash="1")
        self.store.record_upsert("u1", "b.txt", file_hash="2")
        self.store.record_upsert("u1", "c.txt", file_hash="3")
        self.assertEqual(1, self.store.min_change_seq("u1"))
        self.assertIsNone(self.store.min_change_seq("other"))
        bounded = self.store.changes_since("u1", 0, upto_seq=2)
        self.assertEqual([1, 2], [c["seq"] for c in bounded])
        between = self.store.changes_between("u1", 1, 3)
        self.assertEqual([2, 3], [c["seq"] for c in between])
        self.assertEqual([], self.store.changes_between("u1", 3, 3))

    def test_bulk_index_does_not_write_change(self):
        self.store.record_upsert("u1", "a.txt", size=1, file_hash="h1")
        version_before = self.store.home_version("u1")
        count = self.store.bulk_index(
            "u1",
            [
                {"path": "b.txt", "size": 2, "mtime_ns": 20, "hash": "h2"},
                {"path": "a.txt", "size": 9, "hash": "h9"},
                {"path": "gone.txt", "deleted": True},
            ],
        )
        self.assertEqual(3, count)
        self.assertEqual(version_before, self.store.home_version("u1"))
        self.assertEqual(1, len(self.store.changes_since("u1", 0)))
        row = self.store.get_file("u1", "a.txt")
        self.assertEqual("h9", row["hash"])
        self.assertEqual(1, row["version"])  # 索引刷新不冒充写入
        self.assertEqual(0, self.store.get_file("u1", "b.txt")["version"])
        self.assertEqual(1, self.store.get_file("u1", "gone.txt")["deleted"])
        self.assertEqual(0, self.store.bulk_index("u1", []))

    def test_list_files_prefix_pagination_and_deleted(self):
        self.store.record_upserts(
            "u1",
            [
                {"path": "workspace/a.txt"},
                {"path": "workspace/sub/b.txt"},
                {"path": "workspace2/c.txt"},
                {"path": "top.txt"},
            ],
        )
        self.store.record_delete("u1", "workspace/sub/b.txt")
        self.assertEqual(
            ["top.txt", "workspace/a.txt", "workspace2/c.txt"],
            [row["path"] for row in self.store.list_files("u1")],
        )
        self.assertEqual(
            ["workspace/a.txt"],
            [
                row["path"]
                for row in self.store.list_files("u1", prefix="workspace")
            ],
        )
        self.assertEqual(
            ["workspace/a.txt", "workspace/sub/b.txt"],
            [
                row["path"]
                for row in self.store.list_files(
                    "u1", prefix="workspace", include_deleted=True
                )
            ],
        )
        page1 = self.store.list_files("u1", limit=2)
        page2 = self.store.list_files(
            "u1", after_path=page1[-1]["path"], limit=2
        )
        self.assertEqual(
            ["top.txt", "workspace/a.txt", "workspace2/c.txt"],
            [row["path"] for row in page1 + page2],
        )

    def test_batch_record_single_transaction_rollback(self):
        results = self.store.record_upserts(
            "u1",
            [
                {"path": "a.txt", "size": 1, "hash": "h1"},
                {"path": "b.txt", "file_hash": "h2",
                 "source_session_id": "s-batch"},
            ],
            source_session_id="s-default",
        )
        self.assertEqual([1, 2], [r["seq"] for r in results])
        changes = self.store.changes_since("u1", 0)
        self.assertEqual(
            ["s-default", "s-batch"],
            [c["source_session_id"] for c in changes],
        )
        deleted = self.store.record_deletes(
            "u1", ["a.txt", {"path": "b.txt"}]
        )
        self.assertEqual([3, 4], [r["seq"] for r in deleted])
        self.assertEqual([], self.store.list_files("u1"))
        # 任一条非法整批回滚，不留半批账。
        with self.assertRaises(ValueError):
            self.store.record_upserts(
                "u1", [{"path": "ok.txt"}, {"path": ""}]
            )
        self.assertIsNone(self.store.get_file("u1", "ok.txt"))
        self.assertEqual(4, self.store.home_version("u1"))
        self.assertEqual([], self.store.record_upserts("u1", []))
        self.assertEqual([], self.store.record_deletes("u1", []))

    def test_replica_watermark_never_regresses(self):
        created = self.store.upsert_replica(
            "u1",
            "sandbox-1",
            last_pushed_seq=10,
            last_pulled_seq=8,
            remote_cursor=7,
            baseline_state="established",
        )
        self.assertEqual(7, created["remote_cursor"])
        self.assertEqual("established", created["baseline_state"])
        regressed = self.store.upsert_replica(
            "u1",
            "sandbox-1",
            last_pushed_seq=3,
            last_pulled_seq=1,
            remote_cursor=2,
        )
        self.assertEqual(10, regressed["last_pushed_seq"])
        self.assertEqual(8, regressed["last_pulled_seq"])
        self.assertEqual(7, regressed["remote_cursor"])
        self.assertEqual("established", regressed["baseline_state"])
        advanced = self.store.upsert_replica(
            "u1", "sandbox-1", last_pushed_seq=12, baseline_state="stale"
        )
        self.assertEqual(12, advanced["last_pushed_seq"])
        self.assertEqual("stale", advanced["baseline_state"])

    def test_pending_record_list_clear(self):
        first = self.store.record_pending(
            "u1", "sandbox-1", "a.txt", seq=5
        )
        self.assertEqual(0, first["attempts"])
        again = self.store.record_pending("u1", "sandbox-1", "a.txt")
        self.assertEqual(1, again["attempts"])
        self.assertEqual(5, again["seq"])  # 未传 seq 保留
        self.assertEqual(
            2,
            self.store.record_pendings(
                "u1",
                "sandbox-1",
                [
                    {"path": "b.txt", "op": "delete", "seq": 6},
                    {"path": "c.txt"},
                ],
            ),
        )
        self.store.record_pending("u1", "sandbox-2", "a.txt")
        self.assertEqual(
            ["a.txt", "b.txt", "c.txt"],
            [
                row["path"]
                for row in self.store.list_pending("u1", "sandbox-1")
            ],
        )
        self.assertEqual(4, len(self.store.list_pending("u1")))
        with self.assertRaises(ValueError):
            self.store.record_pending("u1", "sandbox-1", "x.txt", op="move")
        # 空列表不清任何行；传路径只清这些；不传清该副本全部。
        self.assertEqual(0, self.store.clear_pending("u1", "sandbox-1", []))
        self.assertEqual(
            1, self.store.clear_pending("u1", "sandbox-1", ["a.txt"])
        )
        self.assertEqual(2, self.store.clear_pending("u1", "sandbox-1"))
        self.assertEqual([], self.store.list_pending("u1", "sandbox-1"))
        self.assertEqual(1, len(self.store.list_pending("u1", "sandbox-2")))

    def test_delete_replica_clears_pending(self):
        self.store.upsert_replica("u1", "sandbox-1", last_pushed_seq=9)
        self.store.record_pending("u1", "sandbox-1", "a.txt")
        self.assertTrue(self.store.delete_replica("u1", "sandbox-1"))
        self.assertIsNone(self.store.get_replica("u1", "sandbox-1"))
        self.assertEqual([], self.store.list_pending("u1"))
        self.assertFalse(self.store.delete_replica("u1", "sandbox-1"))
        # 重建后水位线从零开始（MAX 守卫的清零入口）。
        recreated = self.store.upsert_replica(
            "u1", "sandbox-1", last_pushed_seq=2
        )
        self.assertEqual(2, recreated["last_pushed_seq"])

    def test_prune_changes_keeps_latest_and_version(self):
        for name in ("a.txt", "b.txt", "c.txt"):
            self.store.record_upsert("u1", name, file_hash=name)
        self.store.record_upsert("u2", "other.txt", file_hash="o")
        self.assertEqual(2, self.store.prune_changes("u1", upto_seq=2))
        self.assertEqual(3, self.store.min_change_seq("u1"))
        self.assertEqual(3, self.store.home_version("u1"))
        # 裁到最新一条也不删它，home_version 不回退。
        self.assertEqual(0, self.store.prune_changes("u1", upto_seq=999))
        self.assertEqual(3, self.store.home_version("u1"))
        self.assertEqual(1, len(self.store.changes_since("u1", 0)))
        self.assertEqual(1, len(self.store.changes_since("u2", 0)))

    def test_old_replica_schema_migrates_new_columns(self):
        old_path = Path(self._tmp.name) / "old-home.db"
        conn = sqlite3.connect(str(old_path))
        try:
            conn.executescript(
                "CREATE TABLE home_replica ("
                "owner_id TEXT NOT NULL, replica_id TEXT NOT NULL, "
                "sandbox_id TEXT, generation INTEGER, "
                "last_pushed_seq INTEGER NOT NULL DEFAULT 0, "
                "last_pulled_seq INTEGER NOT NULL DEFAULT 0, "
                "scope_json TEXT, state TEXT, "
                "PRIMARY KEY (owner_id, replica_id));"
                "INSERT INTO home_replica VALUES "
                "('u1', 'sandbox-old', 'sbx-old', 1, 5, 4, NULL, 'active');"
            )
            conn.commit()
        finally:
            conn.close()
        migrated = HomeStore(old_path)
        self.addCleanup(migrated.close)
        row = migrated.get_replica("u1", "sandbox-old")
        self.assertEqual(5, row["last_pushed_seq"])
        self.assertEqual(0, row["remote_cursor"])
        self.assertIsNone(row["baseline_state"])
        updated = migrated.upsert_replica(
            "u1", "sandbox-old", remote_cursor=9, baseline_state="stale"
        )
        self.assertEqual(9, updated["remote_cursor"])
        self.assertEqual("stale", updated["baseline_state"])



if __name__ == "__main__":
    unittest.main()
