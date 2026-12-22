import hashlib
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
    download_remote_file_to_path,
    load_sync_state,
    merge_manifest,
)


class _FakeFiles:
    def __init__(self):
        self.store: dict[str, list] = {}

    def write_files(self, files, **kwargs):
        for item in files:
            data = item["data"]
            if isinstance(data, str):
                raw = data.encode("utf-8")
            elif isinstance(data, (bytes, bytearray)):
                raw = bytes(data)
            else:
                raw = b"".join(data)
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


def test_reconcile_uses_stream_upload_for_large_file(tmp_path, monkeypatch):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    payload = b"x" * (1024 * 1024 + 17)
    (workspace / "large.bin").write_bytes(payload)
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    observed = {}

    def fake_write_files(files_api, files, *, label):
        observed["label"] = label
        observed["items"] = files
        for item in files:
            data = item["data"]
            raw = b"".join(data) if not isinstance(data, (bytes, bytearray)) else bytes(data)
            files_api.files.store[item["path"]] = [raw, 1]

    monkeypatch.setattr(sync, "write_files", fake_write_files)

    result = mirror.reconcile()

    assert observed["label"] == "session_sync"
    assert len(observed["items"]) == 1
    uploaded = observed["items"][0]["data"]
    assert not isinstance(uploaded, (bytes, bytearray))
    assert sum(len(chunk) for chunk in uploaded) == len(payload)
    assert result.uploaded == ["large.bin"]


def test_large_upload_stream_is_repeatable_for_retry(tmp_path, monkeypatch):
    from cute_tool.tool import e2b_file_upload

    workspace = tmp_path / "workspace"
    workspace.mkdir()
    payload = b"x" * (600_000 + 3)
    (workspace / "large.bin").write_bytes(payload)
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    attempts = []
    original_write_files = sandbox.files.write_files

    def flaky_write_files(files, **kwargs):
        attempts.append([item["path"] for item in files])
        if len(attempts) == 1:
            raise OSError("connection reset")
        return original_write_files(files, **kwargs)

    monkeypatch.setenv("E2B_FILE_UPLOAD_MAX_BYTES", "512000")
    monkeypatch.setattr(e2b_file_upload.time, "sleep", lambda _: None)
    monkeypatch.setattr(sandbox.files, "write_files", flaky_write_files)

    result = mirror.reconcile()

    assert result.uploaded == ["large.bin"]
    assert attempts == [
        ["/home/user/workspace/sessions/mirror-session/large.bin"],
        ["/home/user/workspace/sessions/mirror-session/large.bin"],
    ]
    assert sandbox.files.store["/home/user/workspace/sessions/mirror-session/large.bin"][0] == payload


def test_small_files_stay_in_batches_and_large_file_is_isolated(tmp_path, monkeypatch):
    from cute_tool.tool import e2b_file_upload

    workspace = tmp_path / "workspace"
    workspace.mkdir()
    (workspace / "a.bin").write_bytes(b"a" * 200_000)
    (workspace / "b.bin").write_bytes(b"b" * 200_000)
    (workspace / "large.bin").write_bytes(b"c" * 600_000)
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    calls = []
    original_write_files = sandbox.files.write_files

    def fake_write_files(files, **kwargs):
        calls.append([Path(item["path"]).name for item in files])
        return original_write_files(files, **kwargs)

    monkeypatch.setenv("E2B_FILE_UPLOAD_MAX_BYTES", "512000")
    monkeypatch.setattr(sandbox.files, "write_files", fake_write_files)

    mirror.reconcile()

    assert calls == [["a.bin", "b.bin"], ["large.bin"]]


def test_remote_download_uses_stream_reader(tmp_path):
    class StreamFiles(_FakeFiles):
        def __init__(self):
            super().__init__()
            self.stream_calls = []

        def read(self, path, format=None, **kwargs):
            if format == "stream":
                self.stream_calls.append((path, kwargs))
                data = self.store[path][0]
                return iter(data[index : index + 8192] for index in range(0, len(data), 8192))
            return super().read(path, format=format)

    sandbox = _FakeSandbox()
    sandbox.files = StreamFiles()
    remote_path = "/home/user/workspace/sessions/mirror-session/report.txt"
    payload = b"streamed"
    sandbox.files.store[remote_path] = [payload, 1]
    target = tmp_path / "report.txt"

    path, size, digest = download_remote_file_to_path(
        sandbox,
        remote_path,
        target,
        expected_size=len(payload),
        expected_hash=hashlib.sha256(payload).hexdigest(),
    )

    assert path == target
    assert target.read_bytes() == payload
    assert size == len(payload)
    assert digest == hashlib.sha256(payload).hexdigest()
    assert sandbox.files.stream_calls == [(remote_path, {"request_timeout": 300.0})]
    assert list(tmp_path.glob(".cute-sync-*")) == []


