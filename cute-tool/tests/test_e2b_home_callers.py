# -*- coding: utf-8 -*-
"""阶段 4 步骤 6：三处调用方切换 HomeMirror 的验收用例。

bash / code_execution backend / shell _SessionWorkspace 共用同一
Home：两会话同 owner 交替执行互见文件；visitor 回退旧镜像由既有
测试覆盖，这里只测 Home 路径与身份/删除同步判定。
"""
import hashlib
from pathlib import Path
from types import SimpleNamespace

import pytest

from cute_tool.home.store import HomeStore
from cute_tool.tool import bash_sandbox
from cute_tool.tool.e2b_home_sync import (
    extract_tmp_references,
    resolve_home_cwd,
    require_home_identity,
    resolve_home_identity,
)
from cute_tool.tool.e2b_home_watcher import remote_home_root, stop_watcher
from cute_tool.tool.shell_process_cleanup import record_remote_root
from cute_tool.tool.shell_session import _SessionWorkspace
from cute_tool.tool.user_sandbox_manager import (
    UserSandboxManager,
    reset_user_sandbox_manager,
)
from cute_tool.util.workspace_roots import allowed_workspace_roots
from tests.fake_e2b import FakeE2BSandbox

WORKDIR = "/home/user/workspace"
REMOTE_HOME = remote_home_root(WORKDIR)
OWNER_KEY = "user:u1"


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


@pytest.fixture()
def home_env(tmp_path):
    """home-data/u1/home 布局 + 真文件系统假沙箱 + 真 manager。"""
    home = tmp_path / "home-data" / "u1" / "home"
    (home / "workspace").mkdir(parents=True)
    sandbox = FakeE2BSandbox(sandbox_id="sb-home")
    manager = UserSandboxManager(
        db_path=str(tmp_path / "sandbox.db"),
        create_fn=lambda *a, **k: sandbox,
        connect_fn=lambda sandbox_id, **k: sandbox,
        pause_fn=lambda value, keep_memory: True,
        start_reaper=False,
    )
    reset_user_sandbox_manager(manager)
    yield SimpleNamespace(
        tmp=tmp_path, home=home, sandbox=sandbox, manager=manager
    )
    stop_watcher(sandbox, WORKDIR)
    sandbox.close()
    manager.shutdown()
    reset_user_sandbox_manager(None)


def write_home(env, rel: str, data: bytes, *, record=True, session="s1"):
    path = env.home.joinpath(*rel.split("/"))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    if record:
        store = HomeStore(env.tmp / "home-data" / ".cute" / "home.db")
        try:
            store.record_upsert(
                "u1",
                rel,
                size=len(data),
                mtime_ns=path.stat().st_mtime_ns,
                file_hash=_sha(data),
                source_session_id=session,
            )
        finally:
            store.close()
    return path


def exec_bash(env, session, command, lib_root=None):
    produced: list[Path] = []
    result = bash_sandbox._exec_e2b(
        session,
        command,
        env.home,
        lib_root,
        set(),
        30,
        64000,
        produced,
        owner_key=OWNER_KEY,
    )
    return result, produced


# ---- 身份解析 -------------------------------------------------------


def test_identity_double_check(tmp_path):
    home = tmp_path / "home-data" / "u1" / "home"
    home.mkdir(parents=True)
    identity = resolve_home_identity(home, "user:u1")
    assert identity is not None
    assert identity.owner_id == "u1"
    assert identity.home_dir == home.resolve()
    assert identity.cwd_rel == ""
    assert identity.db_path.name == "home.db"

    nested = resolve_home_identity(home / "workspace" / "projects" / "x", "u1")
    assert nested is not None
    assert nested.cwd_rel == "workspace/projects/x"
    assert nested.home_dir == home.resolve()

    with pytest.raises(ValueError, match="mismatch"):
        resolve_home_identity(home, "user:other")
    with pytest.raises(ValueError, match="no matching Home identity"):
        resolve_home_identity(home, "visitor:anonymous")
    assert resolve_home_identity(tmp_path / "skilloutput" / "s1", "user:u1") is None
    assert resolve_home_identity(tmp_path / "ws", "visitor:anonymous") is None
    # 执行入口拒绝无 Home 身份，不回退旧会话镜像
    with pytest.raises(ValueError, match="not a shared Home"):
        require_home_identity(tmp_path / "skilloutput" / "s1", "user:u1")
    with pytest.raises(ValueError, match="not a shared Home"):
        require_home_identity(tmp_path / "ws", "visitor:anonymous")


