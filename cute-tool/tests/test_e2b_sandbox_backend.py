import ast
import base64
import contextlib
import hashlib
import io
import json
import os
import re
import shlex
import tempfile
import unittest
import unittest.mock
from pathlib import Path
from types import SimpleNamespace

from e2b.exceptions import SandboxNotFoundException, SandboxNotRunningException

from cute_tool.tool.code_interpreter_policy import build_permission_policy
from cute_tool.tool.e2b_sandbox_backend import (
    E2BPythonSandboxExecutor as _RealE2BExecutor,
)
from cute_tool.tool.python_sandbox_executor import (
    PythonSandboxExecutionError,
    PythonSandboxExecutor,
)
from cute_tool.tool.user_sandbox_manager import (
    SandboxBindingLostError,
    UserSandboxManager,
    reset_user_sandbox_manager,
)

_REMOTE_ROOT = "/home/user/workspace/home/workspace"


def E2BPythonSandboxExecutor(policy, *args, owner_key=None, **kwargs):
    """阶段 6：执行只认共享 Home，测试统一以 user:u1 身份跑。"""
    return _RealE2BExecutor(policy, *args, owner_key="user:u1", **kwargs)


def _policy_for(workspace_root: Path):
    output_dir = workspace_root / "output"
    output_dir.mkdir(exist_ok=True)
    return build_permission_policy(
        profile="analysis",
        workspace_root=str(workspace_root),
        output_dir=str(output_dir),
        input_files=[],
    )


class _FakeFiles:
    def __init__(self, store: dict[str, bytes]):
        self.store = store
        self.write_files_count = 0

    def write(self, path: str, data, **kwargs):
        if hasattr(data, "read"):
            data = data.read()
        if isinstance(data, str):
            data = data.encode("utf-8")
        self.store[str(path).replace("\\", "/")] = bytes(data)

    def write_files(self, files, **kwargs):
        self.write_files_count += 1
        for item in files:
            self.write(item["path"], item["data"])

    def remove(self, path: str):
        self.store.pop(str(path).replace("\\", "/"), None)

    def read(self, path: str, format: str | None = None):
        data = self.store.get(str(path).replace("\\", "/"), b"")
        if format == "bytes":
            return data
        return data


