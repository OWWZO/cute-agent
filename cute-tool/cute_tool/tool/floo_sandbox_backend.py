"""Floo cloud sandbox backend for code_interpreter / code_execution.

Flow: create one Floo sandbox for this executor -> upload the session
workspace files that differ -> run the code with ``python3`` -> download
new/changed files -> terminate on close.

Selected with ``CODE_SANDBOX_BACKEND=floo``. Requires the optional
``floo-sandbox`` package (``pip install floo-sandbox``) and a Floo API key
in ``FLOO_API_KEY`` (``FLOO_KEY`` is accepted as an alias). The bash and
desktop tools still require the local or E2B backend; this backend covers
the Python code-execution surface, mirroring ``E2BPythonSandboxExecutor``.
Unlike E2B there is no per-user sandbox pool or persistent kernel: each
executor owns one sandbox and each ``execute`` is a fresh ``python3``
process in the same workspace, so files persist across calls on one
executor but in-memory variables do not.
"""

from __future__ import annotations

import hashlib
import json
import mimetypes
import posixpath
import threading
import time
from pathlib import Path
from typing import Any

from loguru import logger

from cute_tool.tool.code_interpreter_policy import CodeInterpreterPermissionPolicy
from cute_tool.tool.python_sandbox_executor import (
    PythonSandboxExecutionError,
    PythonSandboxExecutionResult,
)
from cute_tool.tool.sandbox_backend_config import (
    get_floo_app_name,
    get_floo_sandbox_timeout_seconds,
    get_floo_workdir,
    require_floo_api_key,
)

_SKIP_DIRS = {".git", "__pycache__", ".venv", "node_modules"}
_RUNNER_PATH = "/tmp/cute_floo_runner.py"

# Remote helper: sha256 of every file under the workdir, as JSON on stdout.
_HASH_SCRIPT = (
    "import hashlib,json,os,sys\n"
    "root=sys.argv[1]; out={}\n"
    "for dirpath,dirnames,filenames in os.walk(root):\n"
    "    dirnames[:]=[d for d in dirnames if d not in {'.git','__pycache__','.venv','node_modules'}]\n"
    "    for name in filenames:\n"
    "        path=os.path.join(dirpath,name)\n"
    "        try:\n"
    "            out[os.path.relpath(path,root)]=hashlib.sha256(open(path,'rb').read()).hexdigest()\n"
    "        except OSError:\n"
    "            pass\n"
    "print(json.dumps(out))\n"
)


