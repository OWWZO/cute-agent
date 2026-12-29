# -*- coding: utf-8 -*-
"""阶段 4 性能验收：5 万文件 Home 改 3 个，增量同步耗时实测。

本地模拟沙箱（tests/fake_e2b 真目录）跑：
1. 生成 N 个文件 Home（含黑名单目录与 .cute/artifacts）；
2. 基线 push（首次全量，记录耗时与上传数）；
3. 本地改 3 个并记账，增量 push 计时 + 传输清单；
4. 远端改 3 个并种 journal，增量 pull 计时 + 传输清单；
5. 对照旧链路全扫成本：snapshot_local_files + snapshot_remote_files
   各一轮耗时（旧 SessionWorkspaceMirror 一次执行要做多轮此类
   全量快照：reconcile 本地+远端、执行前 snapshot、apply 再扫）。

用法（cute-tool 目录下）：
    python scripts/home_sync_perf.py [--files 50000] [--keep]
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from cute_tool.home.store import HomeStore  # noqa: E402
from cute_tool.tool.e2b_home_sync import HomeMirror  # noqa: E402
from cute_tool.tool.e2b_home_watcher import (  # noqa: E402
    remote_home_root,
    remote_state_dir,
)
from cute_tool.tool.e2b_session_sync import (  # noqa: E402
    snapshot_local_files,
    snapshot_remote_files,
)
from tests.fake_e2b import FakeE2BSandbox  # noqa: E402

WORKDIR = "/home/user/workspace"
REMOTE_HOME = remote_home_root(WORKDIR)
OWNER = "perf-user"


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--files", type=int, default=50000)
    parser.add_argument("--keep", action="store_true")
    parser.add_argument(
        "--root", default=None,
        help="临时根目录（5 万文件时避开 tmpfs inode 上限）",
    )
    args = parser.parse_args()
    total = args.files

    tmp = tempfile.TemporaryDirectory(
        prefix="home-sync-perf-", dir=args.root
    )
    root = Path(tmp.name)
    home = root / "home"
    home.mkdir(parents=True)

    started = time.perf_counter()
    per_dir = 100
    for index in range(total):
        directory = home / "workspace" / f"proj{index // per_dir:04d}"
        directory.mkdir(parents=True, exist_ok=True)
        (directory / f"file{index % per_dir:03d}.txt").write_bytes(
            f"content-{index}\n".encode()
        )
    # 黑名单目录 + artifacts
    for rel, count in (
        ("node_modules/pkg", 2000),
        (".venv/lib", 1000),
        (".cute/tmp/s1", 500),
        (".cute/artifacts", 10),
    ):
        directory = home.joinpath(*rel.split("/"))
        directory.mkdir(parents=True, exist_ok=True)
        for index in range(count):
            (directory / f"x{index}.bin").write_bytes(b"x" * 64)
    generate_sec = time.perf_counter() - started

    store = HomeStore(root / ".cute" / "home.db")
    sandbox = FakeE2BSandbox(
        root / "fake-remote", sandbox_id="perf-sb"
    )
    mirror = HomeMirror(
        sandbox, OWNER, home, store,
        sandbox_id="perf-sb", generation=1, session_id="perf",
        workdir=WORKDIR,
    )
    try:
        started = time.perf_counter()
        baseline = mirror.push()
        baseline_sec = time.perf_counter() - started

        # 本地改 3 个并记账（模拟工具写入）。
        def rel_of(index: int) -> str:
            return (
                f"workspace/proj{index // per_dir:04d}/"
                f"file{index % per_dir:03d}.txt"
            )

        changed = [rel_of(0), rel_of(total // 2), rel_of(total - 1)]
        for rel in changed:
            path = home.joinpath(*rel.split("/"))
            data = b"changed-locally\n"
            path.write_bytes(data)
            store.record_upsert(
                OWNER, rel, size=len(data),
                mtime_ns=path.stat().st_mtime_ns, file_hash=_sha(data),
                source_session_id="perf",
            )
        started = time.perf_counter()
        pushed = mirror.push()
        push_sec = time.perf_counter() - started

        # 远端改 3 个并种 journal（模拟 watcher 落账）。
        remote_changed = [
            rel_of(1),
            rel_of(total // 3),
            "workspace/remote-new.txt",
        ]
        lines = []
        for seq, rel in enumerate(remote_changed, start=1):
            data = b"changed-remotely\n"
            sandbox.write_remote(f"{REMOTE_HOME}/{rel}", data)
            lines.append(json.dumps({
                "seq": seq, "op": "upsert", "path": rel,
                "size": len(data), "mtime_ns": 1, "hash": _sha(data),
            }))
        state = remote_state_dir(WORKDIR)
        sandbox.write_remote(
            f"{state}/journal.jsonl",
            ("\n".join(lines) + "\n").encode(),
        )
        started = time.perf_counter()
        pulled = mirror.pull()
        pull_sec = time.perf_counter() - started

        # 旧链路全扫对照。
        started = time.perf_counter()
        local_snapshot = snapshot_local_files(home)
        local_scan_sec = time.perf_counter() - started
        started = time.perf_counter()
        remote_snapshot = snapshot_remote_files(sandbox, REMOTE_HOME)
        remote_scan_sec = time.perf_counter() - started

        report = {
            "files": total,
            "generate_sec": round(generate_sec, 3),
            "baseline_push_sec": round(baseline_sec, 3),
            "baseline_uploaded": len(baseline.uploaded),
            "incremental_push_sec": round(push_sec, 3),
            "incremental_uploaded": sorted(pushed.uploaded),
            "incremental_pull_sec": round(pull_sec, 3),
            "incremental_downloaded": sorted(pulled.downloaded),
            "old_snapshot_local_sec": round(local_scan_sec, 3),
            "old_snapshot_local_files": len(local_snapshot),
            "old_snapshot_remote_sec": round(remote_scan_sec, 3),
            "old_snapshot_remote_files": len(remote_snapshot),
            "blacklist_in_sandbox": sandbox.exists_remote(
                f"{REMOTE_HOME}/node_modules/pkg/x0.bin"
            ),
            "artifacts_in_sandbox": sandbox.exists_remote(
                f"{REMOTE_HOME}/.cute/artifacts/x0.bin"
            ),
        }
        print(json.dumps(report, ensure_ascii=False, indent=2))
        assert sorted(pushed.uploaded) == sorted(changed), pushed.uploaded
        assert sorted(pulled.downloaded) == sorted(remote_changed), (
            pulled.downloaded
        )
        assert not report["blacklist_in_sandbox"]
        assert report["artifacts_in_sandbox"]
        return 0
    finally:
        sandbox.close()
        store.close()
        if not args.keep:
            tmp.cleanup()


if __name__ == "__main__":
    raise SystemExit(main())
