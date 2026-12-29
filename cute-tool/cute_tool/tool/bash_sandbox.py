# -*- coding: utf-8 -*-
"""会话 bash 沙箱：与 code_execution 共用 CODE_SANDBOX_BACKEND（local | e2b）。

- skills：从 skillLibraryRoot（runtime/skills）直传沙箱，不经 workspace copytree
- local：workspace/skills 目录链接到库
- e2b：UserSandboxManager 按 ownerKey 复用沙箱；登录用户走共享
  Home（远端根 home、cwd 默认 home/workspace，阶段 4），系统技能
  推 <workdir>/.cute-system-skills 不污染 Home；visitor/无 Home
  身份过渡回退旧会话镜像 sessions/{sessionId}/（阶段 6 删除）。
"""

from __future__ import annotations

import asyncio
import os
import shutil
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from loguru import logger

from cute_tool.model.protocal import BashSandboxRequest, BashSandboxResponse
from cute_tool.util.file_util import upload_file_by_path
from cute_tool.tool.sandbox_backend_config import (
    get_e2b_workdir,
    get_sandbox_backend,
)
from cute_tool.tool.e2b_home_sync import (
    cleanup_system_skill_links,
    ensure_remote_dirs,
    extract_tmp_references,
    link_system_skills,
    resolve_home_identity,
    system_skills_remote_dir,
)
from cute_tool.tool.e2b_home_watcher import ensure_watcher, remote_home_root
from cute_tool.tool.e2b_skill_sync import (
    iter_skill_files as _iter_skill_files_shared,
    list_enabled_skill_names as _list_enabled_skill_names_shared,
    push_skills_incremental as _push_skills_incremental_shared,
    referenced_skill_names as _referenced_skill_names_shared,
    resolve_skill_names as _resolve_skill_names_shared,
    resolve_configured_skill_root,
    skill_upload_cache,
)
from cute_tool.tool.e2b_session_sync import (
    SKILLS_DIR,
    SessionWorkspaceMirror,
    SyncResult,
    WorkspaceSyncError,
    download_remote_file_to_path,
    e2b_path_component_ok as _e2b_path_component_ok,
    e2b_remote_path_ok as _e2b_remote_path_ok,
    file_sha256 as _file_sha256,
    file_sig as _file_sig,
    mkdir_remote,
    record_uploaded,
    run_remote_python,
    session_remote_root,
    should_skip_rel as _should_skip_rel,
    utf8_len as _utf8_len,
    write_files as _sync_write_files,
)
from cute_tool.tool.e2b_file_upload import local_upload_data

# skill 回写单文件上限：沙箱里放个超大文件时必须在下载前拒绝，
# 不能先整文件落盘写满宿主磁盘再校验失败。
_SKILL_FILE_MAX_BYTES = 20 * 1024 * 1024
from cute_tool.tool.user_sandbox_manager import (
    SessionBusyError,
    get_user_sandbox_manager,
    is_binding_failure_candidate,
)
from cute_tool.util.log_util import stage_timer

# Linux NAME_MAX=255 **字节**；中文 UTF-8 约 3B/字，任务描述当文件名极易超限
_E2B_MAX_NAME_BYTES = 200
_E2B_MAX_PATH_BYTES = 1000

# 线程池排队 + 建连 + 回传的总预算；命令自身超时之外只留这一段余量，
# 避免 E2B 侧卡住时调用方无限等待（历史故障中单次 bash 挂过 512s）。
_E2B_WALL_BUDGET_SEC = 60


class SandboxTimeoutError(RuntimeError):
    """沙箱执行超过墙钟预算：排队或远端无响应，调用方不应继续干等。"""


def _command_needs_skills(command: str) -> bool:
    """启发式：命令文本是否引用 skills/ 路径（含 Windows 反斜杠）。"""
    text = command or ""
    lowered = text.lower()
    return "skills/" in lowered or "skills\\" in lowered


def _command_referenced_skill_names(command: str) -> List[str]:
    """从命令解析 skills/<name>；保序去重（大小写不敏感）。"""
    return _referenced_skill_names_shared(command)


def _resolve_skills_to_push(
    command: str, lib_root: Path, disabled: set[str]
) -> List[str]:
    """命令引用 ∩ 库内启用 skill；返回库目录真实名。"""
    resolved, _ = _resolve_skill_names_shared(command, lib_root, disabled)
    return resolved


