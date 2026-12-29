# -*- coding: utf-8 -*-
"""真文件系统假 E2B 沙箱（阶段 4 步骤 2）。

旧假远端有三份复制，``commands.run`` 只拦截 snapshot marker、
其余命令一律假成功，文件是内存 dict + 计数器冒充 mtime；
增量同步要测的恰恰是真 mtime、真脚本执行与真删除，旧假类
测不出来。本模块用一个临时目录映射远端文件系统根：

- 远端绝对路径 ``/home/user/...`` 落到 ``<local_root>/home/user/...``；
- ``files.write/read/remove/write_files`` 落真文件，mtime 是
  真实文件系统 mtime（连续写同一文件保证 mtime_ns 单调推进，
  不靠计数器冒充）；
- ``commands.run`` 真执行：``python -c <script>`` 用本机解释器
  跑脚本，脚本里绝对路径字符串字面量重映射到本地根，输出里的
  本地根再映射回远端形态；常用 shell 子集（mkdir/rm/touch/cp/
  mv/cat/echo/ls/test/pwd/cd/chmod 与 ``&&``/``;`` 串联、``>``
  重定向）真落盘执行，未知命令返回 127 不假成功。

兼容旧假类用法：``sandbox.files.store`` 是只读视图
``{远端路径: [bytes, mtime_ns]}``（旧版第二项是计数器版本，
这里是真实 mtime_ns）；改文件请走 ``files.write/remove/touch``
或 ``seed``，不要直接改 store dict。旧测试暂不迁移，后续步骤
再逐个换过来。
"""
from __future__ import annotations

import os
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from types import SimpleNamespace
from typing import Any, Iterable, Mapping, Optional

_DEFAULT_REMOTE_CWD = "/home/user"
# 只重映射至少两段的绝对路径字面量：'/' 分隔符、单段字符串不碰，
# 否则注入脚本里的 split('/') 会被误改（真实踩过）。
_ABS_LITERAL_RE = re.compile(
    r"'(/[^/'\"\\\s]+(?:/[^/'\"\\\s]+)+/?)'"
    r'|"(/[^/\'\"\\\s]+(?:/[^/\'\"\\\s]+)+/?)"'
)


def _coerce_bytes(data: Any) -> bytes:
    if isinstance(data, str):
        return data.encode("utf-8")
    if isinstance(data, (bytes, bytearray, memoryview)):
        return bytes(data)
    # FileChunkStream 等可迭代分片。
    return b"".join(_coerce_bytes(chunk) for chunk in data)