def test_extract_tmp_references():
    text = (
        "python ../.cute/tmp/sess-1/tool.py --in .cute/tmp/sess-1/data.csv; "
        "cat '.cute\\tmp\\sess_2\\note.txt' && ls .cute/tmp && echo .cute/tmp/sess-1"
    )
    assert extract_tmp_references(text) == [
        ".cute/tmp/sess-1/tool.py",
        ".cute/tmp/sess-1/data.csv",
        ".cute/tmp/sess_2/note.txt",
    ]
    assert extract_tmp_references("echo hi") == []
    assert extract_tmp_references("") == []


def test_resolve_home_cwd():
    assert resolve_home_cwd(".", REMOTE_HOME) == REMOTE_HOME
    assert resolve_home_cwd("", REMOTE_HOME) == REMOTE_HOME
    assert (
        resolve_home_cwd("workspace/projects/x", REMOTE_HOME)
        == f"{REMOTE_HOME}/workspace/projects/x"
    )
    assert resolve_home_cwd("src", REMOTE_HOME) == f"{REMOTE_HOME}/src"
    assert (
        resolve_home_cwd(f"{REMOTE_HOME}/workspace", REMOTE_HOME)
        == f"{REMOTE_HOME}/workspace"
    )
    with pytest.raises(ValueError):
        resolve_home_cwd("../../etc", REMOTE_HOME)
    with pytest.raises(ValueError):
        resolve_home_cwd("/etc", REMOTE_HOME)


def test_direct_allowed_roots_include_home(tmp_path, monkeypatch):
    monkeypatch.setenv("CUTE_HOME_ROOT", str(tmp_path / "home-data"))
    assert (tmp_path / "home-data").resolve() in allowed_workspace_roots()


def test_cleanup_remote_root_prefers_home(tmp_path):
    record = SimpleNamespace(
        session_id="s1",
        owner_key=OWNER_KEY,
        workspace_root=str(tmp_path / "home-data" / "u1" / "home"),
        remote_root="/home/user/workspace/sessions/s1",
    )
    assert record_remote_root(record) == REMOTE_HOME
    visitor = SimpleNamespace(
        session_id="s2",
        owner_key="visitor:x",
        workspace_root=str(tmp_path / "ws"),
        remote_root="/home/user/workspace/sessions/s2",
    )
    assert record_remote_root(visitor) == "/home/user/workspace/sessions/s2"
    dead = SimpleNamespace(
        session_id="s3", owner_key="visitor:x",
        workspace_root=str(tmp_path / "ws"), remote_root="",
    )
    assert record_remote_root(dead) == ""


# ---- bash 两会话互见 -------------------------------------------------


def test_bash_two_sessions_same_owner_see_each_other(home_env):
    env = home_env
    write_home(env, "workspace/from-local.txt", b"local", record=False)

    (code, stdout, stderr, *_), produced = exec_bash(
        env, "sess-a", "echo from-a > workspace/a.txt && cat workspace/from-local.txt"
    )
    assert code == 0, stderr
    assert "local" in stdout
    assert (env.home / "workspace" / "a.txt").read_bytes() == b"from-a\n"
    assert env.home / "workspace" / "a.txt" in produced
    assert env.sandbox.exists_remote(f"{REMOTE_HOME}/workspace/a.txt")
    assert not env.sandbox.exists_remote(
        "/home/user/workspace/sessions/sess-a/workspace/a.txt"
    )

    write_home(env, "workspace/from-b-local.txt", b"b-local", session="sess-b")
    (code, stdout, stderr, *_), _ = exec_bash(
        env, "sess-b", "cat workspace/a.txt && cat workspace/from-b-local.txt"
    )
    assert code == 0, stderr
    assert "from-a" in stdout
    assert "b-local" in stdout


