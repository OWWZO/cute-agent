# -*- coding: utf-8 -*-
"""真文件系统假远端 + 定点 stat + snapshot sync_scope 模式回归。

旧假类 commands.run 只认 snapshot marker；这里证明新假远端
真执行 python 脚本、真落盘、真实 mtime，且 stat_remote_files
与 snapshot 的 sync_scope 模式在真文件系统上语义正确。
"""
import pytest

from cute_tool.tool.e2b_session_sync import (
    remove_remote_file,
    run_remote_python,
    snapshot_remote_files,
    stat_remote_files,
    write_files,
)
from cute_tool.tool.e2b_home_sync import ensure_remote_dirs
from tests.fake_e2b import FakeE2BSandbox

ROOT = "/home/user/workspace/home"


@pytest.fixture()
def sandbox(tmp_path):
    box = FakeE2BSandbox(tmp_path / "remote-root")
    yield box
    box.close()


def test_files_write_read_remove_real_fs(sandbox):
    sandbox.files.write(f"{ROOT}/a.txt", "hello")
    sandbox.files.write_files(
        [{"path": f"{ROOT}/sub/b.bin", "data": b"\x00\x01"}]
    )
    assert sandbox.files.read(f"{ROOT}/a.txt") == b"hello"
    assert sandbox.files.read(f"{ROOT}/a.txt", format="text") == "hello"
    assert b"".join(
        sandbox.files.read(f"{ROOT}/sub/b.bin", format="stream")
    ) == b"\x00\x01"
    # 真落盘：本地映射路径上就是普通文件。
    assert (sandbox.local_path(f"{ROOT}/a.txt")).read_bytes() == b"hello"
    store = sandbox.files.store
    assert store[f"{ROOT}/a.txt"][0] == b"hello"
    assert store[f"{ROOT}/a.txt"][1] > 0  # 真实 mtime_ns
    sandbox.files.remove(f"{ROOT}/a.txt")
    assert not sandbox.files.exists(f"{ROOT}/a.txt")
    with pytest.raises(FileNotFoundError):
        sandbox.files.read(f"{ROOT}/a.txt")


def test_mtime_advances_on_rewrite_and_touch(sandbox):
    sandbox.files.write(f"{ROOT}/a.txt", b"same-size-1")
    first = sandbox.local_path(f"{ROOT}/a.txt").stat().st_mtime_ns
    sandbox.files.write(f"{ROOT}/a.txt", b"same-size-2")
    second = sandbox.local_path(f"{ROOT}/a.txt").stat().st_mtime_ns
    assert second > first
    sandbox.files.touch(f"{ROOT}/a.txt", mtime_ns=123_456_789_000_000_000)
    assert (
        sandbox.local_path(f"{ROOT}/a.txt").stat().st_mtime_ns
        == 123_456_789_000_000_000
    )


def test_commands_run_executes_python_with_path_remap(sandbox):
    sandbox.seed({f"{ROOT}/data.txt": "payload"})
    stdout = run_remote_python(
        sandbox,
        "from pathlib import Path\n"
        f"print(Path({ROOT + '/data.txt'!r}).read_text())\n"
        f"Path({ROOT + '/made.txt'!r}).write_text('from-script')\n"
        f"print({ROOT + '/made.txt'!r})\n",
    )
    assert "payload" in stdout
    assert sandbox.files.read(f"{ROOT}/made.txt") == b"from-script"
    # 输出里的路径保持远端形态，不漏本地临时目录。
    assert f"{ROOT}/made.txt" in stdout
    assert str(sandbox.local_root) not in stdout
    # 脚本里的 '/' 分隔符字面量不能被路径重映射误改。
    assert run_remote_python(
        sandbox, "print('a/b/c'.split('/'))"
    ).strip() == "['a', 'b', 'c']"


def test_commands_shell_subset_and_unknown_fails(sandbox):
    ensure_remote_dirs(sandbox, [f"{ROOT}/skills", f"{ROOT}/input", f"{ROOT}/output"])
    assert sandbox.files.exists(f"{ROOT}/skills")
    assert sandbox.files.exists(f"{ROOT}/input")
    assert sandbox.files.exists(f"{ROOT}/output")
    result = sandbox.commands.run(
        f"echo hi > {ROOT}/echo.txt && cat {ROOT}/echo.txt"
    )
    assert result.exit_code == 0
    assert result.stdout == "hi\n"
    remove_remote_file(sandbox, f"{ROOT}/echo.txt")
    assert not sandbox.files.exists(f"{ROOT}/echo.txt")
    unknown = sandbox.commands.run("frobnicate --all")
    assert unknown.exit_code == 127
    assert "unsupported" in unknown.stderr


