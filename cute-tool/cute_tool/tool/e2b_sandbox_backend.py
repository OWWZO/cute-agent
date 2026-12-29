"""E2B cloud sandbox backend for code_interpreter / code_execution.

Flow: acquire a user sandbox → incrementally sync the shared Home
(login users, stage 4) or the session workspace (visitor fallback) →
run_code (persistent kernel) → download produced files → release.
"""

from __future__ import annotations

import json
import mimetypes
import os
import tempfile
import time
from pathlib import Path
from typing import Any

from loguru import logger

from cute_tool.tool.code_interpreter_policy import CodeInterpreterPermissionPolicy
from cute_tool.tool.e2b_session_sync import (
    SKILLS_DIR,
    SessionWorkspaceMirror,
    SyncResult,
    WorkspaceSyncError,
    mkdir_remote,
    record_uploaded,
    session_remote_root,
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
    iter_skill_files,
    push_skills_incremental,
    resolve_configured_skill_root,
    skill_upload_cache,
)
from cute_tool.tool.python_sandbox_executor import (
    PythonSandboxExecutionError,
    PythonSandboxExecutionResult,
)
from cute_tool.tool.sandbox_backend_config import (
    ensure_e2b_code_interpreter_ready,
    get_e2b_max_session_contexts,
    get_e2b_session_context_enabled,
    get_e2b_workdir,
    require_e2b_api_key,
)
from cute_tool.tool.user_sandbox_manager import (
    BINDING_PRESENT,
    SandboxBindingLostError,
    SandboxBindingUnavailableError,
    UserSandboxManager,
    get_user_sandbox_manager,
)
from cute_tool.util.log_util import stage_timer

_CONTEXT_LRU_PROTECT_SEC = 60.0


def _workspace_sync_failure(exc: Exception) -> dict[str, str]:
    return {
        "path": "",
        "code": "WORKSPACE_SYNC_FAILED",
        "message": str(exc),
    }