def test_bash_tmp_reference_and_system_skills(home_env):
    env = home_env
    write_home(env, ".cute/tmp/sess-a/input.txt", b"tmp-data", record=False)
    write_home(env, ".cute/tmp/sess-a/unreferenced.txt", b"no", record=False)
    write_home(env, ".cute/artifacts/shot.png", b"png", record=False)
    lib = env.tmp / "runtime_skills" / "demo"
    lib.mkdir(parents=True)
    (lib / "SKILL.md").write_bytes(b"skill-doc")

    (code, stdout, stderr, *_), _ = exec_bash(
        env,
        "sess-a",
        "cat .cute/tmp/sess-a/input.txt && cat skills/demo/SKILL.md",
        lib_root=lib.parent,
    )
    assert code == 0, stderr
    assert "tmp-data" in stdout
    assert "skill-doc" in stdout
    assert env.sandbox.exists_remote(f"{REMOTE_HOME}/.cute/tmp/sess-a/input.txt")
    assert not env.sandbox.exists_remote(
        f"{REMOTE_HOME}/.cute/tmp/sess-a/unreferenced.txt"
    )
    assert env.sandbox.exists_remote(f"{REMOTE_HOME}/.cute/artifacts/shot.png")
    assert env.sandbox.exists_remote(
        f"{WORKDIR}/.cute-system-skills/demo/SKILL.md"
    )
    assert not (env.home / "skills" / "demo" / "SKILL.md").exists()
    assert not (env.home / "workspace" / "skills" / "demo").exists()


def test_bash_identity_mismatch_rejected(home_env):
    env = home_env
    with pytest.raises(ValueError, match="mismatch"):
        bash_sandbox._exec_e2b(
            "sess-x",
            "echo hi",
            env.home,
            None,
            set(),
            30,
            64000,
            owner_key="user:other",
        )


# ---- owner 并发删除同步 ----------------------------------------------


def test_owner_inflight_and_owner_last_callback(tmp_path):
    manager = UserSandboxManager(
        db_path=str(tmp_path / "sandbox.db"),
        create_fn=lambda *a, **k: SimpleNamespace(sandbox_id="sb"),
        start_reaper=False,
    )
    try:
        settled = []
        manager.enter_session(OWNER_KEY, "s1")
        manager.enter_session(OWNER_KEY, "s2")
        assert manager.owner_inflight(OWNER_KEY) == 2
        manager.leave_session(
            OWNER_KEY, "s1", on_owner_last=lambda: settled.append("s1")
        )
        assert settled == []
        assert manager.owner_inflight(OWNER_KEY) == 1
        manager.leave_session(
            OWNER_KEY, "s2", on_owner_last=lambda: settled.append("s2")
        )
        assert settled == ["s2"]
        assert manager.owner_inflight(OWNER_KEY) == 0

        manager.enter_owner(OWNER_KEY)
        manager.enter_session(OWNER_KEY, "s3")
        assert manager.owner_inflight(OWNER_KEY) == 2
        manager.leave_session(
            OWNER_KEY, "s3", on_owner_last=lambda: settled.append("s3")
        )
        assert settled == ["s2"]
        manager.leave_owner(
            OWNER_KEY, on_last=lambda: settled.append("shell")
        )
        assert settled == ["s2", "shell"]
    finally:
        manager.shutdown()