class FakeE2BFiles:
    def __init__(self, sandbox: "FakeE2BSandbox"):
        self._sandbox = sandbox

    @property
    def store(self) -> dict[str, list]:
        """只读视图：{远端路径: [内容 bytes, 真实 mtime_ns]}。"""
        result: dict[str, list] = {}
        root = self._sandbox.local_root
        if not root.is_dir():
            return result
        for path in sorted(root.rglob("*")):
            if path.is_file() and not path.is_symlink():
                result[self._sandbox.local_to_remote(path)] = [
                    path.read_bytes(),
                    path.stat().st_mtime_ns,
                ]
        return result

    def write(self, path: str, data: Any, **_kwargs: Any):
        local = self._sandbox.remote_to_local(path)
        previous_mtime = (
            local.stat().st_mtime_ns if local.is_file() else None
        )
        local.parent.mkdir(parents=True, exist_ok=True)
        local.write_bytes(_coerce_bytes(data))
        self._ensure_mtime_advances(local, previous_mtime)
        return SimpleNamespace(path=path, name=local.name)

    def write_files(
        self, files: Iterable[Mapping[str, Any]], **_kwargs: Any
    ) -> None:
        for item in files:
            self.write(str(item["path"]), item["data"])

    def read(self, path: str, format: Optional[str] = None, **_kwargs: Any):
        local = self._sandbox.remote_to_local(path)
        if not local.is_file():
            raise FileNotFoundError(path)
        if format == "stream":
            return self._stream(local)
        raw = local.read_bytes()
        if format == "text":
            return raw.decode("utf-8")
        return raw

    @staticmethod
    def _stream(local: Path):
        with open(local, "rb") as handle:
            while True:
                chunk = handle.read(64 * 1024)
                if not chunk:
                    return
                yield chunk

    def remove(self, path: str, **_kwargs: Any) -> None:
        local = self._sandbox.remote_to_local(path)
        if local.is_dir() and not local.is_symlink():
            shutil.rmtree(local)
        elif local.exists() or local.is_symlink():
            local.unlink()

    def exists(self, path: str) -> bool:
        return self._sandbox.remote_to_local(path).exists()

    def make_dir(self, path: str, **_kwargs: Any) -> None:
        self._sandbox.remote_to_local(path).mkdir(
            parents=True, exist_ok=True
        )

    # 旧假类/部分调用方的别名。
    mkdir = make_dir

    def list(self, path: str, **_kwargs: Any) -> list[SimpleNamespace]:
        local = self._sandbox.remote_to_local(path)
        if not local.is_dir():
            raise FileNotFoundError(path)
        return [
            SimpleNamespace(
                name=child.name,
                path=self._sandbox.local_to_remote(child),
                type="dir" if child.is_dir() else "file",
            )
            for child in sorted(local.iterdir(), key=lambda p: p.name)
        ]

    def touch(
        self,
        path: str,
        data: Any = None,
        *,
        mtime_ns: Optional[int] = None,
    ) -> None:
        """写内容（给了 data 时）并/或设定 mtime。

        兼容旧假类 ``touch(path, b"...")``；``mtime_ns`` 显式给定时
        精确设定，不做单调推进修正。
        """
        local = self._sandbox.remote_to_local(path)
        if data is not None or not local.exists():
            self.write(path, b"" if data is None else data)
        if mtime_ns is not None:
            os.utime(local, ns=(int(mtime_ns), int(mtime_ns)))
        elif data is None:
            previous = local.stat().st_mtime_ns
            now_ns = _now_ns()
            target = max(now_ns, previous + 1_000_000)
            os.utime(local, ns=(target, target))

    @staticmethod
    def _ensure_mtime_advances(
        local: Path, previous_mtime: Optional[int]
    ) -> None:
        # 真实 mtime，但同一时钟刻度内连续写也要能被指纹区分：
        # 落盘后若 mtime 没推进，推到旧值 +1ms（仍是真文件属性）。
        if previous_mtime is None:
            return
        current = local.stat().st_mtime_ns
        if current <= previous_mtime:
            target = previous_mtime + 1_000_000
            os.utime(local, ns=(target, target))


def _now_ns() -> int:
    import time

    return time.time_ns()