class _FakeSandbox:
    def __init__(self, **kwargs):
        self.kwargs = kwargs
        self.files = _FakeFiles({})
        self.sandbox_id = "fake-sandbox"
        self.jupyter_ready = False
        self.commands = _FakeCommands(self)
        self.killed = False
        self.pauses: list[bool] = []
        self.run_results: list[SimpleNamespace] = []
        self.run_code_calls: list[dict[str, object]] = []
        self._remote_root = _REMOTE_ROOT
        self._kernels: dict[str, dict[str, object]] = {
            "default": {"__remote_writes__": {}}
        }
        self._stuck_context_ids: set[str] = set()
        self._fail_once: dict[str, str] = {}
        self._fail_once_type: dict[str, str] = {}
        self.contexts: dict[str, SimpleNamespace] = {}
        self.created_contexts: list[SimpleNamespace] = []
        self.removed_context_ids: list[str] = []
        self.restart_calls: list[str] = []

    def create_code_context(self, cwd: str | None = None, **_kwargs):
        context_id = f"ctx-{len(self.contexts) + 1}"
        context = SimpleNamespace(id=context_id, language="python", cwd=cwd)
        self.contexts[context_id] = context
        self._kernels[context_id] = {"__remote_writes__": {}}
        self.created_contexts.append(context)
        return context

    def remove_code_context(self, context):
        context_id = context.id if not isinstance(context, str) else context
        self.removed_context_ids.append(context_id)
        self.contexts.pop(context_id, None)
        self._kernels.pop(context_id, None)

    def list_code_contexts(self):
        return list(self.contexts.values())

    def restart_code_context(self, context):
        context_id = context.id if not isinstance(context, str) else context
        self.restart_calls.append(context_id)
        self._stuck_context_ids.discard(context_id)
        self._kernels[context_id] = {"__remote_writes__": {}}

    def run_code(self, code: str, timeout: int = 60, context=None):
        context_id = getattr(context, "id", None) if context is not None else None
        self.run_code_calls.append(
            {"code": code, "timeout": timeout, "context_id": context_id}
        )
        kernel_key = context_id or "default"
        if context_id and context_id in self._fail_once:
            message = self._fail_once.pop(context_id)
            error_type = self._fail_once_type.pop(context_id, "")
            if error_type:
                error_cls = type(error_type, (Exception,), {})
                raise error_cls(message)
            raise RuntimeError(message)
        if context_id and "while True: pass" in code:
            self._stuck_context_ids.add(context_id)
            raise RuntimeError(
                "Execution timed out — the 'timeout' option can be used "
                "to increase this timeout"
            )
        if context_id and context_id in self._stuck_context_ids:
            raise RuntimeError(
                "Execution timed out — the 'timeout' option can be used "
                "to increase this timeout"
            )
        if (
            "__SESSION_SNAPSHOT__" in code
            or "__SANDBOX_SNAPSHOT__" in code
            or "__cute_sandbox_snapshot__" in code
        ):
            self._set_remote_root_from_code(code)
            files = {}
            prefix = self._remote_root.rstrip("/") + "/"
            for path, data in self.files.store.items():
                norm = path.replace("\\", "/")
                if not norm.startswith(prefix):
                    continue
                rel = norm[len(prefix) :]
                if (
                    not rel
                    or rel.startswith("input/")
                    or any(part.startswith(".") for part in rel.split("/"))
                ):
                    continue
                if Path(rel).name.startswith("__last_source__"):
                    continue
                files[rel] = [len(data), 1_000_000 + len(data)]
            stdout = [f"__SANDBOX_SNAPSHOT__{__import__('json').dumps(files)}"]
            return SimpleNamespace(
                logs=SimpleNamespace(stdout=stdout, stderr=[]),
                error=None,
                results=[],
                text=None,
            )

        self._set_remote_root_from_code(code)
        local_ns = dict(self._kernels.get(kernel_key) or {})
        local_ns.setdefault("__remote_writes__", {})
        from pathlib import Path as PathCls

        orig_write_text = PathCls.write_text
        orig_write_bytes = PathCls.write_bytes
        orig_read_text = PathCls.read_text
        orig_read_bytes = PathCls.read_bytes
        orig_unlink = PathCls.unlink

        def _norm_remote(path_obj: Path) -> str:
            text = str(path_obj).replace("\\", "/")
            if text.startswith("home/user/workspace"):
                text = "/" + text
            if text.startswith(self._remote_root):
                return text
            marker = self._remote_root.rstrip("/") + "/"
            if marker in text:
                return f"{self._remote_root}/{text.split(marker, 1)[1]}"
            return text

        def _rel(path_obj: Path) -> str:
            text = _norm_remote(path_obj)
            marker = self._remote_root.rstrip("/") + "/"
            if text.startswith(marker):
                return text[len(marker) :]
            if text.startswith(self._remote_root.rstrip("/")):
                return text[len(self._remote_root.rstrip("/")) :].lstrip("/")
            if not Path(text).is_absolute():
                return text.replace("\\", "/").lstrip("/")
            return Path(text).name

        def _write_text(self, data, encoding="utf-8", errors="strict", newline=None):
            rel = _rel(self)
            payload = data if isinstance(data, str) else str(data)
            raw = payload.encode(encoding, errors=errors)
            local_ns["__remote_writes__"][rel] = raw
            return len(raw)

        def _write_bytes(self, data):
            rel = _rel(self)
            raw = data if isinstance(data, (bytes, bytearray)) else bytes(data)
            local_ns["__remote_writes__"][rel] = bytes(raw)
            return len(raw)

        store = self.files.store

        def _read_text(path_self, encoding="utf-8", errors="strict"):
            remote = _norm_remote(path_self)
            data = store.get(remote)
            if data is None:
                rel = _rel(path_self)
                data = dict(local_ns.get("__remote_writes__") or {}).get(rel)
            if data is None:
                raise FileNotFoundError(remote)
            return data.decode(encoding, errors=errors)

        def _read_bytes(path_self):
            remote = _norm_remote(path_self)
            data = store.get(remote)
            if data is None:
                rel = _rel(path_self)
                data = dict(local_ns.get("__remote_writes__") or {}).get(rel)
            if data is None:
                raise FileNotFoundError(remote)
            return data

        def _unlink(path_self, missing_ok=False):
            remote = f"{self._remote_root.rstrip('/')}/{_rel(path_self)}"
            existed = remote in store
            store.pop(remote, None)
            local_ns["__remote_writes__"].pop(_rel(path_self), None)
            if not existed and not missing_ok:
                raise FileNotFoundError(remote)
            return None

        PathCls.write_text = _write_text  # type: ignore[method-assign]
        PathCls.write_bytes = _write_bytes  # type: ignore[method-assign]
        PathCls.read_text = _read_text  # type: ignore[method-assign]
        PathCls.read_bytes = _read_bytes  # type: ignore[method-assign]
        PathCls.unlink = _unlink  # type: ignore[method-assign]
        stdout_buf = io.StringIO()
        stderr_buf = io.StringIO()
        try:
            with (
                contextlib.redirect_stdout(stdout_buf),
                contextlib.redirect_stderr(stderr_buf),
            ):
                exec(code, local_ns, local_ns)
            self._kernels[kernel_key] = local_ns
            for rel, content in dict(local_ns.get("__remote_writes__") or {}).items():
                self.files.write(f"{self._remote_root}/{rel}", content)
            return SimpleNamespace(
                logs=SimpleNamespace(
                    stdout=[stdout_buf.getvalue()], stderr=[stderr_buf.getvalue()]
                ),
                error=None,
                results=self.run_results,
                text=None,
            )
        except Exception as exc:
            return SimpleNamespace(
                logs=SimpleNamespace(
                    stdout=[stdout_buf.getvalue()],
                    stderr=[stderr_buf.getvalue(), str(exc)],
                ),
                error=SimpleNamespace(
                    name=type(exc).__name__, value=str(exc), traceback=""
                ),
                results=[],
                text=None,
            )
        finally:
            PathCls.write_text = orig_write_text  # type: ignore[method-assign]
            PathCls.write_bytes = orig_write_bytes  # type: ignore[method-assign]
            PathCls.read_text = orig_read_text  # type: ignore[method-assign]
            PathCls.read_bytes = orig_read_bytes  # type: ignore[method-assign]
            PathCls.unlink = orig_unlink  # type: ignore[method-assign]

    def kill(self):
        self.killed = True

    def pause(self, keep_memory=True):
        self.pauses.append(bool(keep_memory))
        return True

    def _set_remote_root_from_code(self, code: str):
        try:
            tree = ast.parse(code)
        except SyntaxError:
            return
        for node in ast.walk(tree):
            if isinstance(node, ast.Assign):
                if (
                    any(
                        isinstance(target, ast.Name) and target.id == "workspace_root"
                        for target in node.targets
                    )
                    and isinstance(node.value, ast.Constant)
                    and isinstance(node.value.value, str)
                ):
                    self._remote_root = node.value.value
                    return
            if not isinstance(node, ast.Call) or not node.args:
                continue
            if isinstance(node.func, ast.Name) and node.func.id == "Path":
                value = node.args[0]
            elif isinstance(node.func, ast.Attribute) and node.func.attr == "chdir":
                value = node.args[0]
            else:
                continue
            if isinstance(value, ast.Constant) and isinstance(value.value, str):
                self._remote_root = value.value
                return