def _sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class FlooPythonSandboxExecutor:
    """One Floo sandbox session with the same surface as the E2B executor."""

    def __init__(
        self,
        policy: CodeInterpreterPermissionPolicy,
        timeout_seconds: float = 120.0,
        initial_variables: dict[str, Any] | None = None,
        *,
        sandbox_factory: Any | None = None,
        owner_key: str | None = None,
        session_id: str | None = None,
        manager: Any | None = None,
        skill_library_root: str | Path | None = None,
        disabled_skill_names: set[str] | None = None,
    ):
        self._policy = policy
        self._timeout_seconds = float(timeout_seconds)
        self._initial_variables = dict(initial_variables or {})
        self._sandbox_factory = sandbox_factory
        self._owner_key = (owner_key or "").strip() or "visitor:anonymous"
        self._session_id = (session_id or "").strip() or "anonymous"
        # The E2B user-sandbox pool has no Floo counterpart yet; accepted for
        # facade parity and intentionally unused.
        self._manager = manager
        self._skill_library_root = (
            Path(skill_library_root) if skill_library_root else None
        )
        self._disabled_skill_names = {
            str(name).strip()
            for name in (disabled_skill_names or set())
            if name and str(name).strip()
        }
        self._local_workspace = Path(policy.workspace_root).resolve()
        self._local_output = Path(policy.output_dir).resolve()
        self._remote_workspace = get_floo_workdir()
        self._sandbox: Any | None = None
        self._lock = threading.Lock()
        self._produced_by_path: dict[str, dict[str, Any]] = {}
        self._last_sync: dict[str, Any] = self._sync_payload([], [])

    # -- public surface (same shape as E2BPythonSandboxExecutor) -----------

    def execute(
        self,
        code: str,
        source_file: str | None = None,
        *,
        skills: list[str] | None = None,
    ) -> PythonSandboxExecutionResult:
        with self._lock:
            sandbox = self._ensure_started()
            uploaded = self._upload_workspace(sandbox, skills or [])
            before = self._remote_hashes(sandbox)
            sandbox.filesystem.write_text(
                self._wrap_user_code(code, source_file=source_file), _RUNNER_PATH
            )
            started_at = time.monotonic()
            process = sandbox.exec(
                "python3",
                _RUNNER_PATH,
                timeout=max(1, int(self._timeout_seconds)),
                workdir=self._remote_workspace,
            )
            stdout = process.stdout.read() or ""
            stderr = process.stderr.read() or ""
            returncode = process.wait()
            duration_ms = int((time.monotonic() - started_at) * 1000)

            downloaded = self._download_changed(sandbox, before)
            self._last_sync = self._sync_payload(uploaded, downloaded)
            produced = self._produced_from_downloaded(downloaded)
            for item in produced:
                self._produced_by_path[str(item["file_path"])] = item

            if returncode == -1:  # floo-sandbox reports exec timeout as -1
                raise TimeoutError(
                    f"Floo sandbox exceeded {self._timeout_seconds:.0f}s"
                )
            if returncode != 0:
                raise PythonSandboxExecutionError(
                    {
                        "stdout": stdout,
                        "stderr": stderr,
                        "error": stderr.strip().splitlines()[-1]
                        if stderr.strip()
                        else f"exit code {returncode}",
                        "produced_files": produced,
                        "result": None,
                        "duration_ms": duration_ms,
                        "returncode": returncode,
                        "workspace_sync": self._last_sync,
                    }
                )
            return PythonSandboxExecutionResult(
                stdout=stdout,
                stderr=stderr,
                produced_files=produced,
                result=None,
                duration_ms=duration_ms,
                stdout_truncated=False,
                stderr_truncated=False,
                returncode=0,
                workspace_sync=self._last_sync,
            )

    def produced_files(self) -> list[dict[str, Any]]:
        return list(self._produced_by_path.values())

    def workspace_sync(self) -> dict[str, Any]:
        return dict(self._last_sync)

    def close(self) -> None:
        sandbox, self._sandbox = self._sandbox, None
        if sandbox is None:
            return
        try:
            sandbox.terminate()
        except Exception as exc:  # closing must not mask the execution result
            logger.warning("[floo] sandbox terminate failed: {}", exc)

    # -- sandbox lifecycle --------------------------------------------------

    def _ensure_started(self) -> Any:
        if self._sandbox is not None:
            return self._sandbox
        if self._sandbox_factory is not None:
            self._sandbox = self._sandbox_factory()
        else:
            require_floo_api_key()
            try:
                import floo_sandbox
            except ImportError as exc:
                raise RuntimeError(
                    "CODE_SANDBOX_BACKEND=floo requires the floo-sandbox "
                    "package: pip install floo-sandbox"
                ) from exc
            app = floo_sandbox.App.lookup(
                get_floo_app_name(), create_if_missing=True
            )
            self._sandbox = floo_sandbox.Sandbox.create(
                app=app,
                image=floo_sandbox.Image.debian_slim(),
                timeout=get_floo_sandbox_timeout_seconds(self._timeout_seconds),
            )
        self._sandbox.filesystem.make_directory(self._remote_workspace)
        logger.info(
            "[floo] sandbox started owner={} session={} workdir={}",
            self._owner_key,
            self._session_id,
            self._remote_workspace,
        )
        return self._sandbox

    # -- workspace sync -----------------------------------------------------

    def _local_files(self, skills: list[str]) -> dict[str, Path]:
        """Relative workspace path -> local file, including requested skills."""
        files: dict[str, Path] = {}
        roots: list[tuple[Path, str]] = [(self._local_workspace, "")]
        if self._skill_library_root is not None:
            for name in dict.fromkeys(skills):
                if name in self._disabled_skill_names:
                    continue
                skill_dir = self._skill_library_root / name
                if skill_dir.is_dir():
                    roots.append((skill_dir, f"skills/{name}"))
        for root, prefix in roots:
            if not root.is_dir():
                continue
            for path in sorted(root.rglob("*")):
                if not path.is_file() or path.is_symlink():
                    continue
                rel = path.relative_to(root)
                if _SKIP_DIRS.intersection(rel.parts):
                    continue
                key = f"{prefix}/{rel.as_posix()}" if prefix else rel.as_posix()
                files[key] = path
        # Input files staged outside the workspace land under input/<name>.
        for name, raw in self._policy.input_file_paths.items():
            path = Path(raw)
            if path.is_file() and self._local_workspace not in path.resolve().parents:
                files.setdefault(f"input/{Path(name).name}", path)
        return files

    def _upload_workspace(self, sandbox: Any, skills: list[str]) -> list[str]:
        remote = self._remote_hashes(sandbox)
        uploaded: list[str] = []
        for rel, path in self._local_files(skills).items():
            data = path.read_bytes()
            if remote.get(rel) == _sha256(data):
                continue
            sandbox.filesystem.write_bytes(
                data, posixpath.join(self._remote_workspace, rel)
            )
            uploaded.append(rel)
        return uploaded

    def _download_changed(
        self, sandbox: Any, before: dict[str, str]
    ) -> list[str]:
        after = self._remote_hashes(sandbox)
        downloaded: list[str] = []
        for rel, digest in sorted(after.items()):
            if before.get(rel) == digest:
                continue
            local_path = (self._local_workspace / rel).resolve()
            if self._local_workspace not in local_path.parents:
                continue  # never write outside the session workspace
            data = sandbox.filesystem.read_bytes(
                posixpath.join(self._remote_workspace, rel)
            )
            local_path.parent.mkdir(parents=True, exist_ok=True)
            local_path.write_bytes(data)
            downloaded.append(rel)
        return downloaded

    def _remote_hashes(self, sandbox: Any) -> dict[str, str]:
        process = sandbox.exec(
            "python3", "-c", _HASH_SCRIPT, self._remote_workspace, timeout=120
        )
        out = process.stdout.read() or ""
        if process.wait() != 0:
            return {}
        try:
            parsed = json.loads(out.strip().splitlines()[-1])
        except (ValueError, IndexError):
            return {}
        return {str(k): str(v) for k, v in parsed.items()} if isinstance(parsed, dict) else {}

    def _produced_from_downloaded(
        self, changed: list[str]
    ) -> list[dict[str, Any]]:
        produced: list[dict[str, Any]] = []
        for rel in changed:
            local_path = (self._local_workspace / rel).resolve()
            if not local_path.is_file():
                continue
            mime_type, _ = mimetypes.guess_type(local_path.name)
            produced.append(
                {
                    "file_path": str(local_path),
                    "relative_path": rel,
                    "name": local_path.name,
                    "size": local_path.stat().st_size,
                    "mime_type": mime_type or "application/octet-stream",
                }
            )
        return produced

    def _sync_payload(
        self, uploaded: list[str], downloaded: list[str]
    ) -> dict[str, Any]:
        return {
            "backend": "floo",
            "status": "ok",
            "uploaded": list(dict.fromkeys(uploaded)),
            "downloaded": list(dict.fromkeys(downloaded)),
            "deletedLocal": [],
            "deletedRemote": [],
            "ignoredDeletes": [],
            "conflicts": [],
            "warnings": [],
            "stateVersion": 0,
            "deletionSyncEnabled": False,
        }

    # -- code wrapping ------------------------------------------------------

    def _remote_output(self) -> str:
        try:
            rel = self._local_output.relative_to(self._local_workspace)
            return posixpath.join(self._remote_workspace, rel.as_posix())
        except ValueError:
            return posixpath.join(self._remote_workspace, "output")

    def _wrap_user_code(
        self, code: str, *, source_file: str | None = None
    ) -> str:
        remote_inputs = {}
        for name, raw in self._policy.input_file_paths.items():
            path = Path(raw).resolve()
            try:
                rel = path.relative_to(self._local_workspace).as_posix()
            except ValueError:
                rel = f"input/{Path(name).name}"
            remote_inputs[name] = posixpath.join(self._remote_workspace, rel)
        bootstrap = {
            "workspace_root": self._remote_workspace,
            "output_dir": self._remote_output(),
            "input_file_paths": remote_inputs,
            "initial_variables": self._initial_variables,
        }
        return (
            "import json as _json, os as _os\n"
            "from pathlib import Path\n"
            f"_cfg = _json.loads({json.dumps(json.dumps(bootstrap, default=str))})\n"
            "workspace_root = _cfg['workspace_root']\n"
            "output_dir = _cfg['output_dir']\n"
            "input_file_paths = _cfg['input_file_paths']\n"
            "globals().update(_cfg['initial_variables'])\n"
            "_os.makedirs(output_dir, exist_ok=True)\n"
            "_os.chdir(workspace_root)\n"
            "def build_output_path(file_name):\n"
            "    target = Path(output_dir).joinpath(file_name)\n"
            "    target.parent.mkdir(parents=True, exist_ok=True)\n"
            "    return str(target)\n"
            "def build_workspace_path(file_name):\n"
            "    target = Path(workspace_root).joinpath(file_name)\n"
            "    target.parent.mkdir(parents=True, exist_ok=True)\n"
            "    return str(target)\n"
            "def resolve_input_path(file_name):\n"
            "    key = (file_name or '').strip().replace('\\\\', '/')\n"
            "    if key in input_file_paths:\n"
            "        return input_file_paths[key]\n"
            "    base = Path(key).name\n"
            "    if base in input_file_paths:\n"
            "        return input_file_paths[base]\n"
            "    exact = Path(workspace_root).joinpath(key)\n"
            "    if exact.is_file():\n"
            "        return str(exact)\n"
            "    raise FileNotFoundError(file_name)\n"
            "def read_text_file(file_name):\n"
            "    return Path(resolve_input_path(file_name)).read_text(encoding='utf-8')\n"
            "def write_text_file(file_name, content):\n"
            "    target = Path(build_workspace_path(file_name))\n"
            "    target.write_text(str(content), encoding='utf-8')\n"
            "    return str(target)\n"
            f"__file__ = {posixpath.join(self._remote_workspace, '__last_source__.py')!r}\n"
            "__name__ = '__main__'\n"
            f"exec(compile({code!r}, __file__, 'exec'), globals())\n"
        )