class FakeE2BCommands:
    def __init__(self, sandbox: "FakeE2BSandbox"):
        self._sandbox = sandbox
        self.calls: list[tuple] = []

    def run(
        self,
        command: str,
        cwd: Optional[str] = None,
        timeout: Optional[float] = None,
        user: Optional[str] = None,
        **_kwargs: Any,
    ):
        self.calls.append((command, cwd, timeout))
        sandbox = self._sandbox
        local_cwd = sandbox._local_cwd(cwd)
        local_cwd.mkdir(parents=True, exist_ok=True)
        tokens = _safe_shlex_split(command)
        if tokens and Path(tokens[0]).name in ("python", "python3", "py"):
            return self._run_python(tokens, local_cwd, timeout)
        return self._run_shell(command, local_cwd)

    # ---- python --------------------------------------------------
    def _run_python(self, tokens, local_cwd: Path, timeout):
        sandbox = self._sandbox
        if len(tokens) >= 3 and tokens[1] == "-c":
            script = sandbox._remap_script(tokens[2])
            argv = [sys.executable, "-c", script, *tokens[3:]]
        elif len(tokens) >= 2 and tokens[1].endswith(".py"):
            script_path = sandbox.remote_to_local(tokens[1], cwd=local_cwd)
            argv = [
                sys.executable,
                str(script_path),
                *[
                    str(sandbox.remote_to_local(arg, cwd=local_cwd))
                    if arg.startswith("/")
                    else arg
                    for arg in tokens[2:]
                ],
            ]
        else:
            return _result(127, "", f"fake_e2b: unsupported python command: {tokens!r}")
        env = dict(os.environ)
        env.setdefault("PYTHONUTF8", "1")
        try:
            completed = subprocess.run(
                argv,
                cwd=str(local_cwd),
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout or 60,
                env=env,
            )
        except subprocess.TimeoutExpired as error:
            return _result(
                124,
                sandbox._unmap_output(error.stdout or ""),
                f"fake_e2b: command timed out after {timeout or 60}s",
            )
        return _result(
            completed.returncode,
            sandbox._unmap_output(completed.stdout),
            sandbox._unmap_output(completed.stderr),
        )

    # ---- shell 子集 ----------------------------------------------
    def _run_shell(self, command: str, local_cwd: Path):
        sandbox = self._sandbox
        stdout_parts: list[str] = []
        stderr_parts: list[str] = []
        exit_code = 0
        cwd = local_cwd
        for segment, connector in _split_shell(command):
            if connector == "&&" and exit_code != 0:
                continue
            tokens = _safe_shlex_split(segment)
            if not tokens:
                continue
            # 重定向：cmd > path / cmd >> path（只处理尾部一处）。
            redirect_path: Optional[Path] = None
            redirect_append = False
            for marker in (">>", ">"):
                if marker in tokens:
                    index = tokens.index(marker)
                    if index + 1 < len(tokens):
                        redirect_path = sandbox.remote_to_local(
                            tokens[index + 1], cwd=cwd
                        )
                        redirect_append = marker == ">>"
                    tokens = tokens[:index]
                    break
            if not tokens:
                continue
            exit_code, out, err, cwd = self._run_shell_segment(
                tokens, cwd
            )
            if redirect_path is not None and exit_code == 0:
                redirect_path.parent.mkdir(parents=True, exist_ok=True)
                mode = "ab" if redirect_append else "wb"
                with open(redirect_path, mode) as handle:
                    handle.write(out.encode("utf-8"))
            else:
                stdout_parts.append(out)
            stderr_parts.append(err)
        return _result(
            exit_code, "".join(stdout_parts), "".join(stderr_parts)
        )

    def _run_shell_segment(self, tokens, cwd: Path):
        sandbox = self._sandbox
        name, args = tokens[0], tokens[1:]
        flags = {arg for arg in args if arg.startswith("-")}
        operands = [arg for arg in args if not arg.startswith("-")]

        def local(arg: str) -> Path:
            return sandbox.remote_to_local(arg, cwd=cwd)

        try:
            if name == "mkdir":
                for arg in operands:
                    local(arg).mkdir(parents=True, exist_ok=True)
                return 0, "", "", cwd
            if name == "rm":
                for arg in operands:
                    target = local(arg)
                    if target.is_dir() and not target.is_symlink():
                        if flags & {"-r", "-rf", "-fr"}:
                            shutil.rmtree(target)
                        else:
                            return 1, "", f"rm: {arg}: is a directory\n", cwd
                    elif target.exists() or target.is_symlink():
                        target.unlink()
                    elif "-f" not in flags and "-rf" not in flags:
                        return 1, "", f"rm: {arg}: no such file\n", cwd
                return 0, "", "", cwd
            if name == "touch":
                for arg in operands:
                    sandbox.files.touch(
                        sandbox.local_to_remote(local(arg))
                    )
                return 0, "", "", cwd
            if name in ("cp", "mv") and len(operands) >= 2:
                source, dest = local(operands[0]), local(operands[1])
                if dest.is_dir():
                    dest = dest / source.name
                dest.parent.mkdir(parents=True, exist_ok=True)
                if name == "cp":
                    if source.is_dir():
                        shutil.copytree(source, dest, dirs_exist_ok=True)
                    else:
                        shutil.copy2(source, dest)
                else:
                    shutil.move(str(source), str(dest))
                return 0, "", "", cwd
            if name == "cat":
                out = "".join(
                    local(arg).read_text(encoding="utf-8", errors="replace")
                    for arg in operands
                )
                return 0, out, "", cwd
            if name == "echo":
                return 0, " ".join(operands) + "\n", "", cwd
            if name == "ls":
                target = local(operands[0]) if operands else cwd
                if target.is_dir():
                    names = sorted(p.name for p in target.iterdir())
                    return 0, "\n".join(names) + ("\n" if names else ""), "", cwd
                if target.exists():
                    return 0, target.name + "\n", "", cwd
                return 1, "", f"ls: {operands[0]}: no such file\n", cwd
            if name in ("test", "["):
                test_args = [a for a in args if a != "]"]
                if len(test_args) == 2 and test_args[0] in ("-f", "-d", "-e"):
                    target = local(test_args[1])
                    ok = {
                        "-f": target.is_file(),
                        "-d": target.is_dir(),
                        "-e": target.exists(),
                    }[test_args[0]]
                    return (0 if ok else 1), "", "", cwd
                return 2, "", "fake_e2b: unsupported test form\n", cwd
            if name == "pwd":
                return 0, sandbox.local_to_remote(cwd) + "\n", "", cwd
            if name == "cd" and operands:
                target = local(operands[0])
                if not target.is_dir():
                    return 1, "", f"cd: {operands[0]}: no such directory\n", cwd
                return 0, "", "", target
            if name == "chmod":
                return 0, "", "", cwd
            if name == "true":
                return 0, "", "", cwd
            if name == "false":
                return 1, "", "", cwd
        except (OSError, ValueError) as error:
            return 1, "", f"{name}: {error}\n", cwd
        return 127, "", f"fake_e2b: unsupported command: {name}\n", cwd