class _FakeCommands:
    def __init__(self, sandbox: _FakeSandbox):
        self.sandbox = sandbox
        self.calls: list[tuple[str, str | None, int | None]] = []

    def run(self, command, cwd=None, timeout=None, user=None):
        self.calls.append((command, cwd, timeout))
        if (
            "127.0.0.1:49999/health" in command
            and "systemctl start jupyter" not in command
        ):
            code = 0 if self.sandbox.jupyter_ready else 7
            return SimpleNamespace(exit_code=code, stdout="", stderr="")
        if "systemctl start jupyter" in command:
            self.sandbox.jupyter_ready = True
            return SimpleNamespace(exit_code=0, stdout="", stderr="")
        if "__CUTE_HOME_HASHES__" in command:
            script = shlex.split(command)[2]
            root_m = re.search(r"root = Path\(([^)]+)\)", script)
            rels_m = re.search(r"rels = (\[[^\]]*\])", script)
            remote_root = ast.literal_eval(root_m.group(1)) if root_m else ""
            rels = ast.literal_eval(rels_m.group(1)) if rels_m else []
            hashes = {}
            for rel in rels:
                data = self.sandbox.files.store.get(f"{remote_root}/{rel}")
                if data is not None:
                    hashes[rel] = hashlib.sha256(data).hexdigest()
            return SimpleNamespace(
                exit_code=0,
                stdout="__CUTE_HOME_HASHES__" + json.dumps(hashes) + "\n",
                stderr="",
            )
        if "__CUTE_HOME_WATCHER__" in command:
            payload = {"running": True, "pid": 1, "cursor": 0,
                       "journal_exists": False, "journal_size": 0,
                       "overflow": True, "exists": False,
                       "supported": False, "flushed": False,
                       "ready_token": "", "log_tail": ""}
            return SimpleNamespace(
                exit_code=0,
                stdout="__CUTE_HOME_WATCHER__" + json.dumps(payload) + "\n",
                stderr="",
            )
        if "__SESSION_SNAPSHOT__" in command:
            script = shlex.split(command)[2]
            m = re.search(r"root = Path\(([^)]+)\)", script)
            if m:
                self.sandbox._remote_root = ast.literal_eval(m.group(1))
            else:
                self.sandbox._set_remote_root_from_code(script)
            prefix = self.sandbox._remote_root.rstrip("/") + "/"
            files = {}
            for path, data in self.sandbox.files.store.items():
                norm = path.replace("\\", "/")
                if not norm.startswith(prefix):
                    continue
                rel = norm[len(prefix) :]
                if (
                    not rel
                    or rel.startswith("input/")
                    or any(part.startswith(".") for part in rel.split("/"))
                ):
                    continue
                files[rel] = [len(data), 1_000_000 + len(data)]
            return SimpleNamespace(
                exit_code=0,
                stdout=f"__SESSION_SNAPSHOT__{json.dumps(files)}\n",
                stderr="",
            )
        return SimpleNamespace(exit_code=0, stdout="", stderr="")