def test_remote_download_requires_stream_api_without_bytes_fallback(tmp_path):
    class StreamUnsupportedFiles(_FakeFiles):
        def __init__(self):
            super().__init__()
            self.formats = []

        def read(self, path, format=None, **kwargs):
            self.formats.append(format)
            if format == "stream":
                raise TypeError("stream unsupported")
            return super().read(path, format=format)

    sandbox = _FakeSandbox()
    sandbox.files = StreamUnsupportedFiles()
    remote_path = "/home/user/workspace/sessions/mirror-session/report.txt"
    sandbox.files.store[remote_path] = [b"bytes-fallback", 1]

    with pytest.raises(RuntimeError, match="format='stream'"):
        download_remote_file_to_path(sandbox, remote_path, tmp_path / "report.txt")
    assert sandbox.files.formats == ["stream", "stream"]


def test_stream_download_atomic_retries_until_handle_released(tmp_path):
    class StreamFiles:
        def read(self, path, format=None, **kwargs):
            return iter([b'{"ok":true}'])

    sandbox = SimpleNamespace(files=StreamFiles())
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
        download_remote_file_to_path(sandbox, "/remote/report.json", target)
    finally:
        thread.join()

    assert released.is_set()
    assert target.read_text(encoding="utf-8") == '{"ok":true}'


def test_stream_download_raises_when_handle_never_releases(tmp_path):
    class StreamFiles:
        def read(self, path, format=None, **kwargs):
            return iter([b"new"])

    sandbox = SimpleNamespace(files=StreamFiles())
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "report.json"
    target.write_text("old", encoding="utf-8")

    holder = open(target, "rb")
    try:
        with pytest.raises(PermissionError):
            download_remote_file_to_path(sandbox, "/remote/report.json", target)
    finally:
        holder.close()

    assert target.read_text(encoding="utf-8") == "old"


@pytest.mark.parametrize(
    ("expected_size", "expected_hash"),
    [
        (999, None),
        (4, "0" * 64),
    ],
)
def test_stream_download_mismatch_preserves_old_file(
    tmp_path, expected_size, expected_hash
):
    class StreamFiles:
        def read(self, path, format=None, **kwargs):
            return iter([b"data"])

    sandbox = SimpleNamespace(files=StreamFiles())
    target = tmp_path / "report.txt"
    target.write_bytes(b"old")

    with pytest.raises(RuntimeError, match="mismatch"):
        download_remote_file_to_path(
            sandbox,
            "/remote/report.txt",
            target,
            expected_size=expected_size,
            expected_hash=expected_hash,
        )

    assert target.read_bytes() == b"old"
    assert list(tmp_path.glob(".cute-sync-*")) == []


def test_stream_download_closes_stream_when_iteration_fails(tmp_path):
    class BrokenStream:
        closed = False

        def __iter__(self):
            yield b"partial"
            raise OSError("stream broke")

        def close(self):
            self.closed = True

    stream = BrokenStream()
    sandbox = SimpleNamespace(
        files=SimpleNamespace(read=lambda *args, **kwargs: stream)
    )
    target = tmp_path / "report.txt"
    target.write_bytes(b"old")

    with pytest.raises(OSError, match="stream broke"):
        download_remote_file_to_path(sandbox, "/remote/report.txt", target)

    assert stream.closed is True
    assert target.read_bytes() == b"old"
    assert list(tmp_path.glob(".cute-sync-*")) == []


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

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)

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

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)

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

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)
    first = _mirror(workspace, sandbox).reconcile()
    assert "report.json" in first.pending_retry
    assert not (workspace / "report.json").exists()

    monkeypatch.undo()
    second = _mirror(workspace, sandbox).reconcile()

    assert second.conflicts == []
    assert "report.json" in second.downloaded
    assert (workspace / "report.json").read_bytes() == b"remote"


def _seed_remote_report(workspace, sandbox):
    _mirror(workspace, sandbox).reconcile()
    sandbox.files.store["/home/user/workspace/sessions/mirror-session/report.json"] = [
        b"remote",
        1,
    ]


def test_quarantine_after_three_failures_then_skips(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _seed_remote_report(workspace, sandbox)
    calls = []

    def boom(*args, **kwargs):
        calls.append(1)
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)
    for attempt in (1, 2, 3):
        result = _mirror(workspace, sandbox).reconcile()
        assert "report.json" in result.pending_retry
        state, _, _ = load_sync_state(workspace)
        assert state.failed["report.json"].attempts == attempt
    assert len(calls) == 3
    # 第 3 次失败进入隔离：结果明确报出，退避 60s。
    assert result.quarantined == ["report.json"]
    payload = result.to_workspace_sync()
    assert payload["status"] == "partial"
    assert payload["quarantined"] == ["report.json"]
    assert payload["retryAfterMs"] == 60_000
    assert any("quarantined for 60s" in item for item in result.warnings)

    # 隔离期内不再重试下载，但仍明确报出被隔离文件和原因。
    skipped = _mirror(workspace, sandbox).reconcile()
    assert len(calls) == 3
    assert skipped.quarantined == ["report.json"]
    assert any("quarantined report.json" in item for item in skipped.warnings)
    assert skipped.to_workspace_sync()["retryAfterMs"] > 0


