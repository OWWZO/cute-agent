# -*- coding: utf-8 -*-
"""Home 镜像 pull（阶段 4 步骤 5）：journal 增量与冲突矩阵。

基线先 push 建立；远端变更两条路都测：真 watcher journal
（ensure + 远端写文件等 journal）与手工种 journal 条目
（冲突矩阵/失败注入更确定）。
"""
import hashlib
import json
import tempfile
import time
import unittest
from pathlib import Path

from cute_tool.home.store import HomeStore
from cute_tool.tool.e2b_home_sync import MAX_SYNC_FILE_BYTES, HomeMirror
from cute_tool.tool.e2b_home_watcher import (
    ensure_watcher,
    read_journal,
    remote_home_root,
    remote_state_dir,
    stop_watcher,
)
from tests.fake_e2b import FakeE2BSandbox

WORKDIR = "/home/user/workspace"
REMOTE_HOME = remote_home_root(WORKDIR)
OWNER = "u1"


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class HomeMirrorPullTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        root = Path(self._tmp.name)
        self.home = root / "home"
        self.home.mkdir(parents=True)
        self.store = HomeStore(root / ".cute" / "home.db")
        self.addCleanup(self.store.close)
        self.sandbox = FakeE2BSandbox()
        self.addCleanup(self.sandbox.close)
        self.addCleanup(stop_watcher, self.sandbox, WORKDIR)
        self.mirror = HomeMirror(
            self.sandbox, OWNER, self.home, self.store,
            sandbox_id="sb1", generation=1, session_id="s1",
            workdir=WORKDIR,
        )
        self._journal_seq = 0

    def write_local(self, rel: str, data: bytes, *, record: bool = True):
        path = self.home.joinpath(*rel.split("/"))
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        if record:
            self.store.record_upsert(
                OWNER, rel, size=len(data),
                mtime_ns=path.stat().st_mtime_ns, file_hash=_sha(data),
                source_session_id="s1",
            )
        return path

    def local_bytes(self, rel: str) -> bytes:
        return self.home.joinpath(*rel.split("/")).read_bytes()

    def baseline_with(self, files: dict[str, bytes]):
        for rel, data in files.items():
            self.write_local(rel, data, record=False)
        result = self.mirror.push()
        self.assertTrue(result.baseline_rebuilt, result.warnings)
        return result

    def seed_journal(self, entries: list[dict]):
        """手工种 journal 条目（seq 自增），返回最大 seq。"""
        lines = []
        for entry in entries:
            self._journal_seq += 1
            lines.append(json.dumps({"seq": self._journal_seq, **entry}))
        state = remote_state_dir(WORKDIR)
        existing = b""
        if self.sandbox.exists_remote(f"{state}/journal.jsonl"):
            existing = self.sandbox.read_remote(f"{state}/journal.jsonl")
        self.sandbox.write_remote(
            f"{state}/journal.jsonl",
            existing + ("\n".join(lines) + "\n").encode(),
        )
        return self._journal_seq

    def remote_upsert(self, rel: str, data: bytes):
        self.sandbox.write_remote(f"{REMOTE_HOME}/{rel}", data)
        return self.seed_journal([{
            "op": "upsert", "path": rel, "size": len(data),
            "mtime_ns": 1, "hash": _sha(data),
        }])

    def remote_delete(self, rel: str):
        self.sandbox.files.remove(f"{REMOTE_HOME}/{rel}")
        return self.seed_journal([{
            "op": "delete", "path": rel, "size": None, "mtime_ns": None,
        }])

    # ---- 冲突矩阵 -----------------------------------------------------
    def test_remote_modify_local_untouched_downloads(self):
        self.baseline_with({"a.txt": b"v1"})
        self.remote_upsert("a.txt", b"v2-remote")
        self.remote_upsert("new.txt", b"brand-new")
        produced: list[Path] = []
        result = self.mirror.pull(produced_paths=produced)
        self.assertEqual({"a.txt", "new.txt"}, set(result.downloaded))
        self.assertEqual(b"v2-remote", self.local_bytes("a.txt"))
        self.assertEqual(b"brand-new", self.local_bytes("new.txt"))
        self.assertEqual(
            {self.home / "a.txt", self.home / "new.txt"}, set(produced)
        )
        self.assertEqual([], result.conflicts)
        row = self.store.get_file(OWNER, "a.txt")
        self.assertEqual(_sha(b"v2-remote"), row["hash"])
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(2, replica["remote_cursor"])
        # 第二轮无增量。
        again = self.mirror.pull()
        self.assertEqual([], again.downloaded)

    def test_remote_modify_local_modified_conflict_copy(self):
        self.baseline_with({"a.txt": b"v1"})
        self.write_local("a.txt", b"v2-local")
        self.remote_upsert("a.txt", b"v2-remote")
        result = self.mirror.pull()
        self.assertEqual(b"v2-local", self.local_bytes("a.txt"))
        self.assertEqual(1, len(result.conflicts))
        conflict = result.conflicts[0]
        self.assertEqual("a.txt", conflict["path"])
        self.assertEqual("WORKSPACE_WRITE_CONFLICT", conflict["code"])
        copy_rel = conflict["conflictPath"]
        self.assertTrue(copy_rel.startswith("a.txt.conflict-"), copy_rel)
        self.assertEqual(b"v2-remote", self.local_bytes(copy_rel))
        self.assertIn(copy_rel, result.downloaded)
        # 冲突副本记账进索引。
        self.assertIsNotNone(self.store.get_file(OWNER, copy_rel))

    def test_remote_modify_local_deleted_conflict_copy(self):
        self.baseline_with({"a.txt": b"v1"})
        (self.home / "a.txt").unlink()
        self.store.record_delete(OWNER, "a.txt", source_session_id="s1")
        self.remote_upsert("a.txt", b"v2-remote")
        result = self.mirror.pull()
        self.assertFalse((self.home / "a.txt").exists())
        self.assertEqual(1, len(result.conflicts))
        copy_rel = result.conflicts[0]["conflictPath"]
        self.assertEqual(b"v2-remote", self.local_bytes(copy_rel))

    def test_both_created_independently_conflict(self):
        self.baseline_with({"seed.txt": b"seed"})
        self.write_local("both.txt", b"local-version")
        self.remote_upsert("both.txt", b"remote-version")
        result = self.mirror.pull()
        self.assertEqual(b"local-version", self.local_bytes("both.txt"))
        self.assertEqual(1, len(result.conflicts))

    def test_remote_delete_local_untouched_deletes(self):
        self.baseline_with({"a.txt": b"v1", "dir/b.txt": b"b"})
        self.remote_delete("a.txt")
        self.remote_delete("dir/b.txt")
        result = self.mirror.pull()
        self.assertEqual({"a.txt", "dir/b.txt"}, set(result.deleted_local))
        self.assertFalse((self.home / "a.txt").exists())
        self.assertFalse((self.home / "dir").exists())  # 空父目录清理
        row = self.store.get_file(OWNER, "a.txt")
        self.assertEqual(1, row["deleted"])

    def test_remote_delete_local_modified_keeps_and_conflicts(self):
        self.baseline_with({"a.txt": b"v1"})
        self.write_local("a.txt", b"v2-local")
        self.remote_delete("a.txt")
        result = self.mirror.pull()
        self.assertEqual([], result.deleted_local)
        self.assertEqual(b"v2-local", self.local_bytes("a.txt"))
        self.assertEqual(1, len(result.conflicts))
        self.assertEqual(
            "WORKSPACE_DELETE_CONFLICT", result.conflicts[0]["code"]
        )

    def test_deletion_sync_disabled_pending_then_next_pull(self):
        self.baseline_with({"a.txt": b"v1"})
        self.remote_delete("a.txt")
        disabled = self.mirror.pull(deletion_sync=False)
        self.assertEqual([], disabled.deleted_local)
        self.assertEqual(["a.txt"], disabled.ignored_deletes)
        self.assertTrue((self.home / "a.txt").exists())
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(1, replica["remote_cursor"])  # 游标照常推进
        pending = self.store.list_pending(
            OWNER, f"{self.mirror.replica_id}:pull"
        )
        self.assertEqual(["a.txt"], [p["path"] for p in pending])
        enabled = self.mirror.pull()
        self.assertEqual(["a.txt"], enabled.deleted_local)
        self.assertFalse((self.home / "a.txt").exists())
        self.assertEqual(
            [], self.store.list_pending(OWNER, f"{self.mirror.replica_id}:pull")
        )

    # ---- 回声 / 幂等 ----------------------------------------------------
    def test_own_push_echo_no_download_no_conflict(self):
        self.baseline_with({"a.txt": b"v1"})
        ensure_watcher(
            self.sandbox, WORKDIR, poll_interval=0.05, debounce=0.1
        )
        self.write_local("a.txt", b"v2-pushed")
        pushed = self.mirror.push()
        self.assertEqual(["a.txt"], pushed.uploaded)
        # 等 watcher 把 push 上传记进 journal，再 pull 应回声跳过。
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            journal = read_journal(self.sandbox, WORKDIR, 0)
            if journal["entries"]:
                break
            time.sleep(0.1)
        else:
            self.fail("watcher journal stayed empty")
        result = self.mirror.pull()
        self.assertEqual([], result.downloaded)
        self.assertEqual([], result.conflicts)
        self.assertEqual(b"v2-pushed", self.local_bytes("a.txt"))

    def test_rerun_after_cursor_reset_is_idempotent(self):
        self.baseline_with({"a.txt": b"v1"})
        self.write_local("a.txt", b"v2-local")
        self.remote_upsert("a.txt", b"v2-remote")
        self.remote_upsert("b.txt", b"bee")
        first = self.mirror.pull()
        self.assertEqual(1, len(first.conflicts))
        copies_before = sorted(
            p.name for p in self.home.glob("a.txt.conflict-*")
        )
        # 模拟游标未推进就崩溃：删副本行重建（游标归零、基线保留）。
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.store.delete_replica(OWNER, self.mirror.replica_id)
        self.store.upsert_replica(
            OWNER, self.mirror.replica_id, sandbox_id="sb1", generation=1,
            last_pushed_seq=replica["last_pushed_seq"],
            baseline_state=replica["baseline_state"],
        )
        second = self.mirror.pull()
        copies_after = sorted(
            p.name for p in self.home.glob("a.txt.conflict-*")
        )
        self.assertEqual(copies_before, copies_after)  # 不堆新副本
        self.assertEqual(b"v2-local", self.local_bytes("a.txt"))
        self.assertEqual(b"bee", self.local_bytes("b.txt"))
        self.assertNotIn("b.txt", second.downloaded)  # 回声跳过

    # ---- 真 watcher 全链 ------------------------------------------------
    def test_real_watcher_round_trip(self):
        self.baseline_with({"a.txt": b"v1"})
        ensure_watcher(
            self.sandbox, WORKDIR, poll_interval=0.05, debounce=0.1
        )
        self.sandbox.write_remote(f"{REMOTE_HOME}/a.txt", b"edited-in-sandbox")
        self.sandbox.write_remote(f"{REMOTE_HOME}/out/result.txt", b"result")
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            if len(read_journal(self.sandbox, WORKDIR, 0)["entries"]) >= 2:
                break
            time.sleep(0.1)
        result = self.mirror.pull()
        self.assertEqual(
            {"a.txt", "out/result.txt"}, set(result.downloaded)
        )
        self.assertEqual(b"edited-in-sandbox", self.local_bytes("a.txt"))
        self.assertEqual(b"result", self.local_bytes("out/result.txt"))

    # ---- 失败 / pending / 边界 -------------------------------------------
    def test_download_failure_pending_cursor_advances_retry(self):
        self.baseline_with({"a.txt": b"v1"})
        self.remote_upsert("a.txt", b"v2-remote")
        original_read = self.sandbox.files.read
        state = {"left": 1}

        def flaky_read(path, format=None, **kwargs):
            if state["left"] > 0 and path.endswith("/a.txt"):
                state["left"] -= 1
                raise RuntimeError("simulated download failure")
            return original_read(path, format=format, **kwargs)

        self.sandbox.files.read = flaky_read
        result = self.mirror.pull()
        self.assertEqual([], result.downloaded)
        self.assertEqual(["a.txt"], result.pending_retry)
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(1, replica["remote_cursor"])
        pending = self.store.list_pending(
            OWNER, f"{self.mirror.replica_id}:pull"
        )
        self.assertEqual(["a.txt"], [p["path"] for p in pending])
        retry = self.mirror.pull()
        self.assertEqual(["a.txt"], retry.downloaded)
        self.assertEqual(b"v2-remote", self.local_bytes("a.txt"))
        self.assertEqual(
            [], self.store.list_pending(OWNER, f"{self.mirror.replica_id}:pull")
        )

    def test_blacklist_and_oversized_journal_entries_skipped(self):
        self.baseline_with({"a.txt": b"v1"})
        self.sandbox.write_remote(f"{REMOTE_HOME}/.env", b"SECRET=1")
        self.seed_journal([{
            "op": "upsert", "path": ".env", "size": 8,
            "mtime_ns": 1, "hash": _sha(b"SECRET=1"),
        }])
        big_local = self.sandbox.local_path(f"{REMOTE_HOME}/big.bin")
        big_local.parent.mkdir(parents=True, exist_ok=True)
        with open(big_local, "wb") as handle:
            handle.truncate(MAX_SYNC_FILE_BYTES + 1)
        self.seed_journal([{
            "op": "upsert", "path": "big.bin",
            "size": MAX_SYNC_FILE_BYTES + 1, "mtime_ns": 1,
        }])
        result = self.mirror.pull()
        self.assertEqual([], result.downloaded)
        self.assertFalse((self.home / ".env").exists())
        self.assertFalse((self.home / "big.bin").exists())
        self.assertTrue(
            any("big.bin" in w and "oversized" in w for w in result.warnings),
            result.warnings,
        )
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(2, replica["remote_cursor"])

    def test_pull_without_journal_warns(self):
        self.baseline_with({"a.txt": b"v1"})
        result = self.mirror.pull()
        self.assertEqual([], result.downloaded)
        self.assertTrue(
            any("journal missing" in w for w in result.warnings),
            result.warnings,
        )

    def test_pull_then_push_no_reupload(self):
        self.baseline_with({"a.txt": b"v1"})
        self.remote_upsert("a.txt", b"v2-remote")
        pulled = self.mirror.pull()
        self.assertEqual(["a.txt"], pulled.downloaded)
        # pull 记账产生新 home_change，下一轮 push 应回声跳过不重传。
        pushed = self.mirror.push()
        self.assertEqual([], pushed.uploaded)
        self.assertEqual([], pushed.conflicts)


if __name__ == "__main__":
    unittest.main()
