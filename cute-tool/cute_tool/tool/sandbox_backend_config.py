"""Code-execution sandbox backend selection (local subprocess, E2B or Floo cloud)."""

from __future__ import annotations

import os
import shlex
import threading
from pathlib import Path
from typing import Any, Literal

from cute_tool.tool.e2b_file_upload import write_e2b_files

SandboxBackendName = Literal["local", "e2b", "floo"]

_DEFAULT_E2B_WORKDIR = "/home/user/workspace"
_DEFAULT_FLOO_WORKDIR = "/workspace"
_DEFAULT_FLOO_APP_NAME = "cute-agent"
_DEFAULT_BACKEND: SandboxBackendName = "local"
_DEFAULT_FULL_PAUSE_DEBOUNCE_SEC = 3
_DEFAULT_FS_ONLY_IDLE_SEC = 1200
_DEFAULT_USER_OPERATING_HOLD_SEC = 600
_DEFAULT_SESSION_CONTEXT_ENABLED = True
_DEFAULT_MAX_SESSION_CONTEXTS = 8
_DEFAULT_JUPYTER_READY_TIMEOUT_SEC = 90
_E2B_DESKTOP_CHROMIUM_COMMAND = "/usr/local/bin/ensure_desktop_chromium.sh"
_E2B_DESKTOP_CHROMIUM_STAGING_PATH = "/tmp/cute-ensure-desktop-chromium.sh"
_E2B_DESKTOP_CHROMIUM_HEALTH_CHECK = (
    "browser_pid=$(pgrep -u user -f "
    "'^/usr/bin/chromium --no-sandbox --no-first-run "
    "--disable-dev-shm-usage .*--user-data-dir=/home/user/.opencli/chromium-visible' "
    "| head -n1); "
    'test -n "$browser_pid" && kill -0 "$browser_pid" && '
    "grep -z -q '^DISPLAY=:0$' \"/proc/$browser_pid/environ\""
)


def get_sandbox_backend() -> SandboxBackendName:
    raw = (os.getenv("CODE_SANDBOX_BACKEND") or _DEFAULT_BACKEND).strip().lower()
    if raw in {"local", "e2b", "floo"}:
        return raw  # type: ignore[return-value]
    raise ValueError(
        f"Unsupported CODE_SANDBOX_BACKEND={raw!r}; "
        "expected 'local', 'e2b' or 'floo'"
    )


def require_e2b_api_key() -> str:
    api_key = (os.getenv("E2B_API_KEY") or "").strip()
    if not api_key:
        raise RuntimeError(
            "CODE_SANDBOX_BACKEND=e2b 但未配置 E2B_API_KEY；"
            "生产环境请配置密钥，本地调试可设 CODE_SANDBOX_BACKEND=local"
        )
    return api_key


def require_floo_api_key() -> str:
    """Floo API key from FLOO_API_KEY (the floo-sandbox SDK variable).

    FLOO_KEY is accepted as an alias and mirrored into FLOO_API_KEY so the
    SDK, which reads the environment itself, sees it.
    """
    api_key = (os.getenv("FLOO_API_KEY") or "").strip()
    if not api_key:
        api_key = (os.getenv("FLOO_KEY") or "").strip()
        if api_key:
            os.environ["FLOO_API_KEY"] = api_key
    if not api_key:
        raise RuntimeError(
            "CODE_SANDBOX_BACKEND=floo but no Floo API key is configured; "
            "set FLOO_API_KEY (see https://getfloo.com/docs/guides/mcp), "
            "or use CODE_SANDBOX_BACKEND=local for local debugging"
        )
    return api_key


def get_floo_app_name() -> str:
    return (os.getenv("FLOO_APP_NAME") or "").strip() or _DEFAULT_FLOO_APP_NAME


def get_floo_workdir() -> str:
    value = (os.getenv("FLOO_WORKDIR") or _DEFAULT_FLOO_WORKDIR).strip()
    return value.rstrip("/") or _DEFAULT_FLOO_WORKDIR


def get_floo_sandbox_timeout_seconds(exec_timeout_seconds: float) -> int:
    """Sandbox lifetime (seconds). Must outlive a single exec timeout."""
    raw = (os.getenv("FLOO_TIMEOUT_SEC") or "").strip()
    if raw:
        return max(60, int(raw))
    return max(300, int(exec_timeout_seconds) + 120)


def get_e2b_template() -> str | None:
    value = (os.getenv("E2B_TEMPLATE") or "").strip()
    return value or None


def get_e2b_workdir() -> str:
    value = (os.getenv("E2B_WORKDIR") or _DEFAULT_E2B_WORKDIR).strip()
    return value.rstrip("/") or _DEFAULT_E2B_WORKDIR


