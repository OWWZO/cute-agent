# -*- coding: utf-8 -*-
"""阶段 4 步骤 7/8：对账兜底、日志裁剪、四路径与黑名单验收。

四路径：删除 / 冲突 / 沙箱重建 / 日志裁剪后重连（水位线落后
min_seq -> 基线重建禁删一轮）。黑名单各类不进沙箱、
.cute/artifacts 进沙箱。
"""
import hashlib
import tempfile
import unittest
from pathlib import Path

from cute_tool.home.store import HomeStore
from cute_tool.tool.e2b_home_sync import HomeMirror
from cute_tool.tool.e2b_home_watcher import (
    ensure_watcher,
    journal_state,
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


class HomeReconcileTest(unittest.TestCase):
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

    def baseline_with(self, files: dict[str, bytes]):
        for rel, data in files.items():
            self.write_local(rel, data, record=False)
        result = self.mirror.push()
        self.assertTrue(result.baseline_rebuilt, result.warnings)
        return result

    def set_overflow(self):
        state = remote_state_dir(WORKDIR)
        self.sandbox.write_remote(f"{state}/overflow", b"gap")

    # ---- 对账兜底 -----------------------------------------------------
    def test_reconcile_remote_same_size_change_and_local_unrecorded(self):
        self.baseline_with({"a.txt": b"aaaa", "b.txt": b"keep"})
        # 远端同 size 修改（journal 漏检，overflow）+ 本地未记账修改。
        self.sandbox.write_remote(f"{REMOTE_HOME}/a.txt", b"bbbb")
        self.write_local("c.txt", b"local-new", record=False)
        self.set_overflow()

        result = self.mirror.reconcile_fallback(reason="test overflow")

        self.assertEqual(b"bbbb", (self.home / "a.txt").read_bytes())
        self.assertIn("a.txt", result.downloaded)
        self.assertIn("c.txt", result.uploaded)
        self.assertEqual(
            b"local-new",
            self.sandbox.read_remote(f"{REMOTE_HOME}/c.txt"),
        )
        self.assertFalse(journal_state(self.sandbox, WORKDIR)["overflow"])

    def test_pull_overflow_reconciles_instead_of_warning_only(self):
        self.baseline_with({"a.txt": b"v1"})
        ensure_watcher(self.sandbox, WORKDIR)
        self.sandbox.write_remote(f"{REMOTE_HOME}/a.txt", b"v2-remote")
        self.set_overflow()

        result = self.mirror.pull()

        self.assertEqual(b"v2-remote", (self.home / "a.txt").read_bytes())
        self.assertTrue(
            any("reconciled" in warning for warning in result.warnings),
            result.warnings,
        )
        self.assertFalse(journal_state(self.sandbox, WORKDIR)["overflow"])

    def test_pull_journal_missing_reconciles(self):
        self.baseline_with({"a.txt": b"v1"})
        # 基线 push 不建 journal；远端直接改文件后 pull 应走对账。
        self.sandbox.write_remote(f"{REMOTE_HOME}/a.txt", b"v2")
        self.sandbox.write_remote(f"{REMOTE_HOME}/new.txt", b"new")

        result = self.mirror.pull()

        self.assertEqual(b"v2", (self.home / "a.txt").read_bytes())
        self.assertEqual(b"new", (self.home / "new.txt").read_bytes())
        self.assertTrue(
            any("journal missing" in w for w in result.warnings),
            result.warnings,
        )

    def test_reconcile_both_changed_keeps_conflict_copy(self):
        self.baseline_with({"a.txt": b"base"})
        self.write_local("a.txt", b"local-edit", record=False)
        self.sandbox.write_remote(f"{REMOTE_HOME}/a.txt", b"remote-edit")

        result = self.mirror.reconcile_fallback(reason="manual")

        self.assertEqual(b"local-edit", (self.home / "a.txt").read_bytes())
        self.assertEqual(
            b"local-edit",
            self.sandbox.read_remote(f"{REMOTE_HOME}/a.txt"),
        )
        self.assertTrue(result.conflicts, result.warnings)
        copies = list(self.home.glob("a.txt.conflict-*"))
        self.assertEqual(1, len(copies))
        self.assertEqual(b"remote-edit", copies[0].read_bytes())

    def test_reconcile_local_delete_remote_unchanged(self):
        self.baseline_with({"a.txt": b"v1", "b.txt": b"keep"})
        (self.home / "a.txt").unlink()

        result = self.mirror.reconcile_fallback(reason="manual")

        self.assertIn("a.txt", result.deleted_remote)
        self.assertFalse(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/a.txt")
        )

    def test_reconcile_deletion_sync_disabled_defers(self):
        self.baseline_with({"a.txt": b"v1"})
        (self.home / "a.txt").unlink()

        result = self.mirror.reconcile_fallback(
            deletion_sync=False, reason="manual"
        )

        self.assertIn("a.txt", result.ignored_deletes)
        self.assertTrue(self.sandbox.exists_remote(f"{REMOTE_HOME}/a.txt"))
        # 下一轮允许删除时真删。
        self.mirror.reconcile_fallback(reason="manual")
        self.assertFalse(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/a.txt")
        )

    # ---- 日志裁剪 -----------------------------------------------------
    def test_prune_journal_watermark_and_retention(self):
        self.baseline_with({"a.txt": b"v1"})
        for index in range(5):
            self.write_local(f"f{index}.txt", f"v{index}".encode())
        self.mirror.push()
        version = self.store.home_version(OWNER)
        self.assertEqual(5, version)

        # 保留期未过：不裁。
        self.assertEqual(0, self.mirror.prune_journal(retention_days=30))
        # 保留期 0 + 水位线已越过：裁到只剩最新一条。
        pruned = self.mirror.prune_journal(retention_days=0)
        self.assertGreater(pruned, 0)
        self.assertEqual(version, self.store.home_version(OWNER))
        self.assertEqual(version, self.store.min_change_seq(OWNER))

    def test_prune_blocked_by_stale_replica(self):
        self.baseline_with({"a.txt": b"v1"})
        self.write_local("b.txt", b"v2")
        self.mirror.push()
        # 另一个副本水位线落后：保守不裁。
        self.store.upsert_replica(
            OWNER, "e2b:old:1", sandbox_id="old", generation=1,
            last_pushed_seq=1, baseline_state="{}",
        )
        self.assertEqual(0, self.mirror.prune_journal(retention_days=0))

    def test_delete_replica_clears_pending_namespaces(self):
        self.baseline_with({"a.txt": b"v1"})
        replica_id = self.mirror.replica_id
        for direction in ("push", "pull"):
            self.store.record_pending(
                OWNER, f"{replica_id}:{direction}", "x.txt", op="upsert"
            )
        self.assertTrue(self.store.delete_replica(OWNER, replica_id))
        for direction in ("push", "pull"):
            self.assertEqual(
                [],
                self.store.list_pending(
                    OWNER, f"{replica_id}:{direction}"
                ),
            )

    # ---- 四路径：沙箱重建 / 裁剪后重连 --------------------------------
    def test_sandbox_rebuild_baseline_no_delete_first_round(self):
        self.baseline_with({"a.txt": b"v1"})
        # 新沙箱（新 sandbox_id/generation）+ 远端有本地没有的文件。
        sandbox2 = FakeE2BSandbox(sandbox_id="sb2")
        self.addCleanup(sandbox2.close)
        self.addCleanup(stop_watcher, sandbox2, WORKDIR)
        sandbox2.write_remote(f"{REMOTE_HOME}/remote-only.txt", b"keep-me")
        mirror2 = HomeMirror(
            sandbox2, OWNER, self.home, self.store,
            sandbox_id="sb2", generation=2, session_id="s1",
            workdir=WORKDIR,
        )
        result = mirror2.push()
        self.assertTrue(result.baseline_rebuilt, result.warnings)
        self.assertIn("remote-only.txt", result.ignored_deletes)
        self.assertTrue(
            sandbox2.exists_remote(f"{REMOTE_HOME}/remote-only.txt")
        )
        self.assertEqual(
            b"v1", sandbox2.read_remote(f"{REMOTE_HOME}/a.txt")
        )
        # 第二轮 push 才真删远端多余文件。
        mirror2.push()
        self.assertFalse(
            sandbox2.exists_remote(f"{REMOTE_HOME}/remote-only.txt")
        )

    def test_pruned_watermark_reconnect_rebuilds_no_delete(self):
        self.baseline_with({"a.txt": b"v1"})
        for index in range(4):
            self.write_local(f"f{index}.txt", b"x")
        self.mirror.push()
        # 人为把副本水位线拨回 + 裁剪日志，模拟旧沙箱重连。
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        # 水位线只进不退，模拟旧副本须删行重建低水位线。
        self.store.delete_replica(OWNER, self.mirror.replica_id)
        self.store.upsert_replica(
            OWNER, self.mirror.replica_id,
            sandbox_id="sb1", generation=1, last_pushed_seq=1,
            baseline_state=replica["baseline_state"],
        )
        self.store.prune_changes(
            OWNER, upto_seq=self.store.home_version(OWNER)
        )
        self.sandbox.write_remote(f"{REMOTE_HOME}/remote-only.txt", b"keep")

        result = self.mirror.push()

        self.assertTrue(result.baseline_rebuilt, result.warnings)
        self.assertIn("remote-only.txt", result.ignored_deletes)
        self.assertTrue(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/remote-only.txt")
        )

    # ---- 黑名单 / artifacts -------------------------------------------
    def test_blacklist_not_synced_artifacts_synced(self):
        files = {
            "workspace/ok.txt": b"ok",
            ".cute/artifacts/shot.png": b"png",
            "node_modules/pkg/index.js": b"dep",
            ".venv/lib/site.py": b"venv",
            "target/classes/A.class": b"build",
            "__pycache__/m.pyc": b"pyc",
            ".git/config": b"git",
            ".cute/tmp/s1/temp.txt": b"tmp",
            ".cute/trash/old.txt": b"trash",
            ".cute/worktrees/wt/a.txt": b"wt",
            ".env": b"SECRET=1",
            "certs/server.key": b"key",
            "mysecret.txt": b"secret",
        }
        self.baseline_with(files)

        self.assertTrue(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/workspace/ok.txt")
        )
        self.assertTrue(
            self.sandbox.exists_remote(
                f"{REMOTE_HOME}/.cute/artifacts/shot.png"
            )
        )
        for rel in files:
            if rel in ("workspace/ok.txt", ".cute/artifacts/shot.png"):
                continue
            self.assertFalse(
                self.sandbox.exists_remote(f"{REMOTE_HOME}/{rel}"),
                rel,
            )


if __name__ == "__main__":
    unittest.main()
