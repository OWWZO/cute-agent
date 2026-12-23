import json
import re
import hashlib
from pathlib import Path
from types import SimpleNamespace

import pytest

from cute_tool.tool.e2b_session_sync import (
    SessionWorkspaceMirror,
    WorkspaceSyncError,
    load_sync_state,
    save_manifest,
)

_REMOTE_ROOT = "/home/user/workspace/sessions/mirror-session"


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

    def touch(self, path, data: bytes):
        previous = self.store.get(path)
        version = (previous[1] + 1) if previous else 1
        self.store[path] = [data, version]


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


def test_scope_change_skips_delete_sync(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "shared.md"
    target.write_text("shared", encoding="utf-8")
    sandbox = _FakeSandbox()

    root_mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        "session-root",
        owner_key="user:test",
        sandbox_id="sandbox-1",
        generation=1,
    )
    root_mirror.reconcile()
    sandbox.files.remove(f"/home/user/workspace/sessions/session-root/shared.md")

    child_mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        "sub_child",
        owner_key="user:test",
        sandbox_id="sandbox-1",
        generation=1,
    )
    result = child_mirror.reconcile()

    assert result.deletion_sync_enabled is False
    assert result.deleted_local == []
    assert target.is_file()
    assert any("scope changed" in warning for warning in result.warnings)


def test_scope_change_does_not_reuse_old_baseline_for_missing_local_files(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()

    root_mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        "session-root",
        owner_key="user:test",
        sandbox_id="sandbox-1",
        generation=1,
    )
    root_mirror.reconcile()
    root_only = workspace / "root-only.txt"
    root_only.write_text("root", encoding="utf-8")
    root_mirror = _mirror(workspace, sandbox)
    root_mirror.reconcile()
    root_only.unlink()

    child_mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        "sub_child",
        owner_key="user:test",
        sandbox_id="sandbox-1",
        generation=1,
    )
    result = child_mirror.reconcile()

    assert result.conflicts == []
    assert "root-only.txt" not in result.uploaded
    assert "root-only.txt" not in child_mirror.local_state()
    assert f"/home/user/workspace/sessions/sub_child/root-only.txt" not in sandbox.files.store