def test_concurrent_sessions_deletion_only_last_settles(home_env):
    """同 owner 两会话并发：一家删文件，删除只在最后一家 settle 真删。"""
    env = home_env
    write_home(env, "workspace/keep.txt", b"keep", record=False)
    write_home(env, "workspace/doomed.txt", b"doomed", record=False)
    exec_bash(env, "sess-a", "echo ok")
    assert env.sandbox.exists_remote(f"{REMOTE_HOME}/workspace/doomed.txt")

    (env.home / "workspace" / "doomed.txt").unlink()
    store = HomeStore(env.tmp / "home-data" / ".cute" / "home.db")
    try:
        store.record_delete(
            "u1", "workspace/doomed.txt", source_session_id="sess-a"
        )
    finally:
        store.close()
    env.manager.enter_session(OWNER_KEY, "sess-b")
    try:
        exec_bash(env, "sess-a", "echo ok")
        assert env.sandbox.exists_remote(
            f"{REMOTE_HOME}/workspace/doomed.txt"
        ), "并发期间删除不应真删远端"
    finally:
        env.manager.leave_session(OWNER_KEY, "sess-b")
    exec_bash(env, "sess-a", "echo ok")
    assert not env.sandbox.exists_remote(
        f"{REMOTE_HOME}/workspace/doomed.txt"
    )


# ---- shell _SessionWorkspace ----------------------------------------


def test_shell_workspace_home_prepare_and_settle(home_env):
    env = home_env
    write_home(env, "workspace/note.txt", b"note", record=False)
    lease = env.manager.acquire(
        OWNER_KEY, timeout_sec=30, ensure_desktop=False
    )
    try:
        workspace = _SessionWorkspace(
            lease,
            "shell-1",
            OWNER_KEY,
            env.home,
            None,
            set(),
            "cat workspace/note.txt",
            manager=env.manager,
        )
        assert workspace.is_home
        assert workspace.remote_root == REMOTE_HOME
        assert env.sandbox.exists_remote(f"{REMOTE_HOME}/workspace/note.txt")

        workspace.begin_command("echo shell-out > workspace/shell.txt")
        env.sandbox.write_remote(
            f"{REMOTE_HOME}/workspace/shell.txt", b"shell-out\n"
        )
        assert workspace.settle_command() is None
        assert (env.home / "workspace" / "shell.txt").read_bytes() == b"shell-out\n"
        assert workspace.settle_final() is None
    finally:
        env.manager.release(OWNER_KEY)


def test_shell_workspace_visitor_rejected(home_env, tmp_path):
    env = home_env
    workspace_root = tmp_path / "visitor-ws"
    workspace_root.mkdir()
    lease = env.manager.acquire(
        "visitor:anon", timeout_sec=30, ensure_desktop=False
    )
    try:
        with pytest.raises(ValueError, match="not a shared Home"):
            _SessionWorkspace(
                lease,
                "shell-v",
                "visitor:anon",
                workspace_root,
                None,
                set(),
                "echo hi",
                manager=env.manager,
            )
    finally:
        env.manager.release("visitor:anon")


def test_backend_home_execute(home_env, monkeypatch):
    from cute_tool.tool import e2b_sandbox_backend
    from cute_tool.tool.code_interpreter_policy import build_permission_policy
    from cute_tool.tool.e2b_sandbox_backend import E2BPythonSandboxExecutor

    monkeypatch.setattr(
        e2b_sandbox_backend,
        "ensure_e2b_code_interpreter_ready",
        lambda sandbox: None,
    )
    env = home_env
    env.sandbox.enable_run_code = True
    write_home(env, "workspace/seed.txt", b"seed", record=False)
    policy = build_permission_policy(
        profile="analysis",
        workspace_root=str(env.home),
        output_dir=str(env.home / "workspace" / "output"),
        input_files=[],
    )
    executor = E2BPythonSandboxExecutor(
        policy,
        owner_key=OWNER_KEY,
        session_id="sess-code",
        manager=env.manager,
    )
    try:
        result = executor.execute(
            "data = open('workspace/seed.txt').read()\n"
            "open('workspace/result.txt', 'w').write(data + '-done')\n"
            "print(workspace_root)\n"
            "print(home_root)\n"
        )
        assert result.returncode == 0, result.stderr
        assert result.stdout.splitlines() == [REMOTE_HOME, REMOTE_HOME]
        assert REMOTE_HOME in result.stdout
        assert (env.home / "workspace" / "result.txt").read_bytes() == b"seed-done"
        produced = {item["relative_path"] for item in result.produced_files}
        assert "workspace/result.txt" in produced
        assert env.sandbox.exists_remote(f"{REMOTE_HOME}/workspace/result.txt")
    finally:
        executor.close()
