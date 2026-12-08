"""Direct Python execution for calling agents."""

from __future__ import annotations

import os
import ast
from pathlib import Path

from loguru import logger

from cute_tool.model.protocal import CodeExecutionRequest
from cute_tool.tool.code_interpreter_policy import build_permission_policy
from cute_tool.tool.python_sandbox_executor import (
    PythonSandboxExecutionError,
    PythonSandboxExecutor,
)
from cute_tool.tool.sandbox_backend_config import get_sandbox_backend
from cute_tool.tool.user_sandbox_manager import (
    SandboxBindingLostError,
    SandboxBindingUnavailableError,
)
from cute_tool.tool.e2b_skill_sync import (
    list_enabled_skill_names,
    resolve_configured_skill_root,
    resolve_skill_names,
)
from cute_tool.tool.e2b_session_sync import SyncResult, snapshot_local_files
from cute_tool.util.blocking_executor import run_blocking
from cute_tool.util.file_util import upload_file_by_path
from cute_tool.util.log_util import stage_timer
from cute_tool.util.path_safety import is_path_within_root

# cute-tool 包根：.../cute-tool/cute_tool/tool/this.py → parents[2] = cute-tool
_CUTE_TOOL_ROOT = Path(__file__).resolve().parents[2]
_DEFAULT_SKILL_OUTPUT = _CUTE_TOOL_ROOT / "skilloutput"


class CodeExecutionRequestError(ValueError):
    """调用方请求不满足 code_execution 契约。"""

    status_code = 400
    error_code = "INVALID_CODE_EXECUTION_REQUEST"


class WorkspaceRootNotAllowedError(CodeExecutionRequestError):
    """workspaceRoot 不在部署配置允许的目录内。"""

    status_code = 403
    error_code = "WORKSPACE_ROOT_NOT_ALLOWED"