def test_manifest_without_scope_rebuilds_without_inferring_deletes(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "legacy.txt"
    target.write_text("legacy", encoding="utf-8")
    state_path = workspace / ".cute" / "e2b-sync.json"
    state_path.parent.mkdir()
    state_path.write_text(
        json.dumps(
            {
                "version": 1,
                "ownerKey": "user:test",
                "sandboxId": "sandbox-1",
                "generation": 1,
                "local": {"legacy.txt": {"size": 6, "mtimeNs": 1}},
                "remote": {"legacy.txt": {"size": 6, "mtimeNs": 1}},
            }
        ),
        encoding="utf-8",
    )

    result = _mirror(workspace, _FakeSandbox()).reconcile()

    assert result.deleted_local == []
    assert target.is_file()
    state, usable, warning = load_sync_state(workspace)
    assert usable
    assert warning == ""
    assert state.workspace_scope_id == "mirror-session"
    assert "legacy.txt" in state.local
    assert any("scope" in warning for warning in result.warnings)


def test_remote_delete_removes_local_file(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "tmp" / "remove-me.txt"
    target.parent.mkdir()
    target.write_text("remove", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()

    sandbox.files.remove(f"{_REMOTE_ROOT}/tmp/remove-me.txt")
    result = mirror.apply_remote_changes(before)

    assert result.deleted_local == ["tmp/remove-me.txt"]
    assert not target.exists()


def test_remote_delete_does_not_remove_local_input(tmp_path):
    workspace = tmp_path / "workspace"
    source = workspace / "input" / "source.csv"
    source.parent.mkdir(parents=True)
    source.write_text("a,1\n", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()

    result = mirror.apply_remote_changes(
        {"input/source.csv": (4, 1)}
    )

    assert result.ignored_deletes == ["input/source.csv"]
    assert source.is_file()


def test_remote_delete_with_concurrent_local_write_is_conflict(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("before", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()

    sandbox.files.remove(f"{_REMOTE_ROOT}/a.txt")
    target.write_text("local-edit", encoding="utf-8")
    result = mirror.apply_remote_changes(before)

    assert result.error_code() == "WORKSPACE_DELETE_CONFLICT"
    assert target.read_text(encoding="utf-8") == "local-edit"


def test_crash_after_remote_write_is_idempotent(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("before", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()

    sandbox.files.touch(f"{_REMOTE_ROOT}/a.txt", b"remote-new")
    target.write_text("remote-new", encoding="utf-8")
    result = _mirror(workspace, sandbox).reconcile()

    assert result.conflicts == []
    assert target.read_text(encoding="utf-8") == "remote-new"
    assert not result.uploaded


def test_same_content_without_snapshot_hash_is_not_conflict(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("before", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()

    sandbox.files.touch(f"{_REMOTE_ROOT}/a.txt", b"same-content")
    target.write_text("same-content", encoding="utf-8")
    result = mirror.apply_remote_changes(before)

    assert result.conflicts == []
    assert target.read_text(encoding="utf-8") == "same-content"


def test_remote_write_with_concurrent_local_delete_keeps_deletion(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("before", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()

    sandbox.files.touch(f"{_REMOTE_ROOT}/a.txt", b"remote-new")
    target.unlink()
    result = mirror.apply_remote_changes(before)

    assert result.conflicts == []
    assert any("after local deletion" in warning for warning in result.warnings)
    assert not target.exists()


def test_write_write_conflict_preserves_both_sides(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("before", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()

    sandbox.files.touch(f"{_REMOTE_ROOT}/a.txt", b"remote-complete")
    target.write_text("local-half", encoding="utf-8")
    result = mirror.apply_remote_changes(before)

    # 本地和远端同时修改时不允许任何一方自动覆盖；保留双方，交由上层显式处理。
    assert result.error_code() == "WORKSPACE_WRITE_CONFLICT"
    assert target.read_text(encoding="utf-8") == "local-half"
    assert sandbox.files.read(f"{_REMOTE_ROOT}/a.txt") == b"remote-complete"


def test_missing_manifest_does_not_push_local_over_remote(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    (workspace / "a.txt").write_text("local-old", encoding="utf-8")
    sandbox = _FakeSandbox()
    sandbox.files.touch(f"{_REMOTE_ROOT}/a.txt", b"remote-new")
    mirror = _mirror(workspace, sandbox)

    result = mirror.reconcile()

    assert sandbox.files.store[f"{_REMOTE_ROOT}/a.txt"][0] == b"remote-new"
    assert any("manifest has no baseline" in warning for warning in result.warnings)


def test_local_delete_is_pushed_to_remote(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "old.txt"
    target.write_text("old", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()

    target.unlink()
    result = _mirror(workspace, sandbox).reconcile()

    assert result.deleted_remote == ["old.txt"]
    assert f"{_REMOTE_ROOT}/old.txt" not in sandbox.files.store


def test_remote_delete_rejects_path_traversal(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()

    with pytest.raises(WorkspaceSyncError, match="unsafe workspace path"):
        mirror.apply_remote_changes({"../outside.txt": (1, 1)})

    assert not (tmp_path / "outside.txt").exists()


def test_corrupt_state_rebuilds_without_inferring_deletes(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    local = workspace / "local.txt"
    local.write_text("local", encoding="utf-8")
    stale_remote = f"{_REMOTE_ROOT}/stale.txt"
    sandbox = _FakeSandbox()
    sandbox.files.touch(stale_remote, b"stale")
    state_path = workspace / ".cute" / "e2b-sync.json"
    state_path.parent.mkdir()
    state_path.write_text("{broken", encoding="utf-8")

    result = _mirror(workspace, sandbox).reconcile()

    assert result.deleted_local == []
    assert result.deleted_remote == []
    assert local.is_file()
    assert stale_remote in sandbox.files.store
    assert any("unreadable" in warning for warning in result.warnings)


def test_state_v1_is_readable_as_local_baseline(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    state_path = workspace / ".cute" / "e2b-sync.json"
    state_path.parent.mkdir()
    state_path.write_text(
        json.dumps(
            {
                "ownerKey": "user:test",
                "sandboxId": "sandbox-1",
                "generation": 1,
                "files": {
                    "a.txt": {"size": 1, "mtimeNs": 2, "sha256": "abc"}
                },
            }
        ),
        encoding="utf-8",
    )

    state, usable, warning = load_sync_state(workspace)

    assert usable
    assert warning == ""
    assert state.version == 1
    assert state.local["a.txt"].sha256 == "abc"


def test_new_sandbox_generation_does_not_infer_remote_deletes(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    local = workspace / "a.txt"
    local.write_text("a", encoding="utf-8")
    sandbox = _FakeSandbox()
    old = _mirror(workspace, sandbox, generation=1)
    old.reconcile()
    save_manifest(workspace, old._state)
    sandbox.files.remove(f"{_REMOTE_ROOT}/a.txt")

    result = _mirror(workspace, sandbox, generation=2).reconcile()

    assert result.deleted_local == []
    assert local.is_file()
    assert f"{_REMOTE_ROOT}/a.txt" in sandbox.files.store


def test_deletion_sync_can_be_temporarily_disabled(tmp_path, monkeypatch):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("a", encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    monkeypatch.setenv("E2B_WORKSPACE_DELETE_SYNC_ENABLED", "false")
    mirror.reconcile()
    before = mirror.snapshot_remote()

    sandbox.files.remove(f"{_REMOTE_ROOT}/a.txt")
    result = mirror.apply_remote_changes(before)

    assert result.deletion_sync_enabled is False
    assert result.ignored_deletes == ["a.txt"]
    assert target.is_file()


def test_old_manifest_hash_does_not_force_reupload(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "a.txt"
    target.write_text("hello", encoding="utf-8")
    sandbox = _FakeSandbox()
    _mirror(workspace, sandbox).reconcile()

    state, _, _ = load_sync_state(workspace)
    state.local["a.txt"].sha256 = hashlib.sha256(b"hello").hexdigest()
    save_manifest(workspace, state)

    result = _mirror(workspace, sandbox).reconcile()

    assert result.uploaded == []
    assert not result.conflicts


def test_reconcile_does_not_rescan_workspace_repeatedly(tmp_path, monkeypatch):
    from cute_tool.tool import e2b_session_sync as sync

    workspace = tmp_path / "workspace"
    workspace.mkdir()
    (workspace / "a.txt").write_text("a", encoding="utf-8")
    sandbox = _FakeSandbox()
    counts = {"local": 0, "remote": 0}
    real_local = sync.snapshot_local_files
    real_remote = sync.snapshot_remote_files

    def counting_local(*args, **kwargs):
        counts["local"] += 1
        return real_local(*args, **kwargs)

    def counting_remote(*args, **kwargs):
        counts["remote"] += 1
        return real_remote(*args, **kwargs)

    monkeypatch.setattr(sync, "snapshot_local_files", counting_local)
    monkeypatch.setattr(sync, "snapshot_remote_files", counting_remote)

    _mirror(workspace, sandbox).reconcile()
    assert counts["local"] <= 2
    assert counts["remote"] <= 2

    counts.update(local=0, remote=0)
    result = _mirror(workspace, sandbox).reconcile()
    assert result.uploaded == []
    assert counts["local"] <= 2
    assert counts["remote"] <= 2


def test_empty_remote_snapshot_does_not_delete_entire_local_baseline(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    baseline_files = {
        "AUTHORS": "authors",
        "django/__init__.py": "VERSION = 1\n",
        "tests/runtests.py": "def main():\n    return 0\n",
    }
    for rel, content in baseline_files.items():
        target = workspace / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()
    assert set(before) == set(baseline_files)

    # 远端在一次执行后突然枚举为空：这可能是挂载/沙箱故障，第一次不能据此
    # 推断用户删除了整个 baseline。降级为 partial + pending_retry（不再
    # WORKSPACE_SYNC_FAILED 失败关闭），本地保留，pending 落盘等第二次确认。
    sandbox.files.store.clear()
    result = mirror.apply_remote_changes(before)

    assert result.deleted_local == []
    assert result.conflicts == []
    assert sorted(result.pending_retry) == sorted(baseline_files)
    payload = result.to_workspace_sync()
    assert payload["status"] == "partial"
    assert sorted(payload["pendingRetry"]) == sorted(baseline_files)
    assert "errorCode" not in payload
    warning = " ".join(result.warnings)
    assert "3 managed files missing" in warning
    assert "check 1/2" in warning
    assert "run one more command" in warning
    for rel, content in baseline_files.items():
        assert (workspace / rel).read_text(encoding="utf-8") == content
    state = load_sync_state(workspace)[0]
    assert state.pending_empty_remote_count == 1
    assert sorted(state.pending_empty_remote_files) == sorted(baseline_files)


def _baseline_workspace(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    baseline_files = {
        "AUTHORS": "authors",
        "django/__init__.py": "VERSION = 1\n",
        "tests/runtests.py": "def main():\n    return 0\n",
    }
    for rel, content in baseline_files.items():
        target = workspace / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
    sandbox = _FakeSandbox()
    mirror = _mirror(workspace, sandbox)
    mirror.reconcile()
    before = mirror.snapshot_remote()
    assert set(before) == set(baseline_files)
    return workspace, baseline_files, sandbox, mirror, before


def test_legit_full_tree_delete_confirmed_on_second_empty_apply(tmp_path):
    workspace, baseline_files, sandbox, mirror, before = _baseline_workspace(tmp_path)

    # 用户合法删光远端：第一次空快照只挂 pending，本地不删。
    sandbox.files.store.clear()
    first = mirror.apply_remote_changes(before)
    assert first.deleted_local == []
    assert sorted(first.pending_retry) == sorted(baseline_files)
    for rel in baseline_files:
        assert (workspace / rel).is_file()

    # 连续第二次空快照确认删光：本地 baseline 全部删除，pending 清除。
    second = mirror.apply_remote_changes(before)
    assert sorted(second.deleted_local) == sorted(baseline_files)
    assert second.conflicts == []
    assert "2 consecutive" in " ".join(second.warnings)
    for rel in baseline_files:
        assert not (workspace / rel).exists()
    state = load_sync_state(workspace)[0]
    assert state.pending_empty_remote_count == 0
    assert state.pending_empty_remote_files == []


def test_legit_full_tree_delete_confirmed_on_next_reconcile(tmp_path):
    workspace, baseline_files, sandbox, mirror, before = _baseline_workspace(tmp_path)

    sandbox.files.store.clear()
    first = mirror.apply_remote_changes(before)
    assert first.deleted_local == []

    # 下一次命令的 reconcile 是第二次空快照检查：确认删光，不回推复活。
    result = _mirror(workspace, sandbox).reconcile()
    assert sorted(result.deleted_local) == sorted(baseline_files)
    assert result.uploaded == []
    assert "2 consecutive" in " ".join(result.warnings)
    for rel in baseline_files:
        assert not (workspace / rel).exists()
    assert sandbox.files.store == {}
    state = load_sync_state(workspace)[0]
    assert state.pending_empty_remote_count == 0


def test_transient_empty_snapshot_recovers_and_cancels_pending(tmp_path):
    workspace, baseline_files, sandbox, mirror, before = _baseline_workspace(tmp_path)
    remote_copy = dict(sandbox.files.store)

    # 瞬时故障：远端枚举为空，第一次只挂 pending。
    sandbox.files.store.clear()
    first = mirror.apply_remote_changes(before)
    assert first.deleted_local == []
    assert sorted(first.pending_retry) == sorted(baseline_files)

    # 远端恢复：下一次 reconcile 看到文件回来，取消待确认删除，本地原样。
    sandbox.files.store.update(remote_copy)
    result = _mirror(workspace, sandbox).reconcile()
    assert result.deleted_local == []
    assert "cancelled pending full-tree deletion" in " ".join(result.warnings)
    for rel, content in baseline_files.items():
        assert (workspace / rel).read_text(encoding="utf-8") == content
    state = load_sync_state(workspace)[0]
    assert state.pending_empty_remote_count == 0
    assert state.pending_empty_remote_files == []


def test_reconcile_fails_when_uploaded_baseline_is_not_visible_remotely(tmp_path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    target = workspace / "django" / "__init__.py"
    target.parent.mkdir()
    target.write_text("VERSION = 1\n", encoding="utf-8")
    sandbox = _FakeSandbox()
    # 上传接口返回成功，但远端快照仍为空：必须失败关闭，不能保存一份
    # “本地有、远端空”的可信基线。
    sandbox.files.write_files = lambda files, **kwargs: None
    mirror = _mirror(workspace, sandbox)

    with pytest.raises(WorkspaceSyncError) as excinfo:
        mirror.reconcile()

    assert excinfo.value.code == "WORKSPACE_SYNC_FAILED"
    assert target.is_file()