async def run_bash_sandbox(body: BashSandboxRequest) -> BashSandboxResponse:
    started = time.time()
    workspace = Path(body.workspace_root).expanduser().resolve()
    workspace.mkdir(parents=True, exist_ok=True)

    lib_root: Optional[Path] = None
    if body.skill_library_root and str(body.skill_library_root).strip():
        lib_root = resolve_configured_skill_root(body.skill_library_root)

    disabled = {
        n.strip() for n in (body.disabled_skill_names or []) if n and str(n).strip()
    }
    skill_names: List[str] = []
    synced: List[str] = []
    produced_paths: List[Path] = []
    backend = get_sandbox_backend()
    before_local = _snapshot_local_workspace(workspace) if backend != "e2b" else None
    workspace_sync = SyncResult(
        backend=backend, state_version=0 if backend == "local" else 2
    )
    exit_code: Optional[int] = None
    stdout = ""
    stderr = ""
    truncated = False
    timed_out = False

    try:
        if backend == "e2b":
            if lib_root is not None and lib_root.is_dir():
                skill_names = _resolve_skills_to_push(body.command, lib_root, disabled)
            session_id = (
                body.session_id or body.request_id or ""
            ).strip() or "anonymous"
            owner_key = (body.owner_key or "").strip() or "visitor:anonymous"
            budget_sec = int(body.timeout_seconds) + _E2B_WALL_BUDGET_SEC
            cancel_event = threading.Event()
            call = asyncio.ensure_future(
                asyncio.to_thread(
                    _exec_e2b,
                    session_id,
                    body.command,
                    workspace,
                    lib_root,
                    disabled,
                    int(body.timeout_seconds),
                    int(body.max_output_chars),
                    produced_paths,
                    owner_key,
                    sync_result_out=workspace_sync,
                    submitted_at=time.monotonic(),
                    cancel_event=cancel_event,
                )
            )
            try:
                (
                    exit_code,
                    stdout,
                    stderr,
                    truncated,
                    timed_out,
                    synced,
                ) = await asyncio.wait_for(call, timeout=budget_sec)
            except asyncio.CancelledError:
                # 客户端断开/上层取消不会走 TimeoutError 分支；线程无法被强杀，
                # 必须同样发取消信号，阻止它在调用方放弃后回写共享工作区。
                cancel_event.set()
                raise
            except asyncio.TimeoutError as exc:
                if not call.cancelled():
                    # 线程内部自己抛的 TimeoutError（命令超时），不是墙钟预算耗尽。
                    raise
                logger.warning(
                    "[bash] request_id={} stage=wait status=timeout budget_sec={}",
                    body.request_id,
                    budget_sec,
                )
                # 线程无法被 asyncio 强杀；发取消信号阻止它继续回写共享工作区。
                cancel_event.set()
                raise SandboxTimeoutError(
                    f"sandbox exec exceeded {budget_sec}s wall budget "
                    f"(command timeout {int(body.timeout_seconds)}s)"
                ) from exc
        else:
            if lib_root is not None and lib_root.is_dir():
                skill_names = _link_skills_for_local(lib_root, workspace, disabled)
            exit_code, stdout, stderr, truncated, timed_out = await _exec_local_shell(
                command=body.command,
                cwd=workspace,
                timeout_sec=int(body.timeout_seconds),
                max_output_chars=int(body.max_output_chars),
            )
            produced_paths = _changed_local_workspace_files(
                workspace, before_local or {}
            )
            after_local = _snapshot_local_workspace(workspace)
            workspace_sync.deleted_local = sorted(
                set(before_local or {}) - set(after_local)
            )
            # junction/symlink 指向库目录时，新建 skill 已落在 lib；扫一遍上报名称即可
            if lib_root is not None and lib_root.is_dir():
                synced = _detect_new_or_changed_skills(lib_root, skill_names)
    except SessionBusyError as exc:
        workspace_sync.warnings.append(str(exc))
        exit_code = 1
        stderr = str(exc)
    except WorkspaceSyncError as exc:
        workspace_sync.merge(exc.result)
        for conflict in exc.result.conflicts[:20]:
                logger.warning(
                    "[workspace_sync] event=conflict path={} code={}",
                    conflict.get("path", ""),
                    conflict.get("code", ""),
            )
        exit_code = 1
        stderr = f"workspace sync failed: {exc.code}"
    finally:
        if backend != "e2b":
            _unlink_local_skills_view(workspace)

    if workspace_sync.conflicts:
        # 冲突文件不是本次执行可信地产生的文件，不能继续上传并登记为产物。
        produced_paths = []
        exit_code = 1
        if not stderr:
            stderr = f"workspace sync conflict: {workspace_sync.error_code()}"

    # 冲突必须是失败终态，不能把未可信的工作区结果报告为成功。
    for conflict in workspace_sync.conflicts:
        logger.warning(
            "[workspace_sync] event=conflict path={} code={}",
            conflict.get("path", ""),
            conflict.get("code", ""),
        )
    deleted_files = [
        {
            "relativePath": path,
            "source": "remote_sandbox" if backend == "e2b" else "local",
            "status": "synced",
        }
        for path in workspace_sync.deleted_local
    ]

    produced_files = []
    file_info = []
    upload_warnings: List[str] = []
    with stage_timer("bash", "upload", body.request_id):
        for path in produced_paths:
            relative_path = _relative_workspace_path(path, workspace)
            try:
                item = await upload_file_by_path(
                    str(path), body.request_id, relative_path=relative_path
                )
            except Exception as exc:
                warning = (
                    f"产物上传失败: {relative_path}: "
                    f"{type(exc).__name__}: {exc}"
                )
                upload_warnings.append(warning)
                logger.warning(
                    "[bash] request_id={} artifact upload failed path={} error={}: {}",
                    body.request_id,
                    relative_path,
                    type(exc).__name__,
                    exc,
                )
                continue
            if not item:
                warning = f"产物上传失败: {relative_path}: 文件不存在或登记返回空结果"
                upload_warnings.append(warning)
                logger.warning(
                    "[bash] request_id={} artifact upload returned empty path={}",
                    body.request_id,
                    relative_path,
                )
                continue
            file_info.append(item)
            produced_files.append(
                {
                    "file_name": item.get("fileName"),
                    "url": item.get("domainUrl")
                    or item.get("ossUrl")
                    or item.get("downloadUrl"),
                    "file_size": item.get("fileSize"),
                    "relative_path": relative_path,
                }
            )
    if upload_warnings:
        workspace_sync.warnings.extend(upload_warnings)
        stderr = "\n".join(
            [stderr, *(f"warning: {item}" for item in upload_warnings)]
        ).strip()

    workspace_sync_payload = workspace_sync.to_workspace_sync()

    return BashSandboxResponse(
        requestId=body.request_id,
        exitCode=exit_code,
        stdout=stdout,
        stderr=stderr,
        truncated=truncated,
        timedOut=timed_out,
        durationMs=int((time.time() - started) * 1000),
        skillsMaterialized=skill_names,
        skillsSyncedBack=synced,
        fileInfo=file_info,
        producedFiles=produced_files,
        cwd=".",
        workspaceSync=workspace_sync_payload,
        deletedFiles=deleted_files,
    )