async def execute_code(request: CodeExecutionRequest) -> dict:
    # 代码执行的生命周期固定为“语法检查 -> 沙箱执行 -> 上传产物”。
    # 工作区就是唯一读写根：不再有 input/、output/ 契约，也不预置任何目录。
    workspace = _workspace_path(request)
    workspace.mkdir(parents=True, exist_ok=True)
    output_dir = workspace
    source = _resolve_source(request, workspace)
    # 只给 __file__ 和 ast.parse 一个稳定的虚拟路径，不落盘。
    source_file = workspace / "__code_execution__.py"
    try:
        # 先做静态语法检查，语法错误不启动沙箱，也不产生运行时错误的误导信息。
        ast.parse(source, filename=str(source_file))
    except SyntaxError as exc:
        return _envelope(
            request,
            "error",
            str(exc),
            "",
            "",
            [],
            [],
            str(workspace),
            error_type="syntax",
            source_file=str(source_file),
            syntax_diagnostics=[
                {"line": exc.lineno, "column": exc.offset, "message": exc.msg}
            ],
        )

    skill_library_root = resolve_configured_skill_root(request.skill_library_root)
    disabled_skill_names = {
        str(name).strip()
        for name in (request.disabled_skill_names or [])
        if name and str(name).strip()
    }
    skill_names, missing_skills = resolve_skill_names(
        source,
        skill_library_root,
        disabled_skill_names,
    )
    if missing_skills:
        available = list_enabled_skill_names(skill_library_root, disabled_skill_names) \
            if skill_library_root is not None else []
        return _envelope(
            request,
            "error",
            "SKILL_NOT_FOUND: " + ", ".join(missing_skills)
            + "; available skills: " + (", ".join(available) or "<none>"),
            "",
            "",
            [],
            [],
            str(workspace),
            error_type="skill_not_found",
            source_file=str(source_file),
        )
    policy = build_permission_policy(
        profile=request.permission_profile,
        workspace_root=str(workspace),
        output_dir=str(output_dir),
        input_files=[],
    )
    # 权限策略和超时在执行器创建时固化，执行阶段只负责运行代码并收集结果。
    executor = PythonSandboxExecutor(
        policy,
        request.timeout_seconds,
        {},
        owner_key=request.owner_key or "visitor:anonymous",
        session_id=request.session_id or request.request_id,
        skill_library_root=skill_library_root,
        disabled_skill_names=disabled_skill_names,
    )
    execution_result = None
    execution_error = None
    backend = get_sandbox_backend()
    before_local = (
        snapshot_local_files(workspace, skip_top={"input", "skills"})
        if backend == "local"
        else {}
    )
    workspace_sync: dict = {}
    try:
        # 注入 __file__/__name__：优先 workspaceFile 真实路径，否则 __last_source__.py。
        logical_source = source_file
        if request.workspace_file:
            candidate = (workspace / request.workspace_file).resolve()
            if workspace in candidate.parents and candidate.is_file():
                logical_source = candidate
        with stage_timer(
            "code_execution", "execute", request.request_id
        ):
            execution_result = await run_blocking(
                executor.execute,
                source,
                source_file=str(logical_source),
                skills=skill_names,
            )
        status, error, stdout, stderr = (
            "ok",
            None,
            execution_result.stdout,
            execution_result.stderr,
        )
    except TimeoutError as exc:
        execution_error = exc
        status, error, stdout, stderr = "timeout", str(exc), "", ""
    except PythonSandboxExecutionError as exc:
        execution_error = exc
        status, error, stdout, stderr = "error", str(exc), exc.stdout, exc.stderr
    except (SandboxBindingLostError, SandboxBindingUnavailableError):
        raise
    except Exception as exc:
        execution_error = exc
        status, error, stdout, stderr = "error", str(exc), "", ""
    finally:
        # 即使超时或执行器抛出异常，也要先快照产物再关闭进程/资源，保证结果可回传。
        produced_files = executor.produced_files()
        sync_reader = getattr(executor, "workspace_sync", None)
        workspace_sync = sync_reader() if callable(sync_reader) else {}
        await run_blocking(executor.close)
        if backend == "local":
            after_local = snapshot_local_files(
                workspace, skip_top={"input", "skills"}
            )
            local_sync = SyncResult(backend="local", state_version=0)
            local_sync.deleted_local = sorted(set(before_local) - set(after_local))
            workspace_sync = local_sync.to_workspace_sync()
    returncode = getattr(execution_result or execution_error, "returncode", 1)
    if workspace_sync and workspace_sync.get("status") == "conflict":
        produced_files = []
        status = "error"
        error = workspace_sync.get("errorCode") or "WORKSPACE_SYNC_CONFLICT"
        returncode = 1
        # 冲突时结果不可信，不能把成功的代码执行伪装成成功。
        for warning in workspace_sync.get("warnings") or []:
            logger.warning("[code_execution] workspace sync: {}", warning)
    deleted_files = [
        {
            "relativePath": path,
            "source": "remote_sandbox"
            if workspace_sync.get("backend") == "e2b"
            else "local",
            "status": "synced",
        }
        for path in workspace_sync.get("deletedLocal") or []
    ]
    file_info = []
    upload_warnings = []
    with stage_timer("code_execution", "upload", request.request_id):
        for produced in produced_files:
            relative_path = str(
                produced.get("relative_path") or produced.get("name") or ""
            ).strip()
            try:
                uploaded = await upload_file_by_path(
                    str(produced.get("file_path") or ""),
                    request.request_id,
                    relative_path=relative_path or None,
                )
            except Exception as exc:
                warning = (
                    f"产物上传失败: {relative_path or '<unknown>'}: "
                    f"{type(exc).__name__}: {exc}"
                )
                upload_warnings.append(warning)
                logger.warning(
                    "[code_execution] request_id={} artifact upload failed "
                    "path={} error={}: {}",
                    request.request_id,
                    relative_path or "<unknown>",
                    type(exc).__name__,
                    exc,
                )
                continue
            if not uploaded:
                warning = (
                    f"产物上传失败: {relative_path or '<unknown>'}: "
                    "文件不存在或登记返回空结果"
                )
                upload_warnings.append(warning)
                logger.warning(
                    "[code_execution] request_id={} artifact upload returned "
                    "empty path={}",
                    request.request_id,
                    relative_path or "<unknown>",
                )
                continue
            uploaded.setdefault("relativePath", relative_path)
            file_info.append(uploaded)
    if upload_warnings:
        stderr = "\n".join(
            [stderr, *(f"warning: {item}" for item in upload_warnings)]
        ).strip()
    return _envelope(
        request,
        status,
        error,
        stdout,
        stderr,
        produced_files,
        file_info,
        str(workspace),
        error_type="runtime" if status == "error" else None,
        result=getattr(execution_result or execution_error, "result", None),
        duration_ms=getattr(execution_result or execution_error, "duration_ms", 0),
        returncode=returncode,
        stdout_truncated=getattr(execution_result, "stdout_truncated", False),
        stderr_truncated=getattr(execution_result, "stderr_truncated", False),
        source_file=str(source_file),
        workspaceSync=workspace_sync,
        deletedFiles=deleted_files,
        warnings=upload_warnings,
    )