def _result(exit_code: int, stdout: str, stderr: str):
    return SimpleNamespace(
        exit_code=exit_code, stdout=stdout, stderr=stderr, error=None
    )


def _safe_shlex_split(command: str) -> list[str]:
    try:
        return shlex.split(command, posix=True)
    except ValueError:
        return []


def _split_shell(command: str) -> list[tuple[str, Optional[str]]]:
    """按引号外的 ``&&``/``;`` 切段，返回 (段, 与前段的连接符)。"""
    segments: list[tuple[str, Optional[str]]] = []
    buffer: list[str] = []
    connector: Optional[str] = None
    quote: Optional[str] = None
    index = 0
    while index < len(command):
        char = command[index]
        if quote:
            buffer.append(char)
            if char == quote:
                quote = None
            index += 1
            continue
        if char in ("'", '"'):
            quote = char
            buffer.append(char)
            index += 1
            continue
        if command.startswith("&&", index):
            segments.append(("".join(buffer), connector))
            buffer, connector = [], "&&"
            index += 2
            continue
        if char == ";":
            segments.append(("".join(buffer), connector))
            buffer, connector = [], ";"
            index += 1
            continue
        buffer.append(char)
        index += 1
    segments.append(("".join(buffer), connector))
    return [(seg.strip(), conn) for seg, conn in segments if seg.strip()]