# ── skill 库（无 workspace 中转拷贝）────────────────────────────────────────


def _iter_enabled_skill_dirs(lib_root: Path, disabled: set[str]):
    """按名字序遍历启用的 skill 目录（跳过隐藏目录与 disabled 清单）。

    ``_list_enabled_skill_names`` 与 ``_link_skills_for_local`` 原先各自复制了
    这段过滤逻辑；改成单一来源后，"哪些 skill 算启用"只有一处定义。
    """
    for child in sorted(lib_root.iterdir()):
        if not child.is_dir() or child.name.startswith("."):
            continue
        if child.name in disabled:
            continue
        yield child


def _list_enabled_skill_names(lib_root: Path, disabled: set[str]) -> List[str]:
    return _list_enabled_skill_names_shared(lib_root, disabled)


def _iter_skill_files(skill_dir: Path):
    """遍历 skill 目录内可推送的文件，产出 ``(相对路径, 绝对路径)``。

    ``_e2b_push_skills_incremental`` / ``_exec_e2b`` 的 record_uploaded 循环
    原本各复制了这段过滤（is_file + 非 symlink + 相对路径换算 + 隐藏/构建目录跳过），
    漏掉任一条都会让不同步的两边行为不一致。
    """
    yield from _iter_skill_files_shared(skill_dir)


def _link_skills_for_local(
    lib_root: Path, workspace: Path, disabled: set[str]
) -> List[str]:
    """local：workspace/skills/<name> → runtime/skills/<name>，避免 copytree。"""
    skills_view = workspace / SKILLS_DIR
    _remove_skills_view(skills_view)
    skills_view.mkdir(parents=True, exist_ok=True)

    names: List[str] = []
    for child in _iter_enabled_skill_dirs(lib_root, disabled):
        _link_dir(child, skills_view / child.name)
        names.append(child.name)
    logger.info("[bash_sandbox] local link skills={} -> {}", names, skills_view)
    return names