def get_e2b_sandbox_timeout_seconds(exec_timeout_seconds: float) -> int:
    """Sandbox lifetime (seconds). Must outlive a single exec timeout."""
    raw = (os.getenv("E2B_TIMEOUT_SEC") or "").strip()
    if raw:
        return max(60, int(raw))
    return max(300, int(exec_timeout_seconds) + 120)


def get_e2b_sandbox_effective_timeout_seconds(
    exec_timeout_seconds: float, timeout_floor: int = 0
) -> int:
    """Sandbox lifetime that is safe for this call and never shortens the floor."""
    raw = (os.getenv("E2B_TIMEOUT_SEC") or "").strip()
    base = int(raw) if raw else int(exec_timeout_seconds) + 120
    return max(300, base, int(timeout_floor or 0))


_E2B_PROXY_DISABLED = frozenset({"", "0", "none", "off", "direct", "false"})


def get_e2b_proxy() -> str | None:
    """返回 E2B SDK 专用代理地址。

    E2B_PROXY 优先；未单独配置时兼容复用现有网页抓取代理。
    显式留空 / off / direct / none 表示直连，不回退到网页代理。
    返回值会直接传给 Sandbox/Template SDK，不修改进程级 HTTP_PROXY。
    """
    if "E2B_PROXY" in os.environ:
        value = os.environ.get("E2B_PROXY", "").strip()
        if value.lower() in _E2B_PROXY_DISABLED:
            return None
        return value
    fallback = (os.getenv("PROXY") or "").strip()
    return fallback or None


def get_e2b_full_pause_debounce_sec() -> float:
    raw = (os.getenv("E2B_FULL_PAUSE_DEBOUNCE_SEC") or "").strip()
    if raw:
        return max(0.05, float(raw))
    return float(_DEFAULT_FULL_PAUSE_DEBOUNCE_SEC)


def get_e2b_fs_only_idle_sec() -> float:
    raw = (os.getenv("E2B_FS_ONLY_IDLE_SEC") or "").strip()
    if raw:
        return max(1.0, float(raw))
    return float(_DEFAULT_FS_ONLY_IDLE_SEC)


def get_e2b_user_operating_hold_sec() -> float:
    raw = (os.getenv("E2B_USER_OPERATING_HOLD_SEC") or "").strip()
    if raw:
        return max(1.0, float(raw))
    return float(_DEFAULT_USER_OPERATING_HOLD_SEC)


def get_e2b_session_context_enabled() -> bool:
    """每个会话独立 code context 的开关，默认开启。"""
    raw = (os.getenv("E2B_SESSION_CONTEXT_ENABLED") or "").strip().lower()
    if not raw:
        return _DEFAULT_SESSION_CONTEXT_ENABLED
    if raw in {"1", "true", "yes", "on"}:
        return True
    if raw in {"0", "false", "no", "off"}:
        return False
    raise ValueError(f"Unsupported E2B_SESSION_CONTEXT_ENABLED={raw!r}")


def get_e2b_max_session_contexts() -> int:
    raw = (os.getenv("E2B_MAX_SESSION_CONTEXTS") or "").strip()
    if raw:
        return max(1, int(raw))
    return _DEFAULT_MAX_SESSION_CONTEXTS


def get_e2b_sandbox_db_path() -> str:
    raw = (os.getenv("E2B_SANDBOX_DB_PATH") or "").strip()
    if raw:
        return raw
    return (os.getenv("SQLITE_DB_PATH") or "").strip() or "autobots.db"


def build_e2b_create_kwargs(
    exec_timeout_seconds: float, *, timeout_override: int | None = None
) -> dict[str, Any]:
    """Create 参数沿用当前 template / timeout / proxy，不改沙箱规格。"""
    timeout = (
        max(300, int(timeout_override))
        if timeout_override is not None
        else get_e2b_sandbox_timeout_seconds(exec_timeout_seconds)
    )
    kwargs: dict[str, Any] = {
        "timeout": timeout,
        "lifecycle": {"on_timeout": "pause"},
    }
    template = get_e2b_template()
    if template:
        kwargs["template"] = template
    proxy = get_e2b_proxy()
    if proxy:
        kwargs["proxy"] = proxy
    return kwargs


def create_e2b_sandbox(
    exec_timeout_seconds: float,
    *,
    timeout_override: int | None = None,
    factory: Any | None = None,
    api_key: str | None = None,
) -> Any:
    kwargs = build_e2b_create_kwargs(
        exec_timeout_seconds, timeout_override=timeout_override
    )
    if factory is None:
        from e2b_code_interpreter import Sandbox

        kwargs["api_key"] = api_key or require_e2b_api_key()
        return Sandbox.create(**kwargs)
    kwargs.setdefault("api_key", api_key or "test-key")
    return factory(**kwargs)