class E2BPythonSandboxExecutor:
    """Persistent E2B sandbox session with the same surface as the local executor."""

    def __init__(
        self,
        policy: CodeInterpreterPermissionPolicy,
        timeout_seconds: float = 120.0,
        initial_variables: dict[str, Any] | None = None,
        *,
        sandbox_factory: Any | None = None,
        owner_key: str | None = None,
        session_id: str | None = None,
        manager: UserSandboxManager | None = None,
        skill_library_root: str | Path | None = None,
        disabled_skill_names: set[str] | None = None,
    ):
        self._policy = policy
        self._timeout_seconds = float(timeout_seconds)
        self._initial_variables = dict(initial_variables or {})
        self._sandbox_factory = sandbox_factory
        self._owner_key = (owner_key or "").strip() or "visitor:anonymous"
        self._session_id = (session_id or "").strip() or "anonymous"
        self._manager_injected = manager is not None
        self._skill_library_root = resolve_configured_skill_root(skill_library_root)
        self._disabled_skill_names = {
            str(name).strip()
            for name in (disabled_skill_names or set())
            if name and str(name).strip()
        }
        self._policy_workspace = Path(policy.workspace_root).resolve()
        # 身份双路校验：路径 owner 与 owner_key 不一致直接报错。
        self._identity = resolve_home_identity(
            self._policy_workspace, self._owner_key
        )
        self._workdir = get_e2b_workdir()
        self._store: Any | None = None
        if self._identity is not None:
            self._local_workspace = self._identity.home_dir
            self._remote_home = remote_home_root(self._workdir)
            # workspace_root 变量/cwd 对齐 home/<cwd_rel>（默认
            # home/workspace），相对路径语义与 bash 一致。
            self._remote_workspace = self._identity.remote_cwd(
                self._remote_home
            )
        else:
            self._local_workspace = self._policy_workspace
            self._remote_home = ""
            self._remote_workspace = session_remote_root(self._session_id)
        self._local_output = Path(policy.output_dir).resolve()
        self._remote_output = self._to_remote(self._local_output)
        self._remote_input_map = {
            name: self._to_remote(Path(path))
            for name, path in policy.input_file_paths.items()
        }
        self._manager = (
            manager if manager is not None else self._build_manager(sandbox_factory)
        )
        self._sandbox: Any | None = None
        self._lease: Any | None = None
        self._context: Any | None = None
        self._context_id = ""
        self._context_sandbox_id = ""
        self._started = False
        self._produced_by_path: dict[str, dict[str, Any]] = {}
        self._sandbox_id = ""
        self._generation = 0
        self._mirror: Any | None = None
        self._last_sync_result: SyncResult = SyncResult()
        self._settled_inline = False

    def execute(
        self,
        code: str,
        source_file: str | None = None,
        *,
        skills: list[str] | None = None,
    ) -> PythonSandboxExecutionResult:
        self._settled_inline = False
        # 会话计数 + 同会话 context 排队；最后一个调用结束时收尾删除同步。
        with self._manager.session_execution(
            self._owner_key,
            self._session_id,
            on_last=(
                None if self._identity is not None else self._settle_deletions
            ),
            on_owner_last=(
                self._settle_deletions
                if self._identity is not None
                else None
            ),
        ) as inflight:
            self._ensure_started()
            assert self._sandbox is not None
            context = self._ensure_context()
            if context is not None and self._context_id:
                # 每次执行刷新 LRU，避免长期复用的上下文被误判为“最久未用”。
                self._manager.save_session_context(
                    self._owner_key,
                    self._session_id,
                    self._sandbox_id,
                    self._context_id,
                )
            if self._identity is not None:
                if self._store is None:
                    self._store = self._identity.open_store()
                self._mirror = self._identity.mirror(
                    self._sandbox,
                    self._store,
                    sandbox_id=self._sandbox_id,
                    generation=self._generation,
                    session_id=self._session_id,
                    workdir=self._workdir,
                )
            else:
                self._mirror = SessionWorkspaceMirror(
                    self._sandbox,
                    self._local_workspace,
                    self._session_id,
                    owner_key=self._owner_key,
                    sandbox_id=self._sandbox_id,
                    generation=self._generation,
                )
            with stage_timer(
                "code_execution", "reconcile", self._session_id
            ):
                try:
                    if self._identity is not None:
                        # 同 owner 并发时删除延后，只最后一家 settle 真删。
                        reconcile_result = self._mirror.push(
                            deletion_sync=(
                                self._manager.owner_inflight(
                                    self._owner_key
                                )
                                <= 1
                            ),
                            extra_paths=extract_tmp_references(code),
                        )
                    else:
                        reconcile_result = self._mirror.reconcile(
                            deletion_sync=inflight <= 1
                        )
                except WorkspaceSyncError as exc:
                    self._last_sync_result = exc.result
                    raise
                except Exception as exc:
                    self._manager.raise_if_binding_failure(
                        self._owner_key, self._sandbox_id, exc
                    )
                    failure = SyncResult(conflicts=[_workspace_sync_failure(exc)])
                    self._last_sync_result = failure
                    raise WorkspaceSyncError(
                        "WORKSPACE_SYNC_FAILED",
                        f"workspace reconcile failed: {exc}",
                        failure,
                    ) from exc
            self._last_sync_result = reconcile_result
            if reconcile_result.conflicts:
                raise WorkspaceSyncError(
                    reconcile_result.error_code(),
                    "workspace reconcile found conflicts; execution was not started",
                    reconcile_result,
                )
            before = None
            try:
                if self._identity is None:
                    before = self._mirror.snapshot_remote()
            except Exception as exc:
                self._manager.raise_if_binding_failure(
                    self._owner_key, self._sandbox_id, exc
                )
                failure = SyncResult(conflicts=[_workspace_sync_failure(exc)])
                failure.merge(reconcile_result)
                self._last_sync_result = failure
                raise WorkspaceSyncError(
                    "WORKSPACE_SYNC_FAILED",
                    f"workspace snapshot failed: {exc}",
                    failure,
                ) from exc
            pushed_skills: list[str] = []
            if (
                self._skill_library_root is not None
                and self._skill_library_root.is_dir()
                and skills
            ):
                if self._identity is not None:
                    # 系统技能推 .cute-system-skills + 链接，不污染
                    # Home、不登记 record_uploaded manifest。
                    cleanup_system_skill_links(
                        self._sandbox,
                        self._remote_home,
                        skills,
                        self._workdir,
                    )
                    push_skills_incremental(
                        self._sandbox,
                        self._skill_library_root,
                        self._remote_home,
                        self._disabled_skill_names,
                        skill_upload_cache(
                            self._sandbox_id, self._generation
                        ),
                        only_names=set(skills),
                        label="code_execution",
                        remote_skills_dir=system_skills_remote_dir(
                            self._workdir
                        ),
                    )
                    link_system_skills(
                        self._sandbox,
                        self._remote_home,
                        skills,
                        home_dir=self._identity.home_dir,
                        workdir=self._workdir,
                    )
                else:
                    uploaded = {
                        f"{self._remote_workspace}/{rel}": (
                            fingerprint.size,
                            fingerprint.mtime_ns,
                        )
                        for rel, fingerprint in self._mirror.local_state().items()
                    }
                    push_skills_incremental(
                        self._sandbox,
                        self._skill_library_root,
                        self._remote_workspace,
                        self._disabled_skill_names,
                        uploaded,
                        only_names=set(skills),
                        label="code_execution",
                    )
                pushed_skills = list(dict.fromkeys(skills))
            started_at = time.monotonic()
            wrapped = self._wrap_user_code(code, source_file=source_file)
            execution, run_error = self._run_code_with_recovery(wrapped, context)
            if isinstance(run_error, SandboxBindingLostError):
                raise run_error

            sync_result = SyncResult()
            sync_result.merge(reconcile_result)
            with stage_timer(
                "code_execution", "apply_remote_changes", self._session_id
            ):
                try:
                    if self._identity is not None:
                        applied = self._mirror.pull(
                            deletion_sync=(
                                self._manager.owner_inflight(
                                    self._owner_key
                                )
                                <= 1
                            )
                        )
                    else:
                        applied = self._mirror.apply_remote_changes(
                            before,
                            produced_paths=None,
                            deletion_sync=(
                                self._manager.session_inflight(
                                    self._owner_key, self._session_id
                                )
                                <= 1
                            ),
                        )
                    sync_result.merge(applied)
                    # 只有 reconcile 和 apply 都就地做过删除，才不需要收尾补一次。
                    self._settled_inline = (
                        applied.deletion_sync_enabled
                        and reconcile_result.deletion_sync_enabled
                    )
                except WorkspaceSyncError as exc:
                    sync_result.merge(exc.result)
                    self._last_sync_result = sync_result
                    raise
                except Exception as exc:
                    self._manager.raise_if_binding_failure(
                        self._owner_key, self._sandbox_id, exc
                    )
                    failure = SyncResult(conflicts=[_workspace_sync_failure(exc)])
                    sync_result.merge(failure)
                    self._last_sync_result = sync_result
                    raise WorkspaceSyncError(
                        "WORKSPACE_SYNC_FAILED",
                        f"workspace apply failed: {exc}",
                        sync_result,
                    ) from exc
            self._last_sync_result = sync_result
            self._record_uploaded_skills(pushed_skills)
            if sync_result.conflicts:
                for conflict in sync_result.conflicts:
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
            if run_error is not None:
                raise run_error

            duration_ms = int((time.monotonic() - started_at) * 1000)
            stdout, stderr = _extract_logs(execution)
            error_obj = getattr(execution, "error", None)
            result_value = _extract_text_result(execution)

            produced = self._produced_from_downloaded(sync_result.downloaded)
            for item in produced:
                path = str(item.get("file_path") or "")
                if path:
                    self._produced_by_path[path] = item

            if error_obj is not None:
                error_text = _format_execution_error(error_obj)
                if stderr:
                    stderr = f"{stderr}\n{error_text}".strip()
                else:
                    stderr = error_text
                raise PythonSandboxExecutionError(
                    {
                        "stdout": stdout,
                        "stderr": stderr,
                        "error": error_text,
                        "produced_files": produced,
                        "result": result_value,
                        "duration_ms": duration_ms,
                        "returncode": 1,
                        "error_type": "runtime",
                        "workspace_sync": sync_result.to_workspace_sync(),
                    }
                )

            return PythonSandboxExecutionResult(
                stdout=stdout,
                stderr=stderr,
                produced_files=produced,
                result=result_value,
                duration_ms=duration_ms,
                stdout_truncated=False,
                stderr_truncated=False,
                returncode=0,
                workspace_sync=sync_result.to_workspace_sync(),
            )

    def produced_files(self) -> list[dict[str, Any]]:
        return list(self._produced_by_path.values())

    def _record_uploaded_skills(self, skill_names: list[str]) -> None:
        # Home 路径系统技能不在 Home 内，record_uploaded 登记退役；
        # visitor 旧路径仍登记（阶段 6 随旧链删除）。
        if self._identity is not None:
            return
        if self._skill_library_root is None:
            return
        for skill_name in skill_names:
            skill_dir = self._skill_library_root / skill_name
            if not skill_dir.is_dir():
                continue
            for rel, path in iter_skill_files(skill_dir):
                record_uploaded(
                    self._local_workspace,
                    f"{SKILLS_DIR}/{skill_name}/{rel.as_posix()}",
                    path,
                    owner_key=self._owner_key,
                    sandbox_id=self._sandbox_id,
                    generation=self._generation,
                )

    def workspace_sync(self) -> dict[str, Any]:
        return self._last_sync_result.to_workspace_sync()

    def _settle_deletions(self) -> None:
        """收尾统一传播一次删除：Home 同 owner 最后一家 push+pull
        真删；visitor 本会话最后一家 reconcile。"""
        if self._settled_inline:
            return
        mirror = self._mirror
        if mirror is None or self._sandbox is None:
            return
        if self._identity is not None:
            result = mirror.push(deletion_sync=True)
            result.merge(mirror.pull(deletion_sync=True))
            self._close_store()
        else:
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
                self._owner_key,
                self._session_id,
                len(result.deleted_remote),
                len(result.deleted_local),
            )

    def _close_store(self) -> None:
        if self._store is not None:
            try:
                self._store.close()
            finally:
                self._store = None

    def close(self) -> None:
        self._close_store()
        lease = self._lease
        self._lease = None
        self._sandbox = None
        self._started = False
        self._context = None
        self._context_id = ""
        self._context_sandbox_id = ""
        self._sandbox_id = ""
        self._generation = 0
        self._mirror = None
        self._last_sync_result = SyncResult()
        if lease is None:
            return
        self._manager.release(self._owner_key)

    def _ensure_started(self) -> None:
        if self._started and self._sandbox is not None:
            return
        if self._sandbox_factory is None and not self._manager_injected:
            require_e2b_api_key()
        with stage_timer("code_execution", "acquire", self._session_id):
            lease = self._manager.acquire(
                self._owner_key,
                max(1, int(self._timeout_seconds)),
                ensure_desktop=False,
            )
        try:
            with stage_timer(
                "code_execution", "jupyter_ready", self._session_id
            ):
                ensure_e2b_code_interpreter_ready(lease.sandbox)
        except Exception as exc:
            status = self._manager.classify_binding_failure(
                lease.sandbox_id, exc
            )
            if status == BINDING_PRESENT:
                logger.warning(
                    "[e2b_context] sandbox paused during readiness owner={} "
                    "session={} id={}; reconnecting the same binding",
                    self._owner_key,
                    self._session_id,
                    lease.sandbox_id,
                )
                try:
                    fresh = self._manager.reconnect_sandbox(
                        self._owner_key,
                        lease.sandbox_id,
                        max(1, int(self._timeout_seconds)),
                    )
                    ensure_e2b_code_interpreter_ready(fresh)
                except Exception as retry_exc:
                    self._manager.release(self._owner_key)
                    retry_status = self._manager.classify_binding_failure(
                        lease.sandbox_id, retry_exc
                    )
                    self._manager.raise_for_binding_status(
                        self._owner_key,
                        lease.sandbox_id,
                        retry_status,
                        retry_exc,
                    )
                    raise SandboxBindingUnavailableError(
                        self._owner_key, lease.sandbox_id, str(retry_exc)
                    ) from retry_exc
                lease.sandbox = fresh
            else:
                self._manager.release(self._owner_key)
                self._manager.raise_for_binding_status(
                    self._owner_key, lease.sandbox_id, status, exc
                )
                raise SandboxBindingUnavailableError(
                    self._owner_key, lease.sandbox_id, str(exc)
                ) from exc
        self._lease = lease
        self._sandbox = lease.sandbox
        self._sandbox_id = lease.sandbox_id
        self._generation = lease.generation
        if self._identity is None:
            self._remote_workspace = session_remote_root(self._session_id)
        self._started = True
        self._prepare_remote_layout()

    def _prepare_remote_layout(self) -> None:
        assert self._sandbox is not None
        try:
            if self._identity is not None:
                ensure_watcher(self._sandbox, self._workdir)
                ensure_remote_dirs(
                    self._sandbox,
                    [self._remote_home, self._remote_workspace],
                )
            else:
                mkdir_remote(self._sandbox, self._remote_workspace)
        except Exception as exc:
            self._manager.raise_if_binding_failure(
                self._owner_key, self._sandbox_id, exc
            )
            raise

    def _ensure_context(self) -> Any | None:
        if self._context is not None and self._context_sandbox_id == self._sandbox_id:
            return self._context
        if not get_e2b_session_context_enabled():
            return None
        row = self._manager.load_session_context(self._owner_key, self._session_id)
        if (
            row is not None
            and str(row["sandbox_id"] or "") == self._sandbox_id
            and str(row["context_id"] or "")
        ):
            context_id = str(row["context_id"])
            self._context = self._build_context(context_id)
            self._context_id = context_id
            self._context_sandbox_id = self._sandbox_id
            self._manager.save_session_context(
                self._owner_key, self._session_id, self._sandbox_id, context_id
            )
            return self._context
        return self._create_context()

    def _build_context(self, context_id: str) -> Any:
        from e2b_code_interpreter.models import Context

        return Context(context_id, "python", self._remote_workspace)

    def _create_context(self) -> Any:
        self._enforce_context_limit()
        started_at = time.monotonic()
        context = self._sandbox.create_code_context(cwd=self._remote_workspace)
        context_id = str(getattr(context, "id", ""))
        logger.info(
            "[e2b_context] created owner={} session={} id={} ms={}",
            self._owner_key,
            self._session_id,
            context_id,
            int((time.monotonic() - started_at) * 1000),
        )
        self._context = context
        self._context_id = context_id
        self._context_sandbox_id = self._sandbox_id
        self._manager.save_session_context(
            self._owner_key, self._session_id, self._sandbox_id, context_id
        )
        return context

    def _enforce_context_limit(self) -> None:
        max_contexts = get_e2b_max_session_contexts()
        # 保护窗口必须覆盖一次最长执行，否则别的会话能把正在跑的上下文淘汰掉。
        protect_sec = max(_CONTEXT_LRU_PROTECT_SEC, self._timeout_seconds + 30.0)
        rows = [
            row
            for row in self._manager.oldest_session_contexts(self._owner_key, 0)
            if str(row["session_id"]) != self._session_id
        ]
        excess = len(rows) - max_contexts + 1
        if excess <= 0:
            return
        now = self._manager.now()
        evicted = 0
        for row in rows:
            if evicted >= excess:
                break
            if now - float(row["last_used_at"] or 0) < protect_sec:
                continue
            if (
                self._manager.session_inflight(
                    str(row["owner_key"]), str(row["session_id"])
                )
                > 0
            ):
                # 正在执行的会话可能有未收口的远端写入，淘汰它会丢结果。
                continue
            sandbox_id = str(row["sandbox_id"] or "")
            if sandbox_id == self._sandbox_id:
                self._remove_stored_context(str(row["context_id"] or ""))
            self._manager.delete_session_context(
                str(row["owner_key"]), str(row["session_id"])
            )
            evicted += 1
        if evicted < excess:
            raise RuntimeError(
                f"E2B 会话数已达上限（{max_contexts}），请稍后再试"
            )

    def _remove_stored_context(self, context_id: str) -> None:
        if not context_id:
            return
        try:
            self._sandbox.remove_code_context(context_id)
        except Exception as exc:
            # context 可能已经不存在，淘汰失败也必须继续删记录。
            logger.warning(
                "[e2b_context] evict failed owner={} session={} id={}: {}",
                self._owner_key,
                self._session_id,
                context_id,
                exc,
            )

    def _run_code_with_recovery(
        self, wrapped: str, context: Any | None
    ) -> tuple[Any | None, Exception | None]:
        try:
            with stage_timer("code_execution", "run_code", self._session_id):
                return self._run_once(wrapped, context), None
        except Exception as exc:
            if self._is_execution_timeout(exc):
                self._restart_context_after_timeout(context)
                return None, self._timeout_error()
            if not self._is_context_not_found(exc, context):
                try:
                    self._manager.raise_if_binding_failure(
                        self._owner_key, self._sandbox_id, exc
                    )
                except (
                    SandboxBindingLostError,
                    SandboxBindingUnavailableError,
                ) as binding_exc:
                    return None, binding_exc
                return None, exc
        recovered = self._recreate_context(context)
        try:
            with stage_timer("code_execution", "run_code_retry", self._session_id):
                return self._run_once(wrapped, recovered), None
        except Exception as exc:
            if self._is_execution_timeout(exc):
                self._restart_context_after_timeout(recovered)
                return None, self._timeout_error()
            return None, exc

    def _run_once(self, wrapped: str, context: Any | None) -> Any:
        timeout = max(1, int(self._timeout_seconds))
        if context is None:
            return self._sandbox.run_code(wrapped, timeout=timeout)
        return self._sandbox.run_code(wrapped, context=context, timeout=timeout)

    def _timeout_error(self) -> TimeoutError:
        return TimeoutError(
            f"Python sandbox exceeded {self._timeout_seconds:.0f}s"
        )

    def _is_execution_timeout(self, exc: BaseException) -> bool:
        # E2B 的 "Request timed out" 只是网络请求超时，不能当成内核卡死。
        message = str(exc).casefold()
        return "execution timed out" in message

    def _is_context_not_found(
        self, exc: BaseException, context: Any | None
    ) -> bool:
        if context is None:
            return False
        message = str(exc).casefold()
        # 只认指向 context 的 404：沙箱本身消失时也会抛 NotFoundException，
        # 那种情况重建 context 也必然失败，不能当成 context 失效。
        if "context" in message and "not found" in message:
            return True
        if "context" not in message:
            return False
        try:
            live_ids = {
                str(item.id) for item in self._sandbox.list_code_contexts()
            }
        except Exception:
            return False
        return str(getattr(context, "id", "")) not in live_ids

    def _recreate_context(self, context: Any | None) -> Any:
        self._manager.delete_session_context(self._owner_key, self._session_id)
        if context is not None and str(getattr(context, "id", "")) == self._context_id:
            self._context = None
            self._context_id = ""
        return self._create_context()

    def _restart_context_after_timeout(self, context: Any | None) -> None:
        if context is None:
            return
        try:
            self._sandbox.restart_code_context(context)
            return
        except Exception as exc:
            logger.warning(
                "[e2b_context] restart failed owner={} session={} id={}: {}",
                self._owner_key,
                self._session_id,
                getattr(context, "id", ""),
                exc,
            )
        try:
            self._recreate_context(context)
        except Exception:
            logger.exception(
                "[e2b_context] recreate after restart failure failed "
                "owner={} session={}",
                self._owner_key,
                self._session_id,
            )

    def _build_manager(self, sandbox_factory: Any | None) -> UserSandboxManager:
        if sandbox_factory is None:
            return get_user_sandbox_manager()

        if self._identity is not None:
            # 测试工厂 DB 不能落 Home/.cute（会进同步范围）。
            fd, db_path = tempfile.mkstemp(
                prefix="e2b-sandbox-", suffix=".sqlite"
            )
        else:
            cute_dir = self._local_workspace / ".cute"
            cute_dir.mkdir(parents=True, exist_ok=True)
            fd, db_path = tempfile.mkstemp(
                prefix="e2b-sandbox-",
                suffix=".sqlite",
                dir=str(cute_dir),
            )
        os.close(fd)

        def create_for_test(*_args: Any, **kwargs: Any) -> Any:
            return sandbox_factory(**kwargs)

        return UserSandboxManager(
            db_path=db_path,
            create_fn=create_for_test,
            start_reaper=False,
        )

    def _to_remote(self, local_path: Path) -> str:
        local_resolved = local_path.resolve()
        if self._identity is not None:
            # Home 内路径映射 home/<rel>；policy workspace 本身
            # 映射 cwd（home/<cwd_rel>）；Home 外按名落 cwd。
            if local_resolved == self._policy_workspace:
                return self._remote_workspace
            try:
                relative = local_resolved.relative_to(
                    self._identity.home_dir
                )
            except ValueError:
                return f"{self._remote_workspace}/{local_resolved.name}"
            if not relative.parts:
                return self._remote_home
            return f"{self._remote_home}/{relative.as_posix()}"
        try:
            relative = local_resolved.relative_to(self._local_workspace)
        except ValueError:
            return f"{self._remote_workspace}/{local_resolved.name}"
        remote = f"{self._remote_workspace}/{relative.as_posix()}".rstrip("/")
        return remote if remote else self._remote_workspace

    def _produced_from_downloaded(self, changed: list[str]) -> list[dict[str, Any]]:
        produced: list[dict[str, Any]] = []
        for rel in changed:
            local_path = (self._local_workspace / rel).resolve()
            if not local_path.is_file():
                continue
            # Home downloaded 是 Home 相对路径；对外 relative_path
            # 剥 cwd 前缀（workspace/ 等），cwd 外保留全路径。
            relative_path = rel
            if self._identity is not None:
                prefix = self._identity.cwd_rel.rstrip("/") + "/"
                if rel.startswith(prefix):
                    relative_path = rel[len(prefix):]
            mime_type, _ = mimetypes.guess_type(local_path.name)
            produced.append(
                {
                    "file_path": str(local_path),
                    "relative_path": relative_path,
                    "name": local_path.name,
                    "size": local_path.stat().st_size,
                    "mime_type": mime_type or "application/octet-stream",
                }
            )
        return produced

    def _wrap_user_code(
        self,
        code: str,
        *,
        source_file: str | None = None,
    ) -> str:
        # 每个会话一个独立 context，且 context 可能被重建（压缩/超时重启），
        # 因此 bootstrap 每次执行都注入；cwd 始终对齐当前会话工作区（与 bash 一致）。
        remote_inputs = {
            name: self._remote_input_map.get(name, path)
            for name, path in self._policy.input_file_paths.items()
        }
        remote_source = self._resolve_remote_source_file(source_file)
        remote_cwd = self._remote_workspace
        analysis_helpers = ""
        if self._policy.profile != "workspace":
            analysis_helpers = """
def build_output_path(file_name: str) -> str:
    target = Path(output_dir).joinpath(file_name)
    target.parent.mkdir(parents=True, exist_ok=True)
    return str(target)

def resolve_input_path(file_name: str) -> str:
    key = (file_name or "").strip().replace("\\\\", "/")
    if not key:
        raise FileNotFoundError("文件路径不能为空")
    if key in input_file_paths:
        return input_file_paths[key]
    base = Path(key).name
    if base in input_file_paths:
        return input_file_paths[base]
    root = Path(workspace_root)
    exact = root.joinpath(key)
    if exact.is_file():
        return str(exact)
    staged = root.joinpath("input", base)
    if staged.is_file():
        return str(staged)
    skip = {".git", ".venv", "venv", "node_modules", "__pycache__"}
    hits = []
    for path in root.rglob(base):
        if not path.is_file():
            continue
        rel = path.relative_to(root)
        if any(part in skip or part.startswith(".") for part in rel.parts[:-1]):
            continue
        hits.append(path)
    if len(hits) == 1:
        return str(hits[0])
    if len(hits) > 1:
        names = ", ".join(item.relative_to(root).as_posix() for item in hits)
        raise FileNotFoundError(f"工作区内有多个同名文件：{base}；candidates: {names}")
    raise FileNotFoundError(f"未找到输入文件：{key}")
"""
        bootstrap = f"""
import os
import sys
from pathlib import Path

workspace_root = {self._remote_workspace!r}
home_root = {self._remote_home!r}
system_skills_root = {system_skills_remote_dir(self._workdir) if self._identity is not None else ''!r}
output_dir = {self._remote_output!r}
input_file_paths = {json.dumps(remote_inputs, ensure_ascii=True)}
permission_profile = {self._policy.profile!r}
input_files = [{{"name": n, "path": p}} for n, p in input_file_paths.items()]
Path(workspace_root).mkdir(parents=True, exist_ok=True)
os.chdir({remote_cwd!r})
if os.getcwd() not in sys.path:
    sys.path.insert(0, os.getcwd())
{analysis_helpers}

def read_text_file(file_path: str, encoding: str = "utf-8") -> str:
    return Path(file_path).read_text(encoding=encoding)

def write_text_file(file_path: str, content: str, encoding: str = "utf-8") -> str:
    target = Path(file_path)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(content, encoding=encoding)
    return str(target)

def build_workspace_path(relative_path: str) -> str:
    if permission_profile != "workspace":
        raise PermissionError("当前权限档位不允许构建工作区任意路径，请改用 build_output_path().")
    target = Path(workspace_root).joinpath(relative_path)
    target.parent.mkdir(parents=True, exist_ok=True)
    return str(target)

"""
        for key, value in self._initial_variables.items():
            if not str(key).isidentifier():
                continue
            try:
                bootstrap += f"{key} = {json.dumps(value, ensure_ascii=True)}\n"
            except (TypeError, ValueError):
                bootstrap += f"{key} = {repr(str(value))}\n"

        # Align with ``python script.py``: inject script metadata before user code.
        meta = f"__name__ = '__main__'\n__file__ = {remote_source!r}\n"
        return f"{bootstrap}\n{meta}\n{code}\n"

    def _resolve_remote_source_file(self, source_file: str | None) -> str:
        if source_file and str(source_file).strip():
            local = Path(str(source_file).strip())
            try:
                if local.is_absolute():
                    return self._to_remote(local.resolve())
                if self._identity is not None:
                    # 相对路径同时试 Home 根与 cwd，存在者优先。
                    for base in (
                        self._identity.home_dir,
                        self._policy_workspace,
                    ):
                        candidate = (base / local).resolve()
                        if candidate.is_file():
                            return self._to_remote(candidate)
                    return self._to_remote(
                        (self._policy_workspace / local).resolve()
                    )
                return self._to_remote(
                    (self._local_workspace / local).resolve()
                )
            except Exception:
                pass
        return f"{self._remote_workspace}/__code_execution__.py"