class E2BSandboxBackendTest(unittest.TestCase):
    @staticmethod
    def _close_test_executor(executor):
        executor.close()
        implementation = getattr(executor, "_impl", executor)
        implementation._manager.shutdown()

    def test_executor_passes_configured_proxy_to_sandbox_factory(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            captured: dict[str, object] = {}

            def factory(**kwargs):
                captured.update(kwargs)
                return _FakeSandbox()

            previous_e2b_proxy = os.environ.get("E2B_PROXY")
            previous_web_fetch_proxy = os.environ.get("PROXY")
            os.environ["E2B_PROXY"] = "http://e2b-proxy.test:7890"
            os.environ.pop("PROXY", None)
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=factory,
            )
            try:
                executor.execute("print('done')")
                self.assertEqual("http://e2b-proxy.test:7890", captured["proxy"])
            finally:
                self._close_test_executor(executor)
                if previous_e2b_proxy is None:
                    os.environ.pop("E2B_PROXY", None)
                else:
                    os.environ["E2B_PROXY"] = previous_e2b_proxy
                if previous_web_fetch_proxy is None:
                    os.environ.pop("PROXY", None)
                else:
                    os.environ["PROXY"] = previous_web_fetch_proxy

    def test_executor_facade_routes_to_e2b_and_downloads_outputs(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            (workspace_root / "input").mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            fake = _FakeSandbox()
            executor = PythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                backend="e2b",
                owner_key="user:u1",
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                result = executor.execute(
                    "from pathlib import Path\n"
                    "Path(build_output_path('hello.txt')).write_text('hi', encoding='utf-8')\n"
                    "print('done')\n"
                )
                self.assertEqual(0, result.returncode)
                self.assertIn("done", result.stdout)
                self.assertTrue((output_dir / "hello.txt").is_file())
                self.assertEqual(
                    "hi", (output_dir / "hello.txt").read_text(encoding="utf-8")
                )
                self.assertEqual(
                    ["hello.txt"], [item["name"] for item in result.produced_files]
                )
                # relative_path is the Home-relative identity (homePath),
                # not cwd-relative: catalog/panel keys use the same form.
                self.assertEqual(
                    ["workspace/output/hello.txt"],
                    [item["relative_path"] for item in result.produced_files],
                )
            finally:
                self._close_test_executor(executor)
            self.assertFalse(fake.killed)

    def test_e2b_keeps_kernel_state_across_executes(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                first = executor.execute("counter = 40\nprint(counter)\n")
                second = executor.execute("print(counter + 2)\n")
                self.assertIn("40", first.stdout)
                self.assertIn("42", second.stdout)
                self.assertTrue(fake.jupyter_ready)
                self.assertEqual(
                    1,
                    sum(
                        "systemctl start jupyter" in call[0]
                        for call in fake.commands.calls
                    ),
                )
            finally:
                self._close_test_executor(executor)

    def test_executor_fails_closed_when_bound_sandbox_is_gone(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            created = []

            def factory(**kwargs):
                sandbox = _FakeSandbox(**kwargs)
                created.append(sandbox)
                if len(created) == 1:
                    def gone(*_args, **_kwargs):
                        raise SandboxNotFoundException(
                            "The sandbox was not found"
                        )

                    sandbox.commands.run = gone
                return sandbox

            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=factory,
            )
            try:
                with self.assertRaises(SandboxBindingLostError):
                    executor.execute("print('must not retry')\n")
                self.assertEqual(1, len(created))
            finally:
                self._close_test_executor(executor)

    def test_readiness_paused_reconnects_same_sandbox(self):
        with tempfile.TemporaryDirectory() as workspace, tempfile.TemporaryDirectory() as dbdir:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            first = _FakeSandbox()
            second = _FakeSandbox()
            manager = UserSandboxManager(
                db_path=str(Path(dbdir) / "sandbox.db"),
                create_fn=lambda *args, **kwargs: first,
                connect_fn=lambda *args, **kwargs: second,
                info_fn=lambda _sandbox_id: SimpleNamespace(state="paused"),
                start_reaper=False,
            )
            attempts = []

            def ready(sandbox):
                attempts.append(sandbox)
                if sandbox is first:
                    raise SandboxNotRunningException(
                        "sandbox was not found"
                    )
                sandbox.jupyter_ready = True

            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                manager=manager,
            )
            with unittest.mock.patch(
                "cute_tool.tool.e2b_sandbox_backend."
                "ensure_e2b_code_interpreter_ready",
                ready,
            ):
                try:
                    result = executor.execute("print('recovered')\n")
                    self.assertIn("recovered", result.stdout)
                    self.assertEqual([first, second], attempts)
                finally:
                    self._close_test_executor(executor)

    def test_e2b_pushes_declared_skill_once(self):
        with tempfile.TemporaryDirectory() as workspace, tempfile.TemporaryDirectory() as library:
            previous_skill_root = os.environ.get("SKILL_LIBRARY_ROOT")
            os.environ["SKILL_LIBRARY_ROOT"] = library
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            skill_dir = Path(library) / "demo-skill"
            (skill_dir / "scripts").mkdir(parents=True)
            (skill_dir / "SKILL.md").write_text("demo", encoding="utf-8")
            (skill_dir / "scripts" / "helper.py").write_text(
                "VALUE = 1\n", encoding="utf-8"
            )
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
                skill_library_root=library,
            )
            try:
                executor.execute("print('first')", skills=["demo-skill"])
                remote = "/home/user/workspace/.cute-system-skills/demo-skill/scripts/helper.py"
                self.assertIn(b"VALUE = 1", fake.files.store[remote])
                writes_after_first = fake.files.write_files_count

                executor.execute("print('second')", skills=["demo-skill"])

                self.assertEqual(writes_after_first, fake.files.write_files_count)
            finally:
                self._close_test_executor(executor)
                if previous_skill_root is None:
                    os.environ.pop("SKILL_LIBRARY_ROOT", None)
                else:
                    os.environ["SKILL_LIBRARY_ROOT"] = previous_skill_root

    def test_jupyter_png_result_is_not_materialized_as_artifact(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="workspace",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            fake = _FakeSandbox()
            fake.run_results = [
                SimpleNamespace(
                    png=base64.b64encode(b"jupyter-chart-preview").decode("ascii")
                )
            ]
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                result = executor.execute("print('chart preview only')")
                self.assertEqual([], result.produced_files)
                self.assertFalse((output_dir / "e2b_chart_0.png").exists())
            finally:
                self._close_test_executor(executor)

    def test_e2b_remote_delete_is_synchronized_back_to_workspace(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            target_dir = workspace_root / "tmp"
            target_dir.mkdir()
            (target_dir / "remove-me.txt").write_text(
                "remove", encoding="utf-8"
            )
            keep = target_dir / "keep-me.txt"
            keep.write_text("keep this file", encoding="utf-8")
            policy = build_permission_policy(
                profile="workspace",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                result = executor.execute(
                    "from pathlib import Path\n"
                    "Path('tmp/remove-me.txt').unlink()\n"
                )
            finally:
                self._close_test_executor(executor)

            self.assertFalse((target_dir / "remove-me.txt").exists())
            self.assertEqual(
                "keep this file", keep.read_text(encoding="utf-8")
            )
            self.assertIn(
                "workspace/tmp/remove-me.txt",
                result.workspace_sync["deletedLocal"],
            )

    def test_e2b_raises_execution_error(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: _FakeSandbox(),
            )
            try:
                with self.assertRaises(PythonSandboxExecutionError):
                    executor.execute("raise RuntimeError('boom')\n")
            finally:
                self._close_test_executor(executor)

    def test_missing_api_key_fails_fast_without_factory(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            reset_user_sandbox_manager()
            old = os.environ.pop("E2B_API_KEY", None)
            executor = E2BPythonSandboxExecutor(policy, timeout_seconds=5)
            try:
                with self.assertRaisesRegex(RuntimeError, "E2B_API_KEY"):
                    executor.execute("print(1)")
            finally:
                reset_user_sandbox_manager()
                if old is not None:
                    os.environ["E2B_API_KEY"] = old
                executor.close()

    def test_injects_file_and_main_name(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            script = workspace_root / "demo_run.py"
            script.write_text("# demo\n", encoding="utf-8")
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: _FakeSandbox(),
            )
            try:
                result = executor.execute(
                    "print(__name__)\nprint(__file__)\n",
                    source_file=str(script),
                )
                self.assertIn("__main__", result.stdout)
                self.assertIn("demo_run.py", result.stdout)
            finally:
                self._close_test_executor(executor)

    def test_same_owner_executes_reuse_one_sandbox_from_shared_manager(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            created: list[dict[str, object]] = []
            fake = _FakeSandbox()

            def factory(**kwargs):
                created.append(kwargs)
                return fake

            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=factory,
                start_reaper=False,
            )
            first = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="shared-session",
                manager=manager,
            )
            second = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="shared-session",
                manager=manager,
            )
            try:
                first.execute("print('first')")
                first.close()
                second.execute("print('second')")
                self.assertEqual(1, len(created))
                self.assertEqual(1, len(fake.created_contexts))
                self.assertEqual(
                    [fake.created_contexts[0].id] * 2,
                    [call["context_id"] for call in fake.run_code_calls],
                )
                self.assertFalse(fake.killed)
            finally:
                first.close()
                second.close()
                manager.shutdown()

    def test_second_execute_without_local_changes_skips_workspace_upload(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            (workspace_root / "unchanged.txt").write_text("same", encoding="utf-8")
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                executor.execute(
                    "from pathlib import Path\n"
                    "Path(build_output_path('generated.txt')).write_text('same', encoding='utf-8')"
                )
                writes_after_first = fake.files.write_files_count
                executor.execute("print('second')")
                self.assertEqual(writes_after_first, fake.files.write_files_count)
            finally:
                self._close_test_executor(executor)

    def test_uploads_local_input_files(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            input_dir = workspace_root / "input"
            output_dir.mkdir()
            input_dir.mkdir()
            seed = input_dir / "seed.csv"
            seed.write_bytes(b"a,1\n")
            policy = build_permission_policy(
                profile="analysis",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[{"name": "seed.csv", "path": str(seed)}],
            )
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                result = executor.execute(
                    "from pathlib import Path\n"
                    "text = Path(resolve_input_path('seed.csv')).read_text(encoding='utf-8')\n"
                    "Path(build_output_path('out.txt')).write_text(text, encoding='utf-8')\n"
                    "print(text.strip())\n"
                )
                self.assertIn("a,1", result.stdout)
                self.assertEqual(
                    "a,1\n", (output_dir / "out.txt").read_text(encoding="utf-8")
                )
                remote_seed = fake.files.store.get(f"{_REMOTE_ROOT}/input/seed.csv")
                self.assertEqual(b"a,1\n", remote_seed)
            finally:
                self._close_test_executor(executor)

    def test_workspace_profile_wrap_chdirs_to_workspace_root(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            output_dir = workspace_root / "output"
            output_dir.mkdir()
            policy = build_permission_policy(
                profile="workspace",
                workspace_root=str(workspace_root),
                output_dir=str(output_dir),
                input_files=[],
            )
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: _FakeSandbox(),
            )
            try:
                wrapped = executor._wrap_user_code("print(1)")
                self.assertIn(f"os.chdir({_REMOTE_ROOT!r})", wrapped)
                self.assertNotIn(f"os.chdir({(_REMOTE_ROOT + '/output')!r})", wrapped)
                self.assertNotIn("def build_output_path", wrapped)
                self.assertNotIn("def resolve_input_path", wrapped)
            finally:
                self._close_test_executor(executor)

    def test_e2b_creates_and_reuses_session_context(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                start_reaper=False,
            )
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="ctx-session",
                manager=manager,
            )
            try:
                first = executor.execute("marker = 'one'\nprint(marker)")
                second = executor.execute("print(marker)")
                row = manager.load_session_context("user:u1", "ctx-session")
                calls = list(fake.run_code_calls)
            finally:
                self._close_test_executor(executor)

            self.assertIn("one", first.stdout)
            self.assertIn("one", second.stdout)
            self.assertEqual(1, len(fake.created_contexts))
            context_id = fake.created_contexts[0].id
            self.assertEqual(context_id, row["context_id"])
            self.assertEqual("fake-sandbox", row["sandbox_id"])
            self.assertEqual([context_id, context_id], [c["context_id"] for c in calls])

    def test_e2b_sessions_do_not_share_kernel_state(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                start_reaper=False,
            )
            first = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="session-a",
                manager=manager,
            )
            second = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="session-b",
                manager=manager,
            )
            try:
                first.execute("probe = 'A'")
                second.execute("probe = 'B'")
                result = first.execute("print(probe)")
            finally:
                first.close()
                second.close()
                manager.shutdown()

            self.assertIn("A", result.stdout)
            self.assertEqual(2, len(fake.created_contexts))
            self.assertNotEqual(
                fake.created_contexts[0].id, fake.created_contexts[1].id
            )

    def test_e2b_recreates_context_when_context_disappears(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                start_reaper=False,
            )
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="recover-session",
                manager=manager,
            )
            try:
                executor.execute("value = 1")
                stale_id = executor._context_id
                fake._fail_once[stale_id] = "404 context not found"
                result = executor.execute("print('recovered')")
                row = manager.load_session_context(
                    "user:u1", "recover-session"
                )
                calls = list(fake.run_code_calls)
            finally:
                self._close_test_executor(executor)

            self.assertIn("recovered", result.stdout)
            self.assertEqual(2, len(fake.created_contexts))
            self.assertEqual(fake.created_contexts[1].id, row["context_id"])
            self.assertEqual(3, len(calls))
            self.assertEqual(stale_id, calls[1]["context_id"])
            self.assertEqual(row["context_id"], calls[2]["context_id"])

    def test_e2b_recreates_context_on_real_not_found_error(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                executor.execute("print('warm')")
                stale_id = executor._context_id
                fake._fail_once[stale_id] = "Context not found"
                fake._fail_once_type[stale_id] = "NotFoundException"
                result = executor.execute("print('recovered')")
            finally:
                self._close_test_executor(executor)

            self.assertIn("recovered", result.stdout)
            self.assertEqual(2, len(fake.created_contexts))

    def test_e2b_request_timeout_does_not_restart_context(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                executor.execute("print('warm')")
                context_id = executor._context_id
                fake._fail_once[context_id] = (
                    "Request timed out — the 'request_timeout' option can be used "
                    "to increase this timeout"
                )
                with self.assertRaisesRegex(RuntimeError, "Request timed out"):
                    executor.execute("print('again')")
            finally:
                self._close_test_executor(executor)

            self.assertEqual([], fake.restart_calls)
            self.assertEqual(1, len(fake.created_contexts))

    def test_e2b_sandbox_not_found_is_not_treated_as_context_loss(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                executor.execute("print('warm')")
                context_id = executor._context_id
                fake._fail_once[context_id] = "Sandbox not found"
                fake._fail_once_type[context_id] = "NotFoundException"
                with self.assertRaises(Exception) as raised:
                    executor.execute("print('again')")
            finally:
                self._close_test_executor(executor)

            self.assertIn("Sandbox not found", str(raised.exception))
            self.assertEqual(1, len(fake.created_contexts))

    def test_e2b_user_error_does_not_recreate_context(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                with self.assertRaises(PythonSandboxExecutionError):
                    executor.execute("raise RuntimeError('boom')")
                calls = list(fake.run_code_calls)
            finally:
                self._close_test_executor(executor)

            self.assertEqual(1, len(fake.created_contexts))
            self.assertEqual(1, len(calls))

    def test_e2b_timeout_restarts_context_and_next_execute_works(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            fake = _FakeSandbox()
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                sandbox_factory=lambda **kwargs: fake,
            )
            try:
                with self.assertRaises(TimeoutError):
                    executor.execute("while True: pass")
                context_id = executor._context_id
                result = executor.execute("print('after-timeout')")
            finally:
                self._close_test_executor(executor)

            self.assertEqual([context_id], fake.restart_calls)
            self.assertIn("after-timeout", result.stdout)
            self.assertEqual(1, len(fake.created_contexts))

    def test_e2b_evicts_oldest_session_context_over_limit(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            clock = [100.0]
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                time_fn=lambda: clock[0],
                start_reaper=False,
            )
            owner = "user:u1"
            for index in range(8):
                manager.save_session_context(
                    owner, f"old-{index}", "fake-sandbox", f"stored-{index}"
                )
            clock[0] = 1000.0
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key=owner,
                session_id="new-session",
                manager=manager,
            )
            try:
                executor.execute("print('new')")
                rows = manager.oldest_session_contexts(owner, 20)
            finally:
                self._close_test_executor(executor)

            self.assertIn("stored-0", fake.removed_context_ids)
            self.assertEqual(8, len(rows))
            self.assertNotIn("old-0", [str(row["session_id"]) for row in rows])

    def test_e2b_session_context_disabled_uses_default_kernel(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                start_reaper=False,
            )
            previous = os.environ.get("E2B_SESSION_CONTEXT_ENABLED")
            os.environ["E2B_SESSION_CONTEXT_ENABLED"] = "false"
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key="user:u1",
                session_id="off-session",
                manager=manager,
            )
            try:
                executor.execute("print('plain')")
                row = manager.load_session_context("user:u1", "off-session")
                calls = list(fake.run_code_calls)
            finally:
                executor.close()
                manager.shutdown()
                if previous is None:
                    os.environ.pop("E2B_SESSION_CONTEXT_ENABLED", None)
                else:
                    os.environ["E2B_SESSION_CONTEXT_ENABLED"] = previous

            self.assertEqual([], fake.created_contexts)
            self.assertEqual([None], [call["context_id"] for call in calls])
            self.assertIsNone(row)

    def test_e2b_context_limit_protects_recently_active_sessions(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            clock = [100.0]
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                time_fn=lambda: clock[0],
                start_reaper=False,
            )
            owner = "user:u1"
            for index in range(8):
                manager.save_session_context(
                    owner, f"busy-{index}", "fake-sandbox", f"stored-{index}"
                )
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key=owner,
                session_id="new-session",
                manager=manager,
            )
            try:
                with self.assertRaisesRegex(RuntimeError, "已达上限"):
                    executor.execute("print('new')")
                rows = manager.oldest_session_contexts(owner, 20)
            finally:
                self._close_test_executor(executor)

            self.assertEqual([], fake.removed_context_ids)
            self.assertEqual(8, len(rows))

    def test_e2b_does_not_evict_context_of_running_session(self):
        with tempfile.TemporaryDirectory() as workspace:
            workspace_root = Path(workspace) / "home-data" / "u1" / "home" / "workspace"
            workspace_root.mkdir(parents=True, exist_ok=True)
            policy = _policy_for(workspace_root)
            manager_dir = workspace_root.parents[3] / "manager"
            manager_dir.mkdir()
            fake = _FakeSandbox()
            clock = [100.0]
            manager = UserSandboxManager(
                db_path=str(manager_dir / "manager.sqlite"),
                create_fn=lambda *args, **kwargs: fake,
                time_fn=lambda: clock[0],
                start_reaper=False,
            )
            owner = "user:u1"
            for index in range(8):
                manager.save_session_context(
                    owner, f"old-{index}", "fake-sandbox", f"stored-{index}"
                )
            clock[0] = 1000.0
            manager.enter_session(owner, "old-0")
            executor = E2BPythonSandboxExecutor(
                policy,
                timeout_seconds=15,
                owner_key=owner,
                session_id="new-session",
                manager=manager,
            )
            try:
                executor.execute("print('new')")
                rows = manager.oldest_session_contexts(owner, 20)
            finally:
                manager.leave_session(owner, "old-0")
                self._close_test_executor(executor)
                manager.shutdown()

            self.assertNotIn("stored-0", fake.removed_context_ids)
            self.assertIn("stored-1", fake.removed_context_ids)
            self.assertIn("old-0", [str(row["session_id"]) for row in rows])


if __name__ == "__main__":
    unittest.main()