def get_e2b_sandbox_info(sandbox_id: str) -> Any:
    """Return E2B's authoritative sandbox state for an existing binding."""
    from e2b_code_interpreter import Sandbox

    kwargs: dict[str, Any] = {"api_key": require_e2b_api_key()}
    proxy = get_e2b_proxy()
    if proxy:
        kwargs["proxy"] = proxy
    return Sandbox.get_info(sandbox_id, **kwargs)


def connect_e2b_sandbox(
    sandbox_id: str,
    *,
    timeout_sec: int | None = None,
    factory: Any | None = None,
    api_key: str | None = None,
) -> Any:
    if factory is not None:
        try:
            return factory(sandbox_id, timeout=timeout_sec)
        except TypeError:
            return factory(sandbox_id=sandbox_id, timeout=timeout_sec)
    from e2b_code_interpreter import Sandbox

    kwargs: dict[str, Any] = {"api_key": api_key or require_e2b_api_key()}
    proxy = get_e2b_proxy()
    if proxy:
        kwargs["proxy"] = proxy
    return Sandbox._cls_connect_sandbox(sandbox_id, timeout=timeout_sec, **kwargs)


def pause_e2b_sandbox(sandbox: Any, keep_memory: bool = True) -> bool:
    pause = getattr(sandbox, "pause", None)
    if not callable(pause):
        return False
    try:
        return bool(pause(keep_memory=keep_memory))
    except TypeError:
        return bool(pause())


def set_e2b_sandbox_timeout(sandbox: Any, timeout_sec: int) -> None:
    setter = getattr(sandbox, "set_timeout", None)
    if callable(setter):
        setter(timeout_sec)


def ensure_e2b_code_interpreter_ready(
    sandbox: Any, *, timeout_sec: float = _DEFAULT_JUPYTER_READY_TIMEOUT_SEC
) -> None:
    """Restart Jupyter when a resumed E2B sandbox leaves its service stopped."""
    completed = threading.Event()
    outcome: dict[str, BaseException] = {}

    def probe() -> None:
        try:
            _probe_e2b_code_interpreter(sandbox)
        except BaseException as exc:
            outcome["error"] = exc
        finally:
            completed.set()

    worker = threading.Thread(
        target=probe,
        name="e2b-jupyter-readiness",
        daemon=True,
    )
    worker.start()
    if not completed.wait(timeout=max(0.01, float(timeout_sec))):
        raise TimeoutError(
            f"E2B Jupyter readiness timed out after {float(timeout_sec):.0f}s"
        )
    error = outcome.get("error")
    if error is not None:
        if isinstance(error, Exception):
            raise error
        raise RuntimeError(f"E2B Jupyter readiness failed: {error}")


def _probe_e2b_code_interpreter(sandbox: Any) -> None:
    """Start Jupyter, then restart its Code Interpreter gateway outside the caller's wait loop."""
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        raise RuntimeError("E2B sandbox does not support commands.run")

    try:
        health = run(
            "curl -fsS --max-time 1 http://127.0.0.1:49999/health >/dev/null",
            timeout=5,
        )
        if getattr(health, "exit_code", 0) in (None, 0) and not getattr(
            health, "error", None
        ):
            return
    except Exception:
        pass

    command = (
        "set -u; "
        "sudo systemctl daemon-reload && sudo systemctl start jupyter || exit 1; "
        "for attempt in $(seq 1 30); do "
        "if sudo curl --unix-socket /run/e2b-jupyter/server.sock -fsS --max-time 1 "
        "http://localhost/api/status >/dev/null 2>&1 || "
        "curl -fsS --max-time 1 http://127.0.0.1:8888/api/status >/dev/null; "
        "then break; fi; sleep 1; done; "
        "if ! (sudo curl --unix-socket /run/e2b-jupyter/server.sock -fsS --max-time 1 "
        "http://localhost/api/status >/dev/null 2>&1 || "
        "curl -fsS --max-time 1 http://127.0.0.1:8888/api/status >/dev/null); "
        "then echo 'Jupyter server did not become healthy' >&2; exit 1; fi; "
        "sudo systemctl reset-failed code-interpreter >/dev/null 2>&1 || true; "
        "sudo systemctl restart code-interpreter || exit 1; "
        "for attempt in $(seq 1 30); do "
        "if curl -fsS --max-time 1 http://127.0.0.1:49999/health >/dev/null; "
        "then exit 0; fi; sleep 1; done; "
        "echo 'Code Interpreter service failed to start on port 49999' >&2; "
        "exit 1"
    )
    try:
        result = run(command, timeout=100)
    except Exception as exc:
        raise RuntimeError(
            f"Code Interpreter Jupyter service failed to start: {exc}"
        ) from exc
    exit_code = getattr(result, "exit_code", 0)
    if exit_code not in (None, 0):
        detail = " ".join(
            part.strip()
            for part in (
                str(getattr(result, "stdout", "") or ""),
                str(getattr(result, "stderr", "") or ""),
            )
            if part and part.strip()
        )
        raise RuntimeError(detail or "Code Interpreter Jupyter service failed to start")