def _extract_logs(execution: Any) -> tuple[str, str]:
    logs = getattr(execution, "logs", None)
    stdout_parts = list(getattr(logs, "stdout", None) or [])
    stderr_parts = list(getattr(logs, "stderr", None) or [])
    stdout = "\n".join(_message_text(part) for part in stdout_parts)
    stderr = "\n".join(_message_text(part) for part in stderr_parts)
    # Some SDK versions also expose text fields.
    if not stdout and getattr(execution, "text", None):
        stdout = str(execution.text)
    return _sanitize_text(stdout), _sanitize_text(stderr)


def _message_text(part: Any) -> str:
    if part is None:
        return ""
    if isinstance(part, str):
        return part
    for attr in ("line", "text", "content", "message"):
        value = getattr(part, attr, None)
        if value:
            return str(value)
    return str(part)


def _extract_text_result(execution: Any) -> Any:
    results = list(getattr(execution, "results", None) or [])
    for item in results:
        text = getattr(item, "text", None)
        if text:
            return text
        raw = getattr(item, "json", None)
        if raw is not None:
            return raw
    return None


def _format_execution_error(error_obj: Any) -> str:
    name = getattr(error_obj, "name", None) or type(error_obj).__name__
    value = getattr(error_obj, "value", None) or str(error_obj)
    traceback = getattr(error_obj, "traceback", None) or ""
    parts = [f"{name}: {value}".strip(": ")]
    if traceback:
        parts.append(str(traceback))
    return _sanitize_text("\n".join(parts))


def _sanitize_text(value: str) -> str:
    if not value:
        return value
    return value.encode("utf-8", errors="replace").decode("utf-8")