def _link_dir(src: Path, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists() or dst.is_symlink():
        _remove_path(dst)
    src_abs = str(src.resolve())
    dst_abs = str(dst)
    if os.name == "nt":
        # 目录 junction 无需管理员；mklink /J 比 _winapi.CreateJunction 更稳
        import subprocess

        completed = subprocess.run(
            ["cmd", "/c", "mklink", "/J", dst_abs, src_abs],
            capture_output=True,
            text=True,
        )
        if completed.returncode != 0:
            raise OSError(
                f"mklink /J failed: {completed.stderr or completed.stdout or completed.returncode}"
            )
        return
    os.symlink(src_abs, dst_abs, target_is_directory=True)


def _unlink_local_skills_view(workspace: Path) -> None:
    _remove_skills_view(workspace / SKILLS_DIR)


def _remove_skills_view(skills_view: Path) -> None:
    if not skills_view.exists() and not skills_view.is_symlink():
        return
    if skills_view.is_symlink() or _is_junction(skills_view):
        skills_view.unlink(missing_ok=True)  # type: ignore[call-arg]
        if skills_view.exists():
            skills_view.rmdir()
        return
    # 子项可能是 junction：逐个摘链，避免 rmtree 误伤库
    if skills_view.is_dir():
        for child in list(skills_view.iterdir()):
            _remove_path(child)
        try:
            skills_view.rmdir()
        except OSError:
            shutil.rmtree(skills_view, ignore_errors=True)


def _remove_path(path: Path) -> None:
    if path.is_symlink() or _is_junction(path):
        try:
            path.unlink()
        except OSError:
            try:
                path.rmdir()
            except OSError:
                pass
        return
    if path.is_dir():
        shutil.rmtree(path, ignore_errors=True)
        return
    if path.exists():
        path.unlink(missing_ok=True)  # type: ignore[call-arg]


def _is_junction(path: Path) -> bool:
    if os.name != "nt":
        return False
    try:
        return bool(path.is_dir() and (path.stat().st_file_attributes & 0x400))  # type: ignore[attr-defined]
    except Exception:
        return False


def _detect_new_or_changed_skills(lib_root: Path, before_names: List[str]) -> List[str]:
    """local 链接模式下：回报执行后库中新增的 skill 名（变更文件已在原目录）。"""
    before = set(before_names)
    after = set(_list_enabled_skill_names(lib_root, set()))
    return sorted(after - before)


def _skill_target_path(lib_root: Path, rel: str) -> Optional[Path]:
    rel_path = Path(rel.replace("\\", "/"))
    if not rel_path.parts or any(p in (".", "..") for p in rel_path.parts):
        return None
    if any(part.startswith(".") for part in rel_path.parts):
        return None
    target = (lib_root / rel_path).resolve()
    try:
        target.relative_to(lib_root.resolve())
    except ValueError:
        return None
    return target


# ── local backend ───────────────────────────────────────────────────────────


def _shell_argv(command: str) -> List[str]:
    if os.name == "nt":
        comspec = os.environ.get("ComSpec") or "cmd.exe"
        return [comspec, "/c", command]
    for candidate in ("bash", "sh"):
        path = shutil.which(candidate)
        if path:
            return [path, "-lc", command]
    return ["/bin/sh", "-lc", command]


def _enrich_path_env(env: dict) -> None:
    import sys

    py_dir = str(Path(sys.executable).resolve().parent)
    path = env.get("PATH") or env.get("Path") or ""
    if py_dir not in path:
        env["PATH"] = py_dir + os.pathsep + path
    env["SKILL_PYTHON"] = sys.executable
    env["PYTHON"] = sys.executable


async def _exec_local_shell(
    command: str,
    cwd: Path,
    timeout_sec: int,
    max_output_chars: int,
) -> Tuple[Optional[int], str, str, bool, bool]:
    argv = _shell_argv(command)
    env = os.environ.copy()
    env["SKILL_WORKSPACE"] = str(cwd)
    env["PYTHONIOENCODING"] = "utf-8"
    env.setdefault("LANG", "C.UTF-8")
    _enrich_path_env(env)

    process = await asyncio.create_subprocess_exec(
        *argv,
        cwd=str(cwd),
        env=env,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout_b, stderr_b = await asyncio.wait_for(
            process.communicate(),
            timeout=max(1, timeout_sec),
        )
        timed_out = False
    except asyncio.TimeoutError:
        process.kill()
        await process.communicate()
        return None, "", f"execution timed out after {timeout_sec}s", False, True

    stdout, t1 = _decode_and_truncate(stdout_b, max_output_chars)
    stderr, t2 = _decode_and_truncate(stderr_b, max_output_chars)
    code = process.returncode if process.returncode is not None else -1
    return code, stdout, stderr, t1 or t2, timed_out


def _exec_e2b(
    session_id: str,
    command: str,
    workspace: Path,
    lib_root: Optional[Path],
    disabled: set[str],
    timeout_sec: int,
    max_output_chars: int,
    produced_paths: Optional[List[Path]] = None,
    owner_key: str | None = None,
    *,
    sync_result_out: Optional[SyncResult] = None,
    submitted_at: Optional[float] = None,
    cancel_event: Optional[threading.Event] = None,
) -> Tuple[Optional[int], str, str, bool, bool, List[str]]:
    """复用 owner 沙箱执行命令。

    登录用户（workspace_root 是 home-data/<userId>/home 形态）走
    共享 Home：执行前 ensure_watcher + HomeMirror.push、执行后
    pull，远端根 home、cwd=home/<cwd_rel>（默认 home/workspace），
    系统技能推 <workdir>/.cute-system-skills 并挂链接，命令引用的
    .cute/tmp/<session>/... 经 extra_paths 按需带入；删除同步只在
    同 owner 最后一家 settle 真删。visitor/无 Home 身份过渡回退
    旧 SessionWorkspaceMirror（阶段 6 删除）。身份双路不一致在
    acquire 前直接报错，不猜。
    """
    owner = (owner_key or "").strip() or "visitor:anonymous"
    sid = (session_id or "").strip() or "anonymous"
    if submitted_at is not None:
        logger.info(
            "[bash] request_id={} stage=queue status=ok queue_ms={}",
            sid,
            int((time.monotonic() - submitted_at) * 1000),
        )
    identity = resolve_home_identity(workspace, owner)
    manager = get_user_sandbox_manager()
    with stage_timer("bash", "acquire", sid):
        lease = manager.acquire(
            owner,
            timeout_sec=timeout_sec,
            ensure_desktop=False,
        )
    settled = {"inline": False}

    def _settle_once() -> None:
        if settled["inline"]:
            return
        if cancel_event is not None and cancel_event.is_set():
            return
        settled["inline"] = True
        _settle_workspace_sync(lease, workspace, sid, owner, identity)

    try:
        with manager.session_slot(
            owner,
            sid,
            on_last=None if identity is not None else _settle_once,
            on_owner_last=_settle_once if identity is not None else None,
        ) as inflight:
            sandbox = lease.sandbox
            if identity is not None:
                return _exec_e2b_home(
                    manager=manager,
                    lease=lease,
                    identity=identity,
                    sid=sid,
                    owner=owner,
                    command=command,
                    lib_root=lib_root,
                    disabled=disabled,
                    timeout_sec=timeout_sec,
                    max_output_chars=max_output_chars,
                    produced_paths=produced_paths,
                    sync_result_out=sync_result_out,
                    cancel_event=cancel_event,
                    settled=settled,
                )
            return _exec_e2b_legacy(
                manager=manager,
                lease=lease,
                sid=sid,
                owner=owner,
                command=command,
                workspace=workspace,
                lib_root=lib_root,
                disabled=disabled,
                timeout_sec=timeout_sec,
                max_output_chars=max_output_chars,
                produced_paths=produced_paths,
                sync_result_out=sync_result_out,
                cancel_event=cancel_event,
                settled=settled,
                inflight=inflight,
            )
    finally:
        manager.release(owner)


def _exec_e2b_home(
    *,
    manager: Any,
    lease: Any,
    identity: Any,
    sid: str,
    owner: str,
    command: str,
    lib_root: Optional[Path],
    disabled: set[str],
    timeout_sec: int,
    max_output_chars: int,
    produced_paths: Optional[List[Path]],
    sync_result_out: Optional[SyncResult],
    cancel_event: Optional[threading.Event],
    settled: Dict[str, bool],
) -> Tuple[Optional[int], str, str, bool, bool, List[str]]:
    sandbox = lease.sandbox
    workdir = get_e2b_workdir()
    remote_home = remote_home_root(workdir)
    remote_cwd = identity.remote_cwd(remote_home)
    only_names: set[str] = set()
    if lib_root is not None and lib_root.is_dir():
        only_names = set(_resolve_skills_to_push(command, lib_root, disabled))
    store = identity.open_store()
    try:
        mirror = identity.mirror(
            sandbox,
            store,
            sandbox_id=lease.sandbox_id,
            generation=lease.generation,
            session_id=sid,
            workdir=workdir,
        )
        try:
            ensure_watcher(sandbox, workdir)
            cleanup_system_skill_links(
                sandbox, remote_home, only_names, workdir
            )
            ensure_remote_dirs(sandbox, [remote_home, remote_cwd])
        except Exception as exc:
            manager.raise_if_binding_failure(owner, lease.sandbox_id, exc)
            raise
        with stage_timer("bash", "home_push", sid):
            try:
                sync_result = mirror.push(
                    deletion_sync=manager.owner_inflight(owner) <= 1,
                    extra_paths=extract_tmp_references(command),
                )
            except Exception as exc:
                manager.raise_if_binding_failure(
                    owner, lease.sandbox_id, exc
                )
                raise WorkspaceSyncError(
                    "WORKSPACE_SYNC_FAILED",
                    f"home push failed: {exc}",
                    SyncResult(
                        conflicts=[
                            _workspace_sync_failure(
                                "home_push", exc,
                                code="WORKSPACE_SYNC_FAILED",
                            )
                        ]
                    ),
                ) from exc
        if sync_result.conflicts:
            raise WorkspaceSyncError(
                sync_result.error_code(),
                "home push found conflicts; execution was not started",
                sync_result,
            )
        if only_names and lib_root is not None:
            uploaded = skill_upload_cache(
                lease.sandbox_id, lease.generation
            )
            _e2b_push_skills_incremental(
                sandbox,
                lib_root,
                remote_home,
                disabled,
                uploaded,
                only_names=only_names,
                remote_skills_dir=system_skills_remote_dir(workdir),
            )
            link_system_skills(
                sandbox,
                remote_home,
                only_names,
                home_dir=identity.home_dir,
                workdir=workdir,
            )
        with stage_timer("bash", "commands.run", sid):
            try:
                exit_code, stdout, stderr, timed_out = _e2b_run_command(
                    sandbox,
                    command,
                    remote_cwd,
                    timeout_sec,
                    envs={
                        "CUTE_HOME_ROOT": remote_home,
                        "CUTE_SYSTEM_SKILLS_ROOT": system_skills_remote_dir(
                            workdir
                        ),
                    },
                )
            except Exception as exc:
                manager.raise_if_binding_failure(
                    owner, lease.sandbox_id, exc
                )
                raise
        if cancel_event is not None and cancel_event.is_set():
            raise WorkspaceSyncError(
                "WORKSPACE_SYNC_CANCELLED",
                "execution was cancelled after timeout; remote changes were not applied",
                SyncResult(),
            )
        with stage_timer("bash", "home_pull", sid):
            try:
                applied = mirror.pull(
                    deletion_sync=manager.owner_inflight(owner) <= 1,
                    produced_paths=produced_paths,
                )
                settled["inline"] = (
                    applied.deletion_sync_enabled
                    and sync_result.deletion_sync_enabled
                )
                sync_result.merge(applied)
                if sync_result_out is not None:
                    sync_result_out.merge(sync_result)
                if applied.conflicts:
                    for conflict in applied.conflicts:
                        logger.warning(
                            "[workspace_sync] event=conflict path={} code={}",
                            conflict.get("path", ""),
                            conflict.get("code", ""),
                        )
                    raise WorkspaceSyncError(
                        sync_result.error_code(),
                        "workspace sync found conflicts; execution result is not trusted",
                        sync_result,
                    )
            except WorkspaceSyncError as exc:
                if sync_result_out is not None and exc.result.conflicts:
                    sync_result_out.merge(exc.result)
                if exc.result.conflicts:
                    raise
                logger.warning(
                    "[workspace_sync] event=conflict code={} message={}",
                    exc.code,
                    exc,
                )
            except Exception as exc:
                manager.raise_if_binding_failure(
                    owner, lease.sandbox_id, exc
                )
                raise WorkspaceSyncError(
                    "WORKSPACE_SYNC_FAILED",
                    f"home pull failed: {exc}",
                    SyncResult(
                        conflicts=[
                            _workspace_sync_failure(
                                "home_pull", exc,
                                code="WORKSPACE_SYNC_FAILED",
                            )
                        ]
                    ),
                ) from exc
        synced: List[str] = []
        if lib_root is not None and only_names:
            synced = _e2b_incremental_sync_skills(
                sandbox,
                remote_home,
                lib_root,
                skill_upload_cache(lease.sandbox_id, lease.generation),
                remote_skills_dir=system_skills_remote_dir(workdir),
            )
        stdout, truncated_stdout = _truncate_text(stdout, max_output_chars)
        stderr, truncated_stderr = _truncate_text(stderr, max_output_chars)
        return (
            exit_code,
            stdout,
            stderr,
            truncated_stdout or truncated_stderr,
            timed_out,
            synced,
        )
    finally:
        store.close()


def _exec_e2b_legacy(
    *,
    manager: Any,
    lease: Any,
    sid: str,
    owner: str,
    command: str,
    workspace: Path,
    lib_root: Optional[Path],
    disabled: set[str],
    timeout_sec: int,
    max_output_chars: int,
    produced_paths: Optional[List[Path]],
    sync_result_out: Optional[SyncResult],
    cancel_event: Optional[threading.Event],
    settled: Dict[str, bool],
    inflight: int,
) -> Tuple[Optional[int], str, str, bool, bool, List[str]]:
    """visitor/无 Home 身份过渡路径：旧会话镜像（阶段 6 删除）。"""
    sandbox = lease.sandbox
    remote_root = session_remote_root(sid)
    try:
        mkdir_remote(sandbox, remote_root)
    except Exception as exc:
        manager.raise_if_binding_failure(owner, lease.sandbox_id, exc)
        raise
    mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        sid,
        owner_key=owner,
        sandbox_id=lease.sandbox_id,
        generation=lease.generation,
    )
    with stage_timer("bash", "reconcile", sid):
        try:
            sync_result = mirror.reconcile(deletion_sync=inflight <= 1)
        except WorkspaceSyncError:
            raise
        except Exception as exc:
            manager.raise_if_binding_failure(owner, lease.sandbox_id, exc)
            raise WorkspaceSyncError(
                "WORKSPACE_SYNC_FAILED",
                f"workspace reconcile failed: {exc}",
                SyncResult(
                    conflicts=[
                        _workspace_sync_failure(
                            "reconcile", exc, code="WORKSPACE_SYNC_FAILED"
                        )
                    ]
                ),
            ) from exc
    if sync_result.conflicts:
        raise WorkspaceSyncError(
            sync_result.error_code(),
            "workspace reconcile found conflicts; execution was not started",
            sync_result,
        )
    uploaded = {
        f"{remote_root}/{rel}": (fingerprint.size, fingerprint.mtime_ns)
        for rel, fingerprint in mirror.local_state().items()
    }
    only_names: set[str] = set()
    if lib_root is not None and lib_root.is_dir():
        only_names = set(_resolve_skills_to_push(command, lib_root, disabled))
        _e2b_push_skills_incremental(
            sandbox,
            lib_root,
            remote_root,
            disabled,
            uploaded,
            only_names=only_names,
        )
    try:
        before = mirror.snapshot_remote()
    except Exception as exc:
        manager.raise_if_binding_failure(owner, lease.sandbox_id, exc)
        raise WorkspaceSyncError(
            "WORKSPACE_SYNC_FAILED",
            f"workspace snapshot failed: {exc}",
            SyncResult(
                conflicts=[
                    _workspace_sync_failure(
                        "snapshot", exc, code="WORKSPACE_SYNC_FAILED"
                    )
                ]
            ),
        ) from exc
    with stage_timer("bash", "commands.run", sid):
        try:
            exit_code, stdout, stderr, timed_out = _e2b_run_command(
                sandbox, command, remote_root, timeout_sec
            )
        except Exception as exc:
            manager.raise_if_binding_failure(owner, lease.sandbox_id, exc)
            raise
    if cancel_event is not None and cancel_event.is_set():
        raise WorkspaceSyncError(
            "WORKSPACE_SYNC_CANCELLED",
            "execution was cancelled after timeout; remote changes were not applied",
            SyncResult(),
        )
    with stage_timer("bash", "apply_remote_changes", sid):
        try:
            applied = mirror.apply_remote_changes(
                before,
                produced_paths=produced_paths,
                deletion_sync=manager.session_inflight(owner, sid) <= 1,
            )
            settled["inline"] = (
                applied.deletion_sync_enabled
                and sync_result.deletion_sync_enabled
            )
            if applied.conflicts:
                for conflict in applied.conflicts:
                    logger.warning(
                        "[workspace_sync] event=conflict path={} code={}",
                        conflict.get("path", ""),
                        conflict.get("code", ""),
                    )
                sync_result.merge(applied)
                raise WorkspaceSyncError(
                    sync_result.error_code(),
                    "workspace sync found conflicts; execution result is not trusted",
                    sync_result,
                )
            sync_result.merge(applied)
            if sync_result_out is not None:
                sync_result_out.merge(sync_result)
        except WorkspaceSyncError as exc:
            if sync_result_out is not None:
                sync_result_out.merge(exc.result)
            if exc.result.conflicts:
                raise
            logger.warning(
                "[workspace_sync] event=conflict code={} message={}",
                exc.code,
                exc,
            )
        except Exception as exc:
            manager.raise_if_binding_failure(owner, lease.sandbox_id, exc)
            raise WorkspaceSyncError(
                "WORKSPACE_SYNC_FAILED",
                f"workspace apply failed: {exc}",
                SyncResult(
                    conflicts=[
                        _workspace_sync_failure(
                            "apply", exc, code="WORKSPACE_SYNC_FAILED"
                        )
                    ]
                ),
            ) from exc
    if lib_root is not None:
        for skill_name in only_names:
            skill_dir = lib_root / skill_name
            if not skill_dir.is_dir():
                continue
            for rel, path in _iter_skill_files(skill_dir):
                record_uploaded(
                    workspace,
                    f"{SKILLS_DIR}/{skill_name}/{rel.as_posix()}",
                    path,
                    owner_key=owner,
                    sandbox_id=lease.sandbox_id,
                    generation=lease.generation,
                )
    synced: List[str] = []
    if lib_root is not None:
        synced = _e2b_incremental_sync_skills(
            sandbox, remote_root, lib_root, uploaded
        )
    stdout, truncated_stdout = _truncate_text(stdout, max_output_chars)
    stderr, truncated_stderr = _truncate_text(stderr, max_output_chars)
    return (
        exit_code,
        stdout,
        stderr,
        truncated_stdout or truncated_stderr,
        timed_out,
        synced,
    )

def _workspace_sync_failure(
    stage: str, exc: Exception, *, code: str
) -> Dict[str, str]:
    return {
        "path": "",
        "code": code,
        "message": f"{stage} failed: {exc}",
    }


def _settle_workspace_sync(
    lease: Any,
    workspace: Path,
    sid: str,
    owner: str,
    identity: Any = None,
) -> None:
    """收尾统一判断一次删除：Home 路径 push+pull 真删（同 owner
    最后一家才进这里）；visitor 旧镜像 reconcile。"""
    sandbox = lease.sandbox
    if identity is not None:
        workdir = get_e2b_workdir()
        store = identity.open_store()
        try:
            ensure_watcher(sandbox, workdir)
            mirror = identity.mirror(
                sandbox,
                store,
                sandbox_id=lease.sandbox_id,
                generation=lease.generation,
                session_id=sid,
                workdir=workdir,
            )
            result = mirror.push(deletion_sync=True)
            pulled = mirror.pull(deletion_sync=True)
            result.merge(pulled)
        finally:
            store.close()
    else:
        remote_root = session_remote_root(sid)
        mkdir_remote(sandbox, remote_root)
        mirror = SessionWorkspaceMirror(
            sandbox,
            workspace,
            sid,
            owner_key=owner,
            sandbox_id=lease.sandbox_id,
            generation=lease.generation,
        )
        result = mirror.reconcile(deletion_sync=True)
    for conflict in result.conflicts:
        logger.warning(
            "[workspace_sync] event=conflict path={} code={}",
            conflict.get("path", ""),
            conflict.get("code", ""),
        )
    if result.deleted_remote or result.deleted_local:
        logger.info(
            "[workspace_sync] event=settle owner={} session={} deleted_remote={} deleted_local={}",
            owner,
            sid,
            len(result.deleted_remote),
            len(result.deleted_local),
        )

def _snapshot_local_workspace(workspace: Path) -> Dict[str, Tuple[int, int]]:
    snapshot: Dict[str, Tuple[int, int]] = {}
    if not workspace.is_dir():
        return snapshot
    for path in workspace.rglob("*"):
        if not path.is_file() or path.is_symlink():
            continue
        try:
            rel = path.resolve().relative_to(workspace.resolve())
        except ValueError:
            continue
        if _should_skip_rel(rel, skip_top={SKILLS_DIR, "input"}):
            continue
        snapshot[rel.as_posix()] = _file_sig(path)
    return snapshot


def _changed_local_workspace_files(
    workspace: Path, before: Dict[str, Tuple[int, int]]
) -> List[Path]:
    changed: List[Path] = []
    for rel, signature in _snapshot_local_workspace(workspace).items():
        if before.get(rel) != signature:
            changed.append(workspace / rel)
    return changed


def _relative_workspace_path(path: Path, workspace: Path) -> str:
    try:
        return path.resolve().relative_to(workspace.resolve()).as_posix()
    except ValueError:
        return path.name


def _e2b_push_skills_incremental(
    sandbox: Any,
    lib_root: Path,
    remote_root: str,
    disabled: set[str],
    uploaded: Dict[str, Tuple[int, int]],
    only_names: Optional[set[str]] = None,
    remote_skills_dir: Optional[str] = None,
) -> Tuple[int, int]:
    """runtime/skills → 沙箱技能目录：只推新增/变更的 skill 文件。

    only_names 为 None 时推全部启用包；空集合不推；非空则只推这些名。
    remote_skills_dir 缺省 <remote_root>/skills；Home 传系统技能目录。
    """
    return _push_skills_incremental_shared(
        sandbox,
        lib_root,
        remote_root,
        disabled,
        uploaded,
        only_names,
        label="bash_sandbox",
        remote_skills_dir=remote_skills_dir,
    )


def _e2b_upload_tree(
    sandbox: Any,
    local_root: Path,
    remote_root: str,
    *,
    skip_top_dirs: set[str],
    label: str,
) -> None:
    """无会话 manifest 的一次性上传（测试/兼容）；生产路径走 incremental。"""
    if not local_root.is_dir():
        return
    batch: list[dict[str, Any]] = []
    count = 0
    for path in local_root.rglob("*"):
        if not path.is_file() or path.is_symlink():
            continue
        try:
            rel = path.resolve().relative_to(local_root.resolve())
        except ValueError:
            continue
        if _should_skip_rel(rel, skip_top=skip_top_dirs):
            continue
        remote_path = f"{remote_root}/{rel.as_posix()}"
        if not _e2b_remote_path_ok(remote_path):
            logger.warning(
                "[bash_sandbox] skip unsafe path in upload_tree label={} name={!r}",
                label,
                path.name[:120],
            )
            continue
        batch.append({"path": remote_path, "data": local_upload_data(path)})
        count += 1
        if len(batch) >= 32:
            _e2b_write_files(sandbox, batch)
            batch = []
    if batch:
        _e2b_write_files(sandbox, batch)
    logger.info("[bash_sandbox] e2b uploaded {}={} files={}", label, local_root, count)


def _e2b_write_files(sandbox: Any, files: list[dict[str, Any]]) -> None:
    _sync_write_files(sandbox, files, label="bash_sandbox")


def _e2b_run_command(
    sandbox: Any,
    command: str,
    remote_root: str,
    timeout_sec: int,
    envs: Optional[Dict[str, str]] = None,
) -> Tuple[Optional[int], str, str, bool]:
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        return 1, "", "E2B sandbox does not support commands.run", False
    try:
        result = run(
            command,
            envs={"DISPLAY": ":0", **(envs or {})},
            cwd=remote_root,
            timeout=max(1, int(timeout_sec)),
        )
    except Exception as exc:
        message = str(exc).lower()
        if "timeout" in message or "timed out" in message:
            return None, "", f"execution timed out after {timeout_sec}s", True
        if is_binding_failure_candidate(exc):
            # 让 _exec_e2b 统一探测并映射 410/503，不能吞成普通命令失败。
            raise
        logger.warning("[bash_sandbox] commands.run failed: {}", exc)
        return 1, "", str(exc), False
    exit_code = getattr(result, "exit_code", None)
    if exit_code is None:
        exit_code = getattr(result, "error", None) and 1 or 0
    stdout = str(getattr(result, "stdout", "") or "")
    stderr = str(getattr(result, "stderr", "") or "")
    return int(exit_code) if exit_code is not None else 0, stdout, stderr, False


def _e2b_incremental_sync_skills(
    sandbox: Any,
    remote_root: str,
    lib_root: Path,
    uploaded: Optional[Dict[str, Tuple[int, int]]] = None,
    remote_skills_dir: Optional[str] = None,
) -> List[str]:
    """远端技能目录 → runtime/skills：按 sha256 拉取新增/变更，直接写库。

    remote_skills_dir 缺省 <remote_root>/skills；Home 传系统技能目录。
    """
    remote_skills = (
        remote_skills_dir.rstrip("/")
        if remote_skills_dir
        else f"{remote_root}/{SKILLS_DIR}"
    )
    list_script = f"""
import hashlib
import json
from pathlib import Path
root = Path({remote_skills!r})
files = []
if root.is_dir():
    for p in root.rglob("*"):
        if p.is_file() and not p.is_symlink():
            try:
                rel = p.resolve().relative_to(root.resolve()).as_posix()
            except ValueError:
                continue
            if any(part.startswith(".") for part in Path(rel).parts):
                continue
            digest = hashlib.sha256()
            with p.open("rb") as handle:
                while True:
                    chunk = handle.read(65536)
                    if not chunk:
                        break
                    digest.update(chunk)
            st = p.stat()
            files.append({{
                "rel": rel,
                "size": int(st.st_size),
                "sha256": digest.hexdigest(),
            }})
print("__SKILLS_META__" + json.dumps(files, ensure_ascii=True))
"""
    try:
        stdout = run_remote_python(sandbox, list_script, timeout=60)
    except Exception as exc:
        logger.warning("[bash_sandbox] e2b list skills failed: {}", exc)
        return []

    remote_files: list[dict[str, Any]] = []
    for line in reversed((stdout or "").splitlines()):
        if "__SKILLS_META__" in line:
            import json

            payload = line.split("__SKILLS_META__", 1)[1].strip()
            try:
                remote_files = list(json.loads(payload or "[]"))
            except Exception:
                remote_files = []
            break

    lib_root.mkdir(parents=True, exist_ok=True)
    files_api = getattr(sandbox, "files", None)
    if files_api is None:
        return []

    synced_skills: set[str] = set()
    downloaded = 0
    skipped = 0
    for item in remote_files:
        rel = str(item.get("rel") or "").strip().replace("\\", "/")
        if not rel or "/" not in rel and rel.startswith("."):
            continue
        skill_name = rel.split("/", 1)[0]
        if not skill_name or skill_name.startswith("."):
            continue
        local_path = _skill_target_path(lib_root, rel)
        if local_path is None:
            continue
        remote_hash = str(item.get("sha256") or "").strip().lower()
        if remote_hash and local_path.is_file():
            try:
                if _file_sha256(local_path) == remote_hash:
                    skipped += 1
                    continue
            except OSError:
                pass

        remote_path = f"{remote_skills}/{rel}"
        try:
            expected_size = (
                int(item.get("size"))
                if item.get("size") is not None
                else None
            )
            download_remote_file_to_path(
                sandbox,
                remote_path,
                local_path,
                expected_size=expected_size,
                expected_hash=remote_hash or None,
                  max_bytes=_SKILL_FILE_MAX_BYTES,
            )
            synced_skills.add(skill_name)
            downloaded += 1
            if uploaded is not None:
                uploaded[remote_path] = _file_sig(local_path)
        except Exception as exc:
            logger.warning(
                "[bash_sandbox] e2b incremental download {} failed: {}",
                remote_path,
                exc,
            )

    synced = sorted(synced_skills)
    logger.info(
        "[bash_sandbox] e2b incremental sync skills downloaded={} skipped={} synced={}",
        downloaded,
        skipped,
        synced,
    )
    return synced


def _decode_and_truncate(raw: Optional[bytes], max_chars: int) -> Tuple[str, bool]:
    if not raw:
        return "", False
    return _truncate_text(raw.decode("utf-8", errors="replace"), max_chars)


def _truncate_text(text: str, max_chars: int) -> Tuple[str, bool]:
    if text is None:
        return "", False
    if len(text) <= max_chars:
        return text, False
    head = max_chars // 2
    tail = max_chars - head - 20
    if tail < 0:
        return text[:max_chars], True
    return text[:head] + "\n…[truncated]…\n" + text[-tail:], True