def test_write_files_helper_against_fake(sandbox):
    write_files(
        sandbox,
        [{"path": f"{ROOT}/up.txt", "data": "uploaded"}],
        label="test",
    )
    assert sandbox.files.read(f"{ROOT}/up.txt") == b"uploaded"


def test_stat_remote_files_point_lookup(sandbox):
    sandbox.seed(
        {
            f"{ROOT}/a.txt": "12345",
            f"{ROOT}/sub/b.txt": "xy",
            f"{ROOT}/sub/dir/c.txt": "z",
        }
    )
    result = stat_remote_files(
        sandbox,
        ROOT,
        ["a.txt", "sub/b.txt", "missing.txt", "sub/dir", "a.txt"],
    )
    assert set(result) == {"a.txt", "sub/b.txt"}
    assert result["a.txt"][0] == 5
    assert result["sub/b.txt"][0] == 2
    local_mtime = sandbox.local_path(f"{ROOT}/a.txt").stat().st_mtime_ns
    assert result["a.txt"][1] == local_mtime
    assert stat_remote_files(sandbox, ROOT, []) == {}
    with pytest.raises(ValueError):
        stat_remote_files(sandbox, ROOT, ["../escape.txt"])
    with pytest.raises(ValueError):
        stat_remote_files(sandbox, ROOT, ["/absolute.txt"])


def _seed_snapshot_tree(sandbox):
    sandbox.seed(
        {
            f"{ROOT}/visible.txt": "v",
            f"{ROOT}/.hidden": "h",
            f"{ROOT}/.config/app.json": "{}",
            f"{ROOT}/.cute/artifacts/shot.png": "png",
            f"{ROOT}/.cute/tmp/scratch.txt": "t",
            f"{ROOT}/.env": "SECRET=1",
            f"{ROOT}/node_modules/pkg/index.js": "js",
            f"{ROOT}/dist/bundle.js": "js",
            f"{ROOT}/__last_source__.py": "x",
            f"{ROOT}/__code_execution__.py": "x",
            f"{ROOT}/input/upload.txt": "in",
            f"{ROOT}/workspace/main.py": "print(1)",
        }
    )


def test_snapshot_default_keeps_legacy_hidden_semantics(sandbox):
    _seed_snapshot_tree(sandbox)
    result = snapshot_remote_files(sandbox, ROOT)
    assert "visible.txt" in result
    assert "workspace/main.py" in result
    # 旧语义：隐藏段全跳，input 跳，瞬态源跳。
    assert ".hidden" not in result
    assert ".cute/artifacts/shot.png" not in result
    assert "input/upload.txt" not in result
    assert "__last_source__.py" not in result
    assert "node_modules/pkg/index.js" not in result


def test_snapshot_sync_scope_mode(sandbox):
    _seed_snapshot_tree(sandbox)
    result = snapshot_remote_files(sandbox, ROOT, use_sync_scope=True)
    # 全 Home 黑名单：隐藏与 artifacts 放行。
    assert ".hidden" in result
    assert ".config/app.json" in result
    assert ".cute/artifacts/shot.png" in result
    assert "visible.txt" in result
    assert "workspace/main.py" in result
    # 黑名单各类排除，skip_top 仍生效。
    assert ".cute/tmp/scratch.txt" not in result
    assert ".env" not in result
    assert "node_modules/pkg/index.js" not in result
    assert "dist/bundle.js" not in result
    assert "__last_source__.py" not in result
    assert "__code_execution__.py" not in result
    assert "input/upload.txt" not in result
    size, mtime_ns = result["visible.txt"]
    assert size == 1
    assert mtime_ns == sandbox.local_path(
        f"{ROOT}/visible.txt"
    ).stat().st_mtime_ns


def test_snapshot_missing_root_is_empty(sandbox):
    assert snapshot_remote_files(sandbox, f"{ROOT}/nope") == {}
    assert (
        snapshot_remote_files(sandbox, f"{ROOT}/nope", use_sync_scope=True)
        == {}
    )


def test_fake_rejects_escape_and_run_code(sandbox):
    with pytest.raises(ValueError):
        sandbox.files.write("/../escape.txt", b"x")
    with pytest.raises(AssertionError):
        sandbox.run_code("print(1)")
    # 相对路径落默认远端 cwd。
    sandbox.files.write("relative.txt", b"r")
    assert sandbox.files.exists("/home/user/relative.txt")
