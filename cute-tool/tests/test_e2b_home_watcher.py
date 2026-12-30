# -*- coding: utf-8 -*-
"""沙箱 Home watcher + journal（阶段 4 步骤 3）：假远端真子进程。

watcher 是真拉起的后台进程（假远端映射到本机临时目录），
改/删/新建/黑名单都走真文件系统，journal 条目从远端读回断言。
"""
import hashlib
import os
import time
import unittest

from cute_tool.tool.e2b_home_watcher import (
    ensure_watcher,
    flush_journal,
    read_journal,
    remote_home_root,
    remote_state_dir,
    stop_watcher,
    watcher_script_source,
    watcher_status,
)
from tests.fake_e2b import FakeE2BSandbox

WORKDIR = "/home/user/workspace"
HOME = remote_home_root(WORKDIR)


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class HomeWatcherTest(unittest.TestCase):
    def setUp(self):
        self.sandbox = FakeE2BSandbox()
        self.addCleanup(self.sandbox.close)
        self.addCleanup(stop_watcher, self.sandbox, WORKDIR)

    def ensure(self):
        return ensure_watcher(
            self.sandbox, WORKDIR, poll_interval=0.05, debounce=0.1
        )

    def wait_entries(self, cursor=0, count=1, timeout=15.0):
        deadline = time.monotonic() + timeout
        last = None
        while time.monotonic() < deadline:
            last = read_journal(self.sandbox, WORKDIR, cursor)
            if len(last["entries"]) >= count:
                return last
            time.sleep(0.1)
        self.fail(f"journal entries < {count} after {timeout}s: {last}")

    def test_script_source_is_self_contained(self):
        source = watcher_script_source()
        compile(source, "watcher.py", "exec")
        self.assertIn("is_syncable_rel", source)
        self.assertNotIn("/home/user", source)

    def test_baseline_does_not_replay_history(self):
        self.sandbox.seed({f"{HOME}/old.txt": b"old", f"{HOME}/a/b.txt": b"b"})
        status = self.ensure()
        self.assertTrue(status["running"])
        self.assertFalse(status["already_running"])
        self.assertEqual(f"{WORKDIR}/.cute-home-sync", status["state_dir"])
        # ensure 幂等：已在跑不拉第二个。
        again = self.ensure()
        self.assertTrue(again["already_running"])
        self.assertEqual(status["pid"], again["pid"])
        time.sleep(0.4)
        journal = read_journal(self.sandbox, WORKDIR, 0)
        self.assertTrue(journal["exists"] or journal["entries"] == [])
        self.assertEqual([], journal["entries"])

    def test_create_modify_delete_and_blacklist(self):
        self.sandbox.seed({f"{HOME}/keep.txt": b"v1", f"{HOME}/gone.txt": b"x"})
        self.ensure()
        self.sandbox.write_remote(f"{HOME}/new.txt", b"new-content")
        self.sandbox.write_remote(f"{HOME}/keep.txt", b"v2-longer")
        self.sandbox.files.remove(f"{HOME}/gone.txt")
        # 黑名单：密钥、依赖、.cute/tmp 不进 journal；artifacts 进。
        self.sandbox.write_remote(f"{HOME}/.env", b"SECRET=1")
        self.sandbox.write_remote(f"{HOME}/node_modules/pkg/index.js", b"js")
        self.sandbox.write_remote(f"{HOME}/.cute/tmp/scratch.txt", b"tmp")
        self.sandbox.write_remote(f"{HOME}/.cute/artifacts/shot.png", b"png")
        journal = self.wait_entries(count=4)
        by_path = {e["path"]: e for e in journal["entries"]}
        self.assertEqual(
            {"new.txt", "keep.txt", "gone.txt", ".cute/artifacts/shot.png"},
            set(by_path),
        )
        self.assertEqual("upsert", by_path["new.txt"]["op"])
        self.assertEqual(_sha(b"new-content"), by_path["new.txt"]["hash"])
        self.assertEqual(len(b"new-content"), by_path["new.txt"]["size"])
        self.assertEqual(_sha(b"v2-longer"), by_path["keep.txt"]["hash"])
        self.assertEqual("delete", by_path["gone.txt"]["op"])
        seqs = [e["seq"] for e in journal["entries"]]
        self.assertEqual(sorted(seqs), seqs)
        # cursor 增量读：从最大 seq 读无新条目。
        tail = read_journal(self.sandbox, WORKDIR, journal["cursor"])
        self.assertEqual([], tail["entries"])
        self.assertFalse(journal["overflow"])

    def test_debounce_merges_same_path_latest(self):
        self.ensure()
        self.sandbox.write_remote(f"{HOME}/burst.txt", b"one")
        self.sandbox.write_remote(f"{HOME}/burst.txt", b"two-two")
        self.sandbox.write_remote(f"{HOME}/burst.txt", b"three-three-three")
        journal = self.wait_entries(count=1)
        time.sleep(0.5)
        journal = read_journal(self.sandbox, WORKDIR, 0)
        entries = [e for e in journal["entries"] if e["path"] == "burst.txt"]
        self.assertEqual(1, len(entries))
        self.assertEqual(_sha(b"three-three-three"), entries[0]["hash"])

    def test_create_then_delete_in_window_leaves_no_entry(self):
        self.ensure()
        self.sandbox.write_remote(f"{HOME}/ephemeral.txt", b"x")
        self.sandbox.files.remove(f"{HOME}/ephemeral.txt")
        time.sleep(0.6)
        journal = read_journal(self.sandbox, WORKDIR, 0)
        self.assertEqual(
            [], [e for e in journal["entries"] if e["path"] == "ephemeral.txt"]
        )

    def test_stop_and_restart_gap_overflow(self):
        self.ensure()
        self.sandbox.write_remote(f"{HOME}/a.txt", b"a")
        self.wait_entries(count=1)
        self.assertTrue(stop_watcher(self.sandbox, WORKDIR))
        self.assertFalse(watcher_status(self.sandbox, WORKDIR)["running"])
        # 停机期间的写入重启后不回传，但 overflow 标记断档。
        self.sandbox.write_remote(f"{HOME}/while-down.txt", b"down")
        status = self.ensure()
        self.assertTrue(status["running"])
        journal = read_journal(self.sandbox, WORKDIR, 0)
        self.assertTrue(journal["overflow"])
        self.assertNotIn(
            "while-down.txt", [e["path"] for e in journal["entries"]]
        )
        # 重启后新变更照常 journal，seq 继续递增不回退。
        self.sandbox.write_remote(f"{HOME}/after.txt", b"after")
        journal = self.wait_entries(cursor=journal["cursor"], count=1)
        self.assertEqual("after.txt", journal["entries"][-1]["path"])

    def test_read_journal_without_watcher(self):
        journal = read_journal(self.sandbox, WORKDIR, 0)
        self.assertFalse(journal["exists"])
        self.assertEqual([], journal["entries"])
        self.assertEqual(0, journal["cursor"])
        self.assertEqual(
            f"{WORKDIR}/.cute-home-sync", remote_state_dir(WORKDIR)
        )

    def test_reused_pid_dead_watcher_is_not_running(self):
        # 沙箱 pause/resume 后 watcher 已死、pid 被别的进程复用
        # （accept-1230f 实证：pid 文件指向 ipykernel）。只探 pid
        # 存活会误判在跑：flush 每轮等满 10s、journal 永不更新、
        # 新文件永远 pull 不回来。心跳过期必须判死并能自愈重启。
        state = remote_state_dir(WORKDIR)
        self.sandbox.seed({
            f"{state}/watcher.py": watcher_script_source().encode(),
            f"{state}/pid": str(os.getpid()).encode(),
            f"{state}/lock": str(os.getpid()).encode(),
            f"{state}/journal.jsonl": (
                b'{"seq": 1, "op": "upsert", "path": "old.txt",'
                b' "size": 3, "mtime_ns": 1}\n'
            ),
            f"{state}/cursor": b"1",
            f"{state}/heartbeat": b"stale",
            f"{HOME}/old.txt": b"old",
        })
        stale = time.time() - 3600
        os.utime(self.sandbox.local_path(f"{state}/heartbeat"),
                 (stale, stale))
        self.assertFalse(watcher_status(self.sandbox, WORKDIR)["running"])
        started = time.monotonic()
        flushed = flush_journal(self.sandbox, WORKDIR, timeout=10.0)
        self.assertLess(time.monotonic() - started, 5.0)
        self.assertFalse(flushed["running"])
        # ensure 自愈：拉起真 watcher，断档写 overflow，新变更入 journal。
        status = self.ensure()
        self.assertTrue(status["running"])
        self.assertFalse(status["already_running"])
        self.assertNotEqual(os.getpid(), status["pid"])
        self.sandbox.write_remote(f"{HOME}/chart.png", b"png-bytes")
        journal = self.wait_entries(cursor=1, count=1)
        self.assertEqual("chart.png", journal["entries"][-1]["path"])
        self.assertTrue(journal["overflow"])


if __name__ == "__main__":
    unittest.main()
