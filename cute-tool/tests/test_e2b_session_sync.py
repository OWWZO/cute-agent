import shlex
import threading
from types import SimpleNamespace

import pytest

from cute_tool.tool.e2b_session_sync import (
    SyncState,
    WorkspaceSyncError,
    load_sync_state,
    mkdir_remote,
    save_manifest,
    snapshot_local_files,
    snapshot_remote_files,
)


class _Commands:
    def __init__(self, stdout="", exit_code=0):
        self.stdout = stdout
        self.exit_code = exit_code
        self.calls = []

    def run(self, command, cwd=None, timeout=None):
        self.calls.append((command, cwd, timeout))
        return SimpleNamespace(
            exit_code=self.exit_code,
            stdout=self.stdout,
            stderr="",
        )


class _Sandbox:
    def __init__(self, commands):
        self.commands = commands
        self.run_code_calls = 0

    def run_code(self, *_args, **_kwargs):
        self.run_code_calls += 1
        raise AssertionError("workspace sync must not call run_code")


def test_snapshot_uses_python_cli_and_parses_file_signatures():
    commands = _Commands('__SESSION_SNAPSHOT__{"report.txt":[12,34]}\n')
    sandbox = _Sandbox(commands)

    result = snapshot_remote_files(sandbox, "/workspace/session")

    assert result == {"report.txt": (12, 34)}
    assert commands.calls[0][0].startswith("python -c ")
    assert "Path('/workspace/session')" in shlex.split(commands.calls[0][0])[2]
    assert "__last_source__.py" in commands.calls[0][0]
    assert sandbox.run_code_calls == 0


def test_local_snapshot_excludes_code_execution_transient_source(tmp_path):
    (tmp_path / "__last_source__.py").write_text("print('transient')", encoding="utf-8")
    (tmp_path / "user_module.py").write_text("VALUE = 1\n", encoding="utf-8")

    result = snapshot_local_files(tmp_path)

    assert "user_module.py" in result
    assert "__last_source__.py" not in result


def test_manifest_survives_concurrent_writes(tmp_path):
    def writer(owner):
        for _ in range(20):
            save_manifest(
                tmp_path,
                SyncState(owner_key=owner, sandbox_id="sandbox-1", generation=1),
            )

    threads = [
        threading.Thread(target=writer, args=(f"owner-{index}",))
        for index in range(4)
    ]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    _state, usable, warning = load_sync_state(tmp_path)
    assert usable is True
    assert warning == ""
    assert list((tmp_path / ".cute").glob("*.tmp")) == []


def test_local_snapshot_skips_hashing_by_default(tmp_path, monkeypatch):
    from cute_tool.tool import e2b_session_sync

    (tmp_path / "data.csv").write_text("a,b\n1,2\n", encoding="utf-8")
    monkeypatch.setattr(
        e2b_session_sync,
        "file_sha256",
        lambda _path: pytest.fail("default snapshot must not hash"),
    )

    result = snapshot_local_files(tmp_path)

    assert result["data.csv"].sha256 == ""


def test_local_snapshot_hashes_in_strict_mode(tmp_path, monkeypatch):
    (tmp_path / "data.csv").write_text("a,b\n1,2\n", encoding="utf-8")
    monkeypatch.setenv("E2B_SYNC_HASH_ON_MISMATCH", "true")

    result = snapshot_local_files(tmp_path)

    assert result["data.csv"].sha256


def test_oversized_workspace_file_fails_loudly(tmp_path, monkeypatch):
    monkeypatch.setenv("E2B_SYNC_MAX_FILE_BYTES", str(1024 * 1024))
    (tmp_path / "big.csv").write_bytes(b"x" * (2 * 1024 * 1024))

    with pytest.raises(WorkspaceSyncError) as excinfo:
        snapshot_local_files(tmp_path)

    message = str(excinfo.value)
    assert excinfo.value.code == "WORKSPACE_FILE_TOO_LARGE"
    assert "big.csv" in message
    assert "2.0 MB" in message
    assert "1 MB" in message
    assert "split" in message


def test_snapshot_fails_without_commands_api():
    sandbox = SimpleNamespace(run_code=lambda *_args, **_kwargs: None)

    with pytest.raises(RuntimeError, match="commands.run"):
        snapshot_remote_files(sandbox, "/workspace/session")


def test_mkdir_requires_commands_api_without_run_code_fallback():
    sandbox = SimpleNamespace(
        run_code=lambda *_args, **_kwargs: pytest.fail("run_code")
    )

    with pytest.raises(RuntimeError, match="commands.run"):
        mkdir_remote(sandbox, "/workspace/session")


def test_mkdir_reports_shell_failure():
    sandbox = _Sandbox(_Commands(exit_code=1))

    with pytest.raises(RuntimeError, match="mkdir failed"):
        mkdir_remote(sandbox, "/workspace/session")