class FakeE2BSandbox:
    """临时目录映射远端根的假沙箱；可作上下文管理器自动清理。"""

    def __init__(
        self,
        local_root: Optional[Path | str] = None,
        *,
        sandbox_id: str = "fake-sandbox",
        remote_cwd: str = _DEFAULT_REMOTE_CWD,
    ):
        self._owned_tmp: Optional[tempfile.TemporaryDirectory] = None
        if local_root is None:
            self._owned_tmp = tempfile.TemporaryDirectory(
                prefix="fake-e2b-"
            )
            local_root = self._owned_tmp.name
        self.local_root = Path(local_root).resolve()
        self.local_root.mkdir(parents=True, exist_ok=True)
        self.sandbox_id = sandbox_id
        self.id = sandbox_id
        self.remote_cwd = remote_cwd
        self.files = FakeE2BFiles(self)
        self.commands = FakeE2BCommands(self)
        # run_code 默认仍抛错（同步层不该调用）；backend 用例显式开启。
        self.enable_run_code = False
        self._contexts: dict[str, Any] = {}
        self._context_seq = 0
        self.remote_to_local(remote_cwd).mkdir(parents=True, exist_ok=True)

    # ---- 路径映射 --------------------------------------------------
    def remote_to_local(
        self, remote_path: str, *, cwd: Optional[Path] = None
    ) -> Path:
        text = str(remote_path).replace("\\", "/")
        if text.startswith("/"):
            candidate = self.local_root.joinpath(*text.strip("/").split("/")) \
                if text.strip("/") else self.local_root
        else:
            base = cwd if cwd is not None else self._local_cwd(None)
            candidate = base.joinpath(*text.split("/")) if text else base
        # 归一 .. 但不许逃出本地根（远端根即文件系统根）。
        resolved = Path(os.path.normpath(candidate))
        try:
            resolved.relative_to(self.local_root)
        except ValueError:
            raise ValueError(
                f"remote path escapes fake root: {remote_path!r}"
            ) from None
        return resolved

    def local_to_remote(self, local_path: Path | str) -> str:
        relative = Path(local_path).resolve().relative_to(self.local_root)
        return "/" + relative.as_posix() if relative.parts else "/"

    def local_path(self, remote_path: str) -> Path:
        return self.remote_to_local(remote_path)

    def _local_cwd(self, cwd: Optional[str]) -> Path:
        if cwd:
            return self.remote_to_local(cwd)
        return self.remote_to_local(self.remote_cwd)

    def _remap_script(self, script: str) -> str:
        """脚本中绝对路径字符串字面量 -> 本地映射路径。

        只处理引号字面量（snapshot/stat 脚本都用 repr 嵌入路径）；
        形如 ``'/...'`` 的非路径字符串会被一并映射，这是假远端
        的已知边界，测试脚本不要拿绝对路径形态的字符串当普通文本。
        """

        def replace(match: re.Match) -> str:
            remote = match.group(1) or match.group(2)
            return repr(str(self.remote_to_local(remote)))

        return _ABS_LITERAL_RE.sub(replace, script)

    def _unmap_output(self, text: str) -> str:
        if not text:
            return text
        result = text
        for root_text in (str(self.local_root), self.local_root.as_posix()):
            pattern = re.compile(
                re.escape(root_text) + r"((?:[\\/][^\s'\"\\]+)+)?"
            )

            def replace(match: re.Match) -> str:
                tail = match.group(1) or ""
                return tail.replace("\\", "/") or "/"

            result = pattern.sub(replace, result)
        return result

    # ---- 便捷播种/断言 ---------------------------------------------
    def seed(self, files: Mapping[str, Any]) -> None:
        for path, data in files.items():
            self.files.write(path, data)

    def write_remote(self, path: str, data: Any) -> None:
        self.files.write(path, data)

    def read_remote(self, path: str) -> bytes:
        return self.files.read(path)

    def exists_remote(self, path: str) -> bool:
        return self.files.exists(path)

    def create_code_context(self, cwd: Optional[str] = None, **_kwargs: Any):
        from types import SimpleNamespace

        self._context_seq += 1
        context = SimpleNamespace(
            id=f"fake-ctx-{self._context_seq}", language="python", cwd=cwd
        )
        self._contexts[context.id] = context
        return context

    def remove_code_context(self, context: Any) -> None:
        context_id = context.id if not isinstance(context, str) else context
        self._contexts.pop(context_id, None)

    def run_code(self, code: str = "", timeout: Optional[float] = None,
                 context: Any = None, **_kwargs: Any):
        if not self.enable_run_code:
            raise AssertionError("workspace sync must not call run_code")
        from types import SimpleNamespace

        cwd_remote = getattr(context, "cwd", None) or self.remote_cwd
        local_cwd = self._local_cwd(cwd_remote)
        local_cwd.mkdir(parents=True, exist_ok=True)
        script = self._remap_script(code)
        env = dict(os.environ)
        env.setdefault("PYTHONUTF8", "1")
        try:
            completed = subprocess.run(
                [sys.executable, "-c", script],
                cwd=str(local_cwd),
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout or 60,
                env=env,
            )
            stdout = self._unmap_output(completed.stdout)
            stderr = self._unmap_output(completed.stderr)
            error = None
            if completed.returncode != 0:
                error = SimpleNamespace(
                    name="RuntimeError",
                    value=stderr.strip() or f"exit {completed.returncode}",
                    traceback=stderr,
                )
        except subprocess.TimeoutExpired as exc:
            stdout = self._unmap_output(exc.stdout or "")
            stderr = "fake_e2b: run_code timed out"
            error = SimpleNamespace(
                name="TimeoutError", value=stderr, traceback=stderr
            )
        return SimpleNamespace(
            logs=SimpleNamespace(
                stdout=stdout.splitlines(), stderr=stderr.splitlines()
            ),
            text="",
            error=error,
            results=[],
        )

    def close(self) -> None:
        if self._owned_tmp is not None:
            self._owned_tmp.cleanup()
            self._owned_tmp = None

    def __enter__(self) -> "FakeE2BSandbox":
        return self

    def __exit__(self, *_exc: Any) -> None:
        self.close()


__all__ = ["FakeE2BCommands", "FakeE2BFiles", "FakeE2BSandbox"]
