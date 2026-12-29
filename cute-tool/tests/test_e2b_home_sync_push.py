# -*- coding: utf-8 -*-
"""Home 镜像 push（阶段 4 步骤 4）：水位线增量/基线/pending/回声。

本地 Home 与假远端都是真文件系统；本地变更用 store.record_*
模拟工具写入记账（push 只认 home_change 水位线增量）。
"""
import hashlib
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path

from cute_tool.home.store import HomeStore
from cute_tool.tool.e2b_home_sync import (
    MAX_SYNC_FILE_BYTES,
    HomeMirror,
    owner_id_from_owner_key,
)
from cute_tool.tool.e2b_home_watcher import remote_home_root, remote_state_dir
from tests.fake_e2b import FakeE2BSandbox

WORKDIR = "/home/user/workspace"
REMOTE_HOME = remote_home_root(WORKDIR)
OWNER = "u1"


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class HomeMirrorPushTest(unittest.TestCase):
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
        self.mirror = HomeMirror(
            self.sandbox,
            OWNER,
            self.home,
            self.store,
            sandbox_id="sb1",
            generation=1,
            session_id="s1",
            workdir=WORKDIR,
        )

    # ---- 本地变更模拟（落盘 + 记账，如工具写入） -------------------
    def write_local(self, rel: str, data: bytes, *, record: bool = True):
        path = self.home.joinpath(*rel.split("/"))
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        if record:
            self.store.record_upsert(
                OWNER,
                rel,
                size=len(data),
                mtime_ns=path.stat().st_mtime_ns,
                file_hash=_sha(data),
                source_session_id="s1",
            )
        return path

    def delete_local(self, rel: str):
        self.home.joinpath(*rel.split("/")).unlink()
        self.store.record_delete(OWNER, rel, source_session_id="s1")

    def remote_bytes(self, rel: str) -> bytes:
        return self.sandbox.read_remote(f"{REMOTE_HOME}/{rel}")

    def baseline(self):
        result = self.mirror.push()
        self.assertTrue(result.baseline_rebuilt, result.warnings)
        return result

    # ---- owner 映射 -------------------------------------------------
    def test_owner_mapping(self):
        self.assertEqual("42", owner_id_from_owner_key("user:42"))
        self.assertEqual("u1", owner_id_from_owner_key("u1"))
        with self.assertRaises(ValueError):
            owner_id_from_owner_key("visitor:anonymous")
        with self.assertRaises(ValueError):
            HomeMirror(
                self.sandbox, "visitor:anonymous", self.home, self.store,
                sandbox_id="sb1", workdir=WORKDIR,
            )

    # ---- 基线 -------------------------------------------------------
    def test_baseline_pushes_syncable_only(self):
        self.write_local("workspace/a.txt", b"a", record=False)
        self.write_local(".cute/artifacts/shot.png", b"png", record=False)
        self.write_local(".hidden/keep.txt", b"keep", record=False)
        self.write_local(".env", b"SECRET=1", record=False)
        self.write_local("node_modules/pkg/index.js", b"js", record=False)
        self.write_local(".cute/tmp/scratch.txt", b"tmp", record=False)
        self.write_local("proj/target/out.bin", b"bin", record=False)
        result = self.baseline()
        self.assertEqual(
            {".cute/artifacts/shot.png", ".hidden/keep.txt", "workspace/a.txt"},
            set(result.uploaded),
        )
        self.assertEqual(b"a", self.remote_bytes("workspace/a.txt"))
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/.env"))
        self.assertFalse(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/.cute/tmp/scratch.txt")
        )
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(0, replica["last_pushed_seq"])
        baseline = json.loads(replica["baseline_state"])
        self.assertTrue(baseline["complete"])
        self.assertEqual(_sha(b"a"), baseline["hashes"]["workspace/a.txt"])
        # 基线扫描顺带对齐索引（bulk_index 不写日志）。
        self.assertEqual(0, self.store.home_version(OWNER))
        self.assertIsNotNone(self.store.get_file(OWNER, "workspace/a.txt"))
        # 第二轮无变更：不重传。
        again = self.mirror.push()
        self.assertFalse(again.baseline_rebuilt)
        self.assertEqual([], again.uploaded)

    def test_baseline_keeps_remote_extra_one_round_then_deletes(self):
        self.sandbox.seed({f"{REMOTE_HOME}/remote-only.txt": b"remote"})
        self.write_local("a.txt", b"a", record=False)
        result = self.baseline()
        self.assertEqual(["remote-only.txt"], result.ignored_deletes)
        self.assertTrue(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/remote-only.txt")
        )
        pending = self.store.list_pending(
            OWNER, f"{self.mirror.replica_id}:push"
        )
        self.assertEqual(["remote-only.txt"], [p["path"] for p in pending])
        # 下一轮 pending 删除真执行。
        second = self.mirror.push()
        self.assertEqual(["remote-only.txt"], second.deleted_remote)
        self.assertFalse(
            self.sandbox.exists_remote(f"{REMOTE_HOME}/remote-only.txt")
        )
        self.assertEqual(
            [], self.store.list_pending(OWNER, f"{self.mirror.replica_id}:push")
        )

    def test_baseline_skips_identical_remote_content(self):
        self.write_local("same.txt", b"same", record=False)
        self.sandbox.seed({f"{REMOTE_HOME}/same.txt": b"same"})
        result = self.baseline()
        self.assertEqual([], result.uploaded)

    # ---- 增量 -------------------------------------------------------
    def test_incremental_pushes_only_changed_three(self):
        for index in range(20):
            self.write_local(f"dir/f{index}.txt", f"v{index}".encode(),
                             record=False)
        self.baseline()
        uploaded_paths = []
        original_write_files = self.sandbox.files.write_files

        def counting_write_files(files, **kwargs):
            uploaded_paths.extend(item["path"] for item in files)
            return original_write_files(files, **kwargs)

        self.sandbox.files.write_files = counting_write_files
        self.write_local("dir/f1.txt", b"changed-1")
        self.write_local("dir/f2.txt", b"changed-2")
        self.write_local("new.txt", b"new")
        result = self.mirror.push()
        self.assertEqual(
            {"dir/f1.txt", "dir/f2.txt", "new.txt"}, set(result.uploaded)
        )
        self.assertEqual(
            {
                f"{REMOTE_HOME}/dir/f1.txt",
                f"{REMOTE_HOME}/dir/f2.txt",
                f"{REMOTE_HOME}/new.txt",
            },
            set(uploaded_paths),
        )
        self.assertEqual(b"changed-1", self.remote_bytes("dir/f1.txt"))
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(
            self.store.home_version(OWNER), replica["last_pushed_seq"]
        )

    def test_fold_latest_op_per_path(self):
        self.write_local("a.txt", b"v1", record=False)
        self.baseline()
        self.write_local("a.txt", b"v2")
        self.write_local("a.txt", b"v3-final")
        self.write_local("b.txt", b"temp")
        self.delete_local("b.txt")
        result = self.mirror.push()
        self.assertEqual(["a.txt"], result.uploaded)
        self.assertEqual(["b.txt"], result.deleted_remote)
        self.assertEqual(b"v3-final", self.remote_bytes("a.txt"))
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/b.txt"))

    def test_blacklisted_changes_never_push(self):
        self.baseline()
        self.write_local(".env", b"SECRET=1")
        self.write_local("node_modules/x.js", b"js")
        self.write_local(".cute/artifacts/ok.png", b"png")
        result = self.mirror.push()
        self.assertEqual([".cute/artifacts/ok.png"], result.uploaded)
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/.env"))

    def test_delete_sync_and_disabled_delete_pending(self):
        self.write_local("a.txt", b"a", record=False)
        self.write_local("b.txt", b"b", record=False)
        self.baseline()
        self.delete_local("a.txt")
        result = self.mirror.push()
        self.assertEqual(["a.txt"], result.deleted_remote)
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/a.txt"))
        # 禁用删除轮次：不删、进 pending、水位线照常推进。
        self.delete_local("b.txt")
        disabled = self.mirror.push(deletion_sync=False)
        self.assertEqual([], disabled.deleted_remote)
        self.assertEqual(["b.txt"], disabled.ignored_deletes)
        self.assertTrue(self.sandbox.exists_remote(f"{REMOTE_HOME}/b.txt"))
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(
            self.store.home_version(OWNER), replica["last_pushed_seq"]
        )
        # 再禁用一轮不累加 attempts。
        self.mirror.push(deletion_sync=False)
        pending = self.store.list_pending(
            OWNER, f"{self.mirror.replica_id}:push"
        )
        self.assertEqual(1, len(pending))
        self.assertEqual(0, pending[0]["attempts"])
        # 启用后 pending 删除补执行。
        enabled = self.mirror.push()
        self.assertEqual(["b.txt"], enabled.deleted_remote)
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/b.txt"))

    def test_oversized_skipped_with_warning_watermark_advances(self):
        self.baseline()
        path = self.home / "big.bin"
        with open(path, "wb") as handle:
            handle.truncate(MAX_SYNC_FILE_BYTES + 1)
        self.store.record_upsert(
            OWNER, "big.bin", size=MAX_SYNC_FILE_BYTES + 1,
            file_hash="big-hash",
        )
        self.write_local("small.txt", b"small")
        result = self.mirror.push()
        self.assertEqual(["small.txt"], result.uploaded)
        self.assertTrue(
            any("big.bin" in w and "oversized" in w for w in result.warnings),
            result.warnings,
        )
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/big.bin"))
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(
            self.store.home_version(OWNER), replica["last_pushed_seq"]
        )
        self.assertEqual(
            [], self.store.list_pending(OWNER, f"{self.mirror.replica_id}:push")
        )

    # ---- 回声抑制 ---------------------------------------------------
    def test_echo_suppression_baseline_hash(self):
        self.write_local("a.txt", b"same", record=False)
        self.baseline()
        # 同内容重新记账（pull 回拉记账同理）：hash 与基线相同不重传。
        self.write_local("a.txt", b"same")
        result = self.mirror.push()
        self.assertEqual([], result.uploaded)
        # 远端被删后同内容变更要补传（stat 校验兜底）。
        self.sandbox.files.remove(f"{REMOTE_HOME}/a.txt")
        self.write_local("a.txt", b"same")
        result = self.mirror.push()
        self.assertEqual(["a.txt"], result.uploaded)

    def test_echo_suppression_journal_hash(self):
        self.baseline()
        # 远端已独立写出同内容且 journal 有条目：push 不覆盖重传。
        self.sandbox.write_remote(f"{REMOTE_HOME}/b.txt", b"both")
        state = remote_state_dir(WORKDIR)
        entry = {
            "seq": 1, "op": "upsert", "path": "b.txt",
            "size": 4, "mtime_ns": 1, "hash": _sha(b"both"),
        }
        self.sandbox.write_remote(
            f"{state}/journal.jsonl", (json.dumps(entry) + "\n").encode()
        )
        self.write_local("b.txt", b"both")
        result = self.mirror.push()
        self.assertEqual([], result.uploaded)

    # ---- pending / 隔离 ---------------------------------------------
    def _fail_uploads_for(self, rel: str, times: int):
        original = self.sandbox.files.write_files
        state = {"left": times}

        def flaky(files, **kwargs):
            if state["left"] > 0 and any(
                item["path"].endswith("/" + rel) for item in files
            ):
                state["left"] -= 1
                raise RuntimeError("simulated upload failure")
            return original(files, **kwargs)

        self.sandbox.files.write_files = flaky
        return state

    def test_single_file_failure_pending_then_retry(self):
        self.baseline()
        self._fail_uploads_for("bad.txt", times=2)  # 批传 + 单传各失败一次
        self.write_local("bad.txt", b"bad")
        self.write_local("good.txt", b"good")
        result = self.mirror.push()
        self.assertEqual(["good.txt"], result.uploaded)
        self.assertEqual(["bad.txt"], result.pending_retry)
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        self.assertEqual(
            self.store.home_version(OWNER), replica["last_pushed_seq"]
        )
        pending = self.store.list_pending(
            OWNER, f"{self.mirror.replica_id}:push"
        )
        self.assertEqual(["bad.txt"], [p["path"] for p in pending])
        # 下一轮无新变更也重试 pending 并成功清掉。
        retry = self.mirror.push()
        self.assertEqual(["bad.txt"], retry.uploaded)
        self.assertEqual(b"bad", self.remote_bytes("bad.txt"))
        self.assertEqual(
            [], self.store.list_pending(OWNER, f"{self.mirror.replica_id}:push")
        )

    def test_quarantine_backoff_after_three_failures(self):
        self.baseline()
        self._fail_uploads_for("bad.txt", times=10)
        self.write_local("bad.txt", b"bad")
        for _ in range(3):
            result = self.mirror.push()
            self.assertEqual(["bad.txt"], result.pending_retry)
        self.assertEqual(["bad.txt"], result.quarantined)
        self.assertGreaterEqual(result.quarantine_retry_after_ms, 60_000)
        # 隔离期内不再尝试上传。
        quarantined = self.mirror.push()
        self.assertEqual([], quarantined.uploaded)
        self.assertEqual(["bad.txt"], quarantined.quarantined)
        # 退避到期（把 updated_at 拨回过去）后放行重试。
        conn = sqlite3.connect(self.store.db_path)
        conn.execute(
            "UPDATE home_sync_pending SET updated_at = "
            "'2000-01-01T00:00:00+00:00'"
        )
        conn.commit()
        conn.close()
        # 失败注入还剩次数，先换回真实现：重建 files 绑定。
        from tests.fake_e2b import FakeE2BFiles

        self.sandbox.files = FakeE2BFiles(self.sandbox)
        retry = self.mirror.push()
        self.assertEqual(["bad.txt"], retry.uploaded)

    # ---- extra_paths --------------------------------------------------
    def test_extra_paths_one_off_tmp_upload(self):
        self.baseline()
        self.write_local(".cute/tmp/ref.txt", b"ref", record=False)
        self.write_local(".env", b"SECRET=1", record=False)
        result = self.mirror.push(
            extra_paths=[".cute/tmp/ref.txt", ".env", "missing.txt"]
        )
        self.assertEqual([".cute/tmp/ref.txt"], result.uploaded)
        self.assertEqual(b"ref", self.remote_bytes(".cute/tmp/ref.txt"))
        self.assertFalse(self.sandbox.exists_remote(f"{REMOTE_HOME}/.env"))
        self.assertTrue(any(".env" in w for w in result.warnings))
        # one-off 不进基线 hash、不进 pending。
        replica = self.store.get_replica(OWNER, self.mirror.replica_id)
        baseline = json.loads(replica["baseline_state"])
        self.assertNotIn(".cute/tmp/ref.txt", baseline["hashes"])
        self.assertEqual(
            [], self.store.list_pending(OWNER, f"{self.mirror.replica_id}:push")
        )

    # ---- 重建触发 -----------------------------------------------------
    def test_rebuild_when_watermark_behind_pruned_journal(self):
        self.write_local("a.txt", b"a", record=False)
        self.baseline()
        for index in range(5):
            self.write_local(f"f{index}.txt", b"x")
        self.mirror.push()
        # 模拟日志裁剪 + 副本水位线落后：新副本行水位线归零后裁剪。
        self.store.delete_replica(OWNER, self.mirror.replica_id)
        self.store.upsert_replica(
            OWNER,
            self.mirror.replica_id,
            sandbox_id="sb1",
            generation=1,
            last_pushed_seq=0,
            baseline_state=json.dumps(
                {"complete": True, "remote_root": REMOTE_HOME, "hashes": {}}
            ),
        )
        self.store.prune_changes(
            OWNER, upto_seq=self.store.home_version(OWNER) - 1
        )
        result = self.mirror.push()
        self.assertTrue(result.baseline_rebuilt, result.warnings)
        self.assertTrue(
            any("pruned" in w for w in result.warnings), result.warnings
        )

    def test_rebuild_on_sandbox_change(self):
        self.write_local("a.txt", b"a", record=False)
        self.baseline()
        other_sandbox = FakeE2BSandbox()
        self.addCleanup(other_sandbox.close)
        mirror2 = HomeMirror(
            other_sandbox, OWNER, self.home, self.store,
            sandbox_id="sb2", generation=1, workdir=WORKDIR,
            replica_id=self.mirror.replica_id,
        )
        result = mirror2.push()
        self.assertTrue(result.baseline_rebuilt, result.warnings)
        self.assertEqual(["a.txt"], result.uploaded)
        self.assertEqual(
            b"a", other_sandbox.read_remote(f"{REMOTE_HOME}/a.txt")
        )


if __name__ == "__main__":
    unittest.main()