def test_quarantine_expires_and_success_clears(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _seed_remote_report(workspace, sandbox)

    def boom(*args, **kwargs):
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)
    for _ in range(3):
        _mirror(workspace, sandbox).reconcile()
    state, _, _ = load_sync_state(workspace)
    assert "report.json" in state.failed

    # 隔离到期（把下次重试时间拨到过去）后重试，成功即清除记录。
    entry = state.failed["report.json"]
    entry.next_retry_at_ms = 0
    sync.save_manifest(workspace, state)
    monkeypatch.undo()
    result = _mirror(workspace, sandbox).reconcile()
    assert "report.json" in result.downloaded
    assert (workspace / "report.json").read_bytes() == b"remote"
    state, _, _ = load_sync_state(workspace)
    assert "report.json" not in state.failed


def test_quarantine_backoff_escalates(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _seed_remote_report(workspace, sandbox)

    def boom(*args, **kwargs):
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)
    expected = {3: 60_000, 4: 300_000, 5: 900_000, 6: 3_600_000, 7: 3_600_000}
    for attempt in range(1, 8):
        result = _mirror(workspace, sandbox).reconcile()
        if attempt in expected:
            assert result.quarantine_retry_after_ms == expected[attempt]
            # 拨到期，允许下一轮继续失败累加。
            state, _, _ = load_sync_state(workspace)
            state.failed["report.json"].next_retry_at_ms = 0
            sync.save_manifest(workspace, state)


def test_quarantine_reset_when_remote_content_changes(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _seed_remote_report(workspace, sandbox)
    calls = []

    def boom(*args, **kwargs):
        calls.append(1)
        raise OSError("file is busy")

    monkeypatch.setattr(sync, "download_remote_file_to_path", boom)
    for _ in range(3):
        _mirror(workspace, sandbox).reconcile()
    assert len(calls) == 3

    # 远端内容变了（新版本）：隔离作废，立即重试，计数从 1 重新算。
    sandbox.files.store["/home/user/workspace/sessions/mirror-session/report.json"] = [
        b"remote-v2-longer",
        2,
    ]
    result = _mirror(workspace, sandbox).reconcile()
    assert len(calls) == 4
    assert result.quarantined == []
    state, _, _ = load_sync_state(workspace)
    assert state.failed["report.json"].attempts == 1


def test_quarantine_does_not_block_other_files(monkeypatch, tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    _seed_remote_report(workspace, sandbox)
    sandbox.files.store["/home/user/workspace/sessions/mirror-session/ok.txt"] = [
        b"fine",
        1,
    ]
    original = sync.download_remote_file_to_path

    def flaky(sandbox_arg, remote_path, target, **kwargs):
        if remote_path.endswith("report.json"):
            raise OSError("file is busy")
        return original(sandbox_arg, remote_path, target, **kwargs)

    monkeypatch.setattr(sync, "download_remote_file_to_path", flaky)
    for _ in range(3):
        result = _mirror(workspace, sandbox).reconcile()
    assert result.quarantined == ["report.json"]
    assert (workspace / "ok.txt").read_bytes() == b"fine"


def test_old_manifest_without_failed_field_loads(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    manifest_path = sync.fingerprint_path(workspace)
    manifest_path.parent.mkdir(parents=True)
    manifest_path.write_text(
        json.dumps(
            {
                "version": 2,
                "workspaceScopeId": "mirror-session",
                "local": {"a.txt": {"size": 1, "mtimeNs": 2, "sha256": ""}},
                "remote": {"a.txt": {"size": 1, "mtimeNs": 2}},
            }
        ),
        encoding="utf-8",
    )
    state, usable, warning = load_sync_state(workspace)
    assert usable and warning == ""
    assert state.failed == {}
    # 保存后带上 failed 字段且可再读回。
    state.failed["a.txt"] = sync.FailedSyncEntry(
        attempts=3, next_retry_at_ms=123, code="X", message="busy",
        remote_size=1, remote_mtime_ns=2,
    )
    sync.save_manifest(workspace, state)
    reloaded, _, _ = load_sync_state(workspace)
    assert reloaded.failed["a.txt"].attempts == 3
    assert reloaded.failed["a.txt"].next_retry_at_ms == 123