def _workspace_path(request: CodeExecutionRequest) -> Path:
    """统一会话工作区：skilloutput/{sessionId}（与 Java workspace_write 对齐）。"""
    if request.workspace_root and str(request.workspace_root).strip():
        # 显式工作区必须位于部署配置允许的根目录内，避免请求体把写入/清理边界指向宿主机任意位置。
        candidate = Path(str(request.workspace_root).strip()).expanduser().resolve()
        if not any(
            is_path_within_root(candidate, root)
            for root in _allowed_workspace_roots()
        ):
            raise WorkspaceRootNotAllowedError(
                "workspaceRoot is outside allowed workspace roots"
            )
        return candidate

    safe_id = _safe_session_id(request.request_id)
    env_root = (os.getenv("CODE_EXECUTION_WORKSPACE_ROOT") or "").strip()
    if env_root:
        # 测试/运维可指定根目录，但仍按安全 sessionId 隔离不同请求。
        return (Path(env_root).expanduser().resolve() / safe_id).resolve()

    skill_root = (
        os.getenv("SKILL_OUTPUT_ROOT") or os.getenv("CUTE_SKILL_OUTPUT_ROOT") or ""
    ).strip()
    if skill_root:
        return (Path(skill_root).expanduser().resolve() / safe_id).resolve()

    return (_DEFAULT_SKILL_OUTPUT / safe_id).resolve()


def _allowed_workspace_roots() -> tuple[Path, ...]:
    roots = [_DEFAULT_SKILL_OUTPUT]
    multi_root = (os.getenv("CODE_EXECUTION_WORKSPACE_ROOTS") or "").strip()
    if multi_root:
        roots.extend(
            Path(item).expanduser().resolve()
            for item in multi_root.split(os.pathsep)
            if item.strip()
        )
    for env_name in (
        "CODE_EXECUTION_WORKSPACE_ROOT",
        "SKILL_OUTPUT_ROOT",
        "CUTE_SKILL_OUTPUT_ROOT",
    ):
        value = (os.getenv(env_name) or "").strip()
        if value:
            roots.append(Path(value).expanduser().resolve())
    return tuple(dict.fromkeys(roots))


def _safe_session_id(request_id: str) -> str:
    return (
        "".join(
            char if char.isalnum() or char in "-_" else "_"
            for char in (request_id or "")
        )[:120]
        or "anonymous"
    )


def _resolve_source(request: CodeExecutionRequest, workspace: Path) -> str:
    if not request.workspace_file:
        return request.source
    candidate = (workspace / request.workspace_file).resolve()
    # workspaceFile 是持久化工作区内的相对引用，解析后必须做 containment 校验以拒绝 .. 穿越。
    if workspace not in candidate.parents or not candidate.is_file():
        raise ValueError("workspaceFile 必须是会话工作区内已有的源码文件")
    return candidate.read_text(encoding="utf-8")


def _envelope(
    request,
    status,
    error,
    stdout,
    stderr,
    produced_files,
    file_info,
    workspace,
    **extra,
):
    # 统一成功、语法错误、超时和运行时异常的返回形状，前端无需按异常类型拆分解析逻辑。
    return {
        "requestId": request.request_id,
        "status": status,
        "error": error,
        "stdout": stdout,
        "stderr": stderr,
        "producedFiles": produced_files,
        "fileInfo": file_info,
        "workspace": workspace,
        "sourceLength": len(request.source),
        **extra,
    }