def ensure_e2b_desktop_chromium_ready(sandbox: Any) -> None:
    """Ensure the shared visible Chromium profile has a headed browser."""
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        raise RuntimeError("E2B sandbox does not support commands.run")

    try:
        result = _run_desktop_chromium_launcher(sandbox, run)
    except Exception as exc:
        try:
            health = run(_E2B_DESKTOP_CHROMIUM_HEALTH_CHECK, timeout=5)
            if getattr(health, "exit_code", 0) in (None, 0) and not getattr(
                health, "error", None
            ):
                return
        except Exception:
            pass
        raise RuntimeError(f"Desktop Chromium failed to start: {exc}") from exc

    exit_code = getattr(result, "exit_code", 0)
    if exit_code in (None, 0) and not getattr(result, "error", None):
        return
    detail = " ".join(
        part.strip()
        for part in (
            str(getattr(result, "stdout", "") or ""),
            str(getattr(result, "stderr", "") or ""),
        )
        if part and part.strip()
    )
    raise RuntimeError(detail or "Desktop Chromium failed to start")


def _run_desktop_chromium_launcher(sandbox: Any, run: Any) -> Any:
    try:
        result = run(_E2B_DESKTOP_CHROMIUM_COMMAND, user="root", timeout=120)
    except Exception as exc:
        if not _is_missing_desktop_chromium_launcher(exc):
            raise
        _install_desktop_chromium_launcher(sandbox, run)
        return run(_E2B_DESKTOP_CHROMIUM_COMMAND, user="root", timeout=120)

    detail = " ".join(
        str(part or "")
        for part in (
            getattr(result, "stdout", ""),
            getattr(result, "stderr", ""),
            getattr(result, "error", ""),
        )
    )
    exit_code = getattr(result, "exit_code", 0)
    if (exit_code not in (None, 0) or getattr(result, "error", None)) and (
        _is_missing_desktop_chromium_launcher(detail)
    ):
        _install_desktop_chromium_launcher(sandbox, run)
        return run(_E2B_DESKTOP_CHROMIUM_COMMAND, user="root", timeout=120)
    return result


def _is_missing_desktop_chromium_launcher(error: Any) -> bool:
    detail = str(error or "").casefold()
    return _E2B_DESKTOP_CHROMIUM_COMMAND.casefold() in detail and (
        "no such file" in detail or "not found" in detail
    )


def _install_desktop_chromium_launcher(sandbox: Any, run: Any) -> None:
    launcher = (
        Path(__file__).resolve().parents[2]
        / "scripts"
        / "e2b_template"
        / "ensure_desktop_chromium.sh"
    )
    if not launcher.is_file():
        raise RuntimeError(
            "Desktop Chromium launcher is missing locally; rebuild the E2B template "
            "or deploy scripts/e2b_template/ensure_desktop_chromium.sh"
        )

    files_api = getattr(sandbox, "files", None)
    if files_api is None:
        raise RuntimeError(
            "E2B sandbox has no files API to restore its desktop launcher"
        )
    write_e2b_files(
        files_api,
        [
            {
                "path": _E2B_DESKTOP_CHROMIUM_STAGING_PATH,
                "data": launcher.read_bytes(),
            }
        ],
        label="e2b_desktop_chromium_bootstrap",
    )
    install = (
        f"install -o root -g root -m 0755 "
        f"{shlex.quote(_E2B_DESKTOP_CHROMIUM_STAGING_PATH)} "
        f"{shlex.quote(_E2B_DESKTOP_CHROMIUM_COMMAND)} && "
        f"rm -f {shlex.quote(_E2B_DESKTOP_CHROMIUM_STAGING_PATH)}"
    )
    result = run(install, user="root", timeout=30)
    exit_code = getattr(result, "exit_code", 0)
    if exit_code not in (None, 0) or getattr(result, "error", None):
        detail = " ".join(
            str(part or "")
            for part in (
                getattr(result, "stdout", ""),
                getattr(result, "stderr", ""),
                getattr(result, "error", ""),
            )
        )
        raise RuntimeError(detail or "Failed to restore Desktop Chromium launcher")
