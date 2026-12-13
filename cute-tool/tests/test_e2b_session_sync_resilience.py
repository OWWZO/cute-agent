import json
import re
import threading
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

from cute_tool.tool import e2b_session_sync as sync
from cute_tool.tool.e2b_session_sync import (
    FileFingerprint,
    SessionWorkspaceMirror,
    SyncResult,
    SyncState,
    _write_local_atomic,
    load_sync_state,
    merge_manifest,
)


class _FakeFiles:
    def __init__(self):
        self.store: dict[str, list] = {}

    def write_files(self, files, **kwargs):
        for item in files:
            data = item["data"]
            raw = data.encode("utf-8") if isinstance(data, str) else bytes(data)
            previous = self.store.get(item["path"])
            version = (previous[1] + 1) if previous else 1
            self.store[item["path"]] = [raw, version]

    def read(self, path, format=None):
        return self.store[path][0]

    def remove(self, path):
        self.store.pop(path, None)


class _FakeCommands:
    def __init__(self, files):
        self.files = files

    def run(self, command, cwd=None, timeout=None):
        if "__SESSION_SNAPSHOT__" not in command:
            return SimpleNamespace(exit_code=0, stdout="", stderr="")
        match = re.search(
            r"(/home/user/workspace/sessions/[A-Za-z0-9._-]+)", command
        )
        root = match.group(1).rstrip("/") if match else ""
        files = {}
        for path, (data, version) in self.files.store.items():
            prefix = f"{root}/"
            if not path.startswith(prefix):
                continue
            rel = path[len(prefix) :]
            if (
                not rel
                or rel.startswith("input/")
                or rel.startswith("skills/")
                or any(part.startswith(".") for part in rel.split("/"))
            ):
                continue
            files[rel] = [len(data), version]
        return SimpleNamespace(
            exit_code=0,
            stdout="__SESSION_SNAPSHOT__" + json.dumps(files) + "\n",
            stderr="",
        )


class _FakeSandbox:
    def __init__(self):
        self.files = _FakeFiles()
        self.commands = _FakeCommands(self.files)


def _mirror(workspace: Path, sandbox: _FakeSandbox, generation=1):
    return SessionWorkspaceMirror(
        sandbox,
        workspace,
        "mirror-session",
        owner_key="user:test",
        sandbox_id="sandbox-1",
        generation=generation,
    )


def test_write_local_atomic_retries_until_handle_released(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "report.json"
    target.write_text("old", encoding="utf-8")

    holder = open(target, "rb")
    released = threading.Event()

    def release_later():
        time.sleep(0.2)
        try:
            holder.close()
        finally:
            released.set()

    thread = threading.Thread(target=release_later)
    thread.start()
    try:
        _write_local_atomic(workspace, "report.json", b'{"ok":true}')
    finally:
        thread.join()

    assert released.is_set()
    assert target.read_text(encoding="utf-8") == '{"ok":true}'


def test_write_local_atomic_raises_when_handle_never_releases(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "report.json"
    target.write_text("old", encoding="utf-8")

    holder = open(target, "rb")
    try:
        with pytest.raises(PermissionError):
            _write_local_atomic(workspace, "report.json", b"new")
    finally:
        holder.close()

    assert target.read_text(encoding="utf-8") == "old"


def test_merge_manifest_keeps_both_parallel_updates(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    save = lambda rel: merge_manifest(
        workspace,
        local={rel: FileFingerprint(1, 1, "h")},
        remote={rel: (1, 1)},
    )

    threads = [
        threading.Thread(target=save, args=(f"file-{index}.txt",))
        for index in range(8)
    ]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    state, _, _ = load_sync_state(workspace)
    for index in range(8):
        rel = f"file-{index}.txt"
        assert rel in state.local
        assert rel in state.remote


def test_recovery_download_failure_becomes_warning_and_pending(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    state = SyncState(remote={"report.json": (10, 10)})
    result = SyncResult()

    def boom(*args, **kwargs):
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "_read_remote_file", boom)

    mirror._recover_remote_changes(
        state, {}, {"report.json": (12, 12)}, result
    )

    assert result.conflicts == []
    assert "report.json" in result.pending_retry
    assert any("recovery download pending" in item for item in result.warnings)
    # 旧基线保留 → 下一次仍会把它识别为远端变化并重试。
    assert state.remote["report.json"] == (10, 10)


def test_reconcile_with_failed_recovery_returns_partial(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _mirror(workspace, sandbox).reconcile()
    sandbox.files.store["/home/user/workspace/sessions/mirror-session/report.json"] = [
        b"remote",
        1,
    ]

    def boom(*args, **kwargs):
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "_read_remote_file", boom)

    result = _mirror(workspace, sandbox).reconcile()

    assert result.conflicts == []
    assert "report.json" in result.pending_retry
    assert result.to_workspace_sync()["status"] == "partial"


def test_pending_baseline_is_retried_on_next_reconcile(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _mirror(workspace, sandbox).reconcile()
    sandbox.files.store["/home/user/workspace/sessions/mirror-session/report.json"] = [
        b"remote",
        1,
    ]

    def boom(*args, **kwargs):
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "_read_remote_file", boom)
    first = _mirror(workspace, sandbox).reconcile()
    assert "report.json" in first.pending_retry
    assert not (workspace / "report.json").exists()

    monkeypatch.undo()
    second = _mirror(workspace, sandbox).reconcile()

    assert second.conflicts == []
    assert "report.json" in second.downloaded
    assert (workspace / "report.json").read_bytes() == b"remote"
