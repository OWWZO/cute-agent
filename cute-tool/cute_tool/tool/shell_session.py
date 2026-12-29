# -*- coding: utf-8 -*-
"""Codex 式 shell 会话：pipe / PTY 两种后端，Java 只持有 session_id。

Java 侧只做控制面，真正的 E2B CommandHandle、reader 线程、输出缓冲和
工作区同步都留在这个进程内。
"""

from __future__ import annotations

import codecs
import os
import posixpath
import re
import secrets
import threading
import time
import uuid
from collections import deque
from contextlib import contextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional, Tuple

from loguru import logger

from cute_tool.model.protocal import (
    ShellInputRequest,
    ShellSessionResponse,
    ShellStartRequest,
    ShellTerminateRequest,
)
from cute_tool.tool.bash_sandbox import (
    _e2b_incremental_sync_skills,
    _e2b_push_skills_incremental,
    _iter_skill_files,
    _resolve_skills_to_push,
)
from cute_tool.tool.e2b_home_sync import (
    cleanup_system_skill_links,
    ensure_remote_dirs,
    extract_tmp_references,
    link_system_skills,
    resolve_home_cwd,
    resolve_home_identity,
    system_skills_remote_dir,
)
from cute_tool.tool.e2b_home_watcher import ensure_watcher, remote_home_root
from cute_tool.tool.e2b_session_sync import (
    SKILLS_DIR,
    SessionWorkspaceMirror,
    SyncResult,
    mkdir_remote,
    record_uploaded,
    session_remote_root,
)
from cute_tool.tool.e2b_skill_sync import skill_upload_cache
from cute_tool.tool.sandbox_backend_config import get_e2b_workdir
from cute_tool.tool.shell_process_cleanup import (
    classify_session_processes,
    cleanup_confirmed_processes,
    inspect_remote_processes,
    reconcile_orphan_sessions,
    shell_process_env,
)
from cute_tool.tool.shell_completion_outbox import (
    build_envelope,
    get_shell_completion_outbox,
)
from cute_tool.tool.shell_session_ledger import (
    ShellSessionLedger,
    ShellSessionRecord,
)
from cute_tool.tool.user_sandbox_manager import (
    SandboxLease,
    get_user_sandbox_manager,
)

STATUS_STARTING = "starting"
STATUS_IDLE = "idle"
STATUS_RUNNING_COMMAND = "running_command"
STATUS_SYNCING = "syncing"
STATUS_EXITING = "exiting"
STATUS_EXITED = "exited"
STATUS_TERMINATED = "terminated"
STATUS_LOST = "lost"
STATUS_QUEUED = "queued"

COMMAND_QUEUED = "queued"
COMMAND_RUNNING = "running"
COMMAND_SYNCING = "syncing"
COMMAND_DONE = "done"
COMMAND_UNKNOWN = "unknown"

_CTRL_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_PROMPT_RE = re.compile(
    r"^[A-Za-z0-9_.-]+@[A-Za-z0-9_.-]+:[^\r\n]*[#$][ \t]*$"
)
_WRAPPER_START_RE = re.compile(
    r"^[A-Za-z0-9_.-]+@[A-Za-z0-9_.-]+:[^\r\n]*[#$][ \t]*\{[ \t]*$"
)
_PROMPT_HOST_PREFIX_RE = re.compile(
    r"^[A-Za-z0-9_.-]+@[A-Za-z0-9_.-]+:"
)
_PROMPT_PREFIXES = ("user@e2b:", "root@e2b:")
_PTY_STARTUP_COMMAND = "stty -echo 2>/dev/null || true"
_MAX_TRANSCRIPT_BYTES = 1024 * 1024
# start bootstrap（settle 等待/acquire/orphan reconcile/workspace 同步/
# skills 推送/进程启动）单次 attempt 的总 deadline。冷恢复（E2B 暂停沙箱
# FS-only compact 后首条命令）可能超过 40s：第一次超时不直接失败，等旧
# worker 在阶段边界自清理并释放 owner 锁后，用同一 session_id /
# client_request_id 自动重试一次，吃已被唤醒的热沙箱。
# 总预算：40（attempt1）+ 30（等旧 worker 清理上限）+ 40（attempt2）
# = 110s bootstrap + yield(<=30s) + settle 短等(2s)。Java start 超时
# = yield + 120s，shell_proxy read = 160s，保证 Python 先返回结构化
# 错误，而不是 Java/proxy 先把 socket 掐断。不要把单次 deadline 无脑
# 放宽：重试的语义是放弃冷 worker、第二次吃热沙箱。
_START_BOOTSTRAP_DEADLINE_SEC = 40.0
_BOOTSTRAP_CLEANUP_WAIT_SEC = 30.0
_BOOTSTRAP_MAX_ATTEMPTS = 2
# 下一条 start 等上一条异步 settle 的上限：等不到就带 syncPending 继续，
# 不能让 settle 挂死把新命令也拖死。
_PENDING_SETTLE_WAIT_SEC = 10.0
# 同步响应短等 settle 的上限：settle 正常很快，等它保住「命令结束文件已
# 同步回本地」的时序；挂住超过上限就带 syncPending 先返回。
_SETTLE_SYNC_WAIT_SEC = 2.0
_TERMINATE_TOMBSTONE_TTL_SEC = 600.0


def _max_buffer_bytes() -> int:
    raw = os.getenv("SHELL_MAX_BUFFER_BYTES", str(1024 * 1024))
    try:
        return max(1024, int(raw))
    except (TypeError, ValueError):
        return 1024 * 1024


_MAX_BUFFER_BYTES = _max_buffer_bytes()
_SENTINEL_PREFIX = "__CUTE_CMD_DONE__"
_SESSION_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")


class ShellSessionError(RuntimeError):
    status_code = 400

    def __init__(
        self,
        message: str,
        *,
        error_code: str,
        status_code: int = 400,
        stage: Optional[str] = None,
        attempt: Optional[int] = None,
    ):
        super().__init__(message)
        self.error_code = error_code
        self.status_code = status_code
        # bootstrap 超时时卡住的阶段名（settle/acquire/sync/start/restore）
        # 与 attempt 序号，HTTP 层原样透传到错误响应字段。
        self.stage = stage
        self.attempt = attempt


class _BootstrapStages:
    """bootstrap 分段计时：worker 线程写、调用方超时时读快照定段。"""

    def __init__(
        self,
        *,
        session_id: str,
        client_request_id: str,
        attempt: int,
        initial_stage: Optional[str] = None,
    ) -> None:
        self.session_id = session_id
        self.client_request_id = client_request_id
        self.attempt = attempt
        self._lock = threading.Lock()
        self._started_at = time.monotonic()
        self._current: Optional[str] = None
        self._current_started_at = self._started_at
        self._completed: Dict[str, float] = {}
        if initial_stage:
            self._begin(initial_stage)

    def _begin(self, stage: str) -> None:
        with self._lock:
            self._current = stage
            self._current_started_at = time.monotonic()
        logger.debug(
            "[shell_session] bootstrap stage begin session={} attempt={} stage={}",
            self.session_id,
            self.attempt,
            stage,
        )

    @contextmanager
    def stage(self, stage: str):
        self._begin(stage)
        started_at = time.monotonic()
        try:
            yield
        except BaseException:
            elapsed = time.monotonic() - started_at
            with self._lock:
                self._completed[stage] = elapsed
            logger.warning(
                "[shell_session] bootstrap stage failed session={} attempt={} "
                "stage={} elapsed_ms={} total_ms={}",
                self.session_id,
                self.attempt,
                stage,
                int(elapsed * 1000),
                int((time.monotonic() - self._started_at) * 1000),
            )
            raise
        elapsed = time.monotonic() - started_at
        with self._lock:
            self._completed[stage] = elapsed
            if self._current == stage:
                self._current = None
        logger.info(
            "[shell_session] bootstrap stage done session={} attempt={} "
            "stage={} elapsed_ms={} total_ms={}",
            self.session_id,
            self.attempt,
            stage,
            int(elapsed * 1000),
            int((time.monotonic() - self._started_at) * 1000),
        )

    def snapshot(self) -> Dict[str, Any]:
        now = time.monotonic()
        with self._lock:
            return {
                "stage": self._current or "unknown",
                "stage_elapsed_sec": max(0.0, now - self._current_started_at)
                if self._current
                else 0.0,
                "total_elapsed_sec": max(0.0, now - self._started_at),
                "completed": dict(self._completed),
            }

    def summary(self) -> str:
        snap = self.snapshot()
        parts = [
            f"{name}={int(elapsed * 1000)}ms"
            for name, elapsed in snap["completed"].items()
        ]
        return " ".join(parts) if parts else "no-stage-completed"


class _BootstrapTimeout(Exception):
    """单次 bootstrap attempt 超时；携带旧 worker 供重试前确认其已退出。"""

    def __init__(self, worker, holder, tracker, snapshot):
        super().__init__("bootstrap attempt timed out")
        self.worker = worker
        self.holder = holder
        self.tracker = tracker
        self.snapshot = snapshot


def require_valid_session_id(session_id: str) -> str:
    """session_id 必须是单个 URL 路径段，杜绝 ``../`` 穿越到其它端点。"""
    value = (session_id or "").strip()
    if not _SESSION_ID_RE.fullmatch(value):
        raise ShellSessionError(
            "session_id must be 1-64 chars of [A-Za-z0-9_-]",
            error_code="SHELL_SESSION_ID_INVALID",
            status_code=400,
        )
    return value


def _strip_terminal_escapes(text: str) -> Tuple[str, str]:
    out: List[str] = []
    index = 0
    length = len(text)
    while index < length:
        escape = text.find("\x1b", index)
        if escape < 0:
            out.append(text[index:])
            return "".join(out), ""
        out.append(text[index:escape])
        cursor = escape + 1
        if cursor >= length:
            return "".join(out), text[escape:]
        kind = text[cursor]
        if kind == "[":
            cursor += 1
            while cursor < length and 0x20 <= ord(text[cursor]) <= 0x3f:
                cursor += 1
            if cursor >= length:
                return "".join(out), text[escape:]
            if 0x40 <= ord(text[cursor]) <= 0x7e:
                index = cursor + 1
                continue
            index = escape + 1
            continue
        if kind == "]":
            cursor += 1
            while cursor < length:
                if text[cursor] == "\x07":
                    index = cursor + 1
                    break
                if text[cursor] == "\x1b":
                    if cursor + 1 >= length:
                        return "".join(out), text[escape:]
                    if text[cursor + 1] == "\\":
                        index = cursor + 2
                        break
                cursor += 1
            else:
                return "".join(out), text[escape:]
            continue
        if 0x20 <= ord(kind) <= 0x2f:
            cursor += 1
            while cursor < length and 0x20 <= ord(text[cursor]) <= 0x2f:
                cursor += 1
            if cursor >= length:
                return "".join(out), text[escape:]
            if 0x30 <= ord(text[cursor]) <= 0x7e:
                index = cursor + 1
                continue
            index = escape + 1
            continue
        if 0x30 <= ord(kind) <= 0x7e:
            index = cursor + 1
            continue
        index = escape + 1
    return "".join(out), ""


def _could_be_prompt_prefix(line: str) -> bool:
    if not line:
        return False
    if _PROMPT_RE.match(line) or _WRAPPER_START_RE.match(line):
        return True
    if _PROMPT_HOST_PREFIX_RE.match(line):
        return True
    if "@" in line and re.match(r"^[A-Za-z0-9_.-]+@[A-Za-z0-9_.-]*$", line):
        return True
    return any(prefix.startswith(line) for prefix in _PROMPT_PREFIXES)


class _TerminalOutputFilter:
    """把 PTY 输出收敛成命令结果：去掉终端控制序列、提示符和内部回显。"""

    def __init__(self) -> None:
        self._escape_carry = ""
        self._pending_cr = False
        self._line = ""
        self._line_emitted = False
        self._at_output_start = True
        self._wrapper_expected = False
        self._wrapper_active = False
        self._wrapper_nonce = ""
        self._wrapper_nonce_seen = False
        self._wrapper_tail_seen = False

    def reset(self, command: str, nonce: str) -> None:
        del command
        self._escape_carry = ""
        self._pending_cr = False
        self._line = ""
        self._line_emitted = False
        self._at_output_start = True
        self._wrapper_expected = True
        self._wrapper_active = False
        self._wrapper_nonce = nonce or ""
        self._wrapper_nonce_seen = False
        self._wrapper_tail_seen = False

    def feed(self, text: str) -> str:
        if not text:
            return ""
        raw = self._escape_carry + text
        clean, self._escape_carry = _strip_terminal_escapes(raw)
        if not clean:
            return ""
        clean = _CTRL_RE.sub("", clean)
        clean = self._normalize_newlines(clean)
        if not clean:
            return ""
        out: List[str] = []
        parts = clean.split("\n")
        for index, segment in enumerate(parts):
            has_newline = index < len(parts) - 1
            if has_newline:
                if self._line_emitted:
                    out.append(segment + "\n")
                    self._line = ""
                    self._line_emitted = False
                    continue
                self._line += segment
                line = self._line
                self._line = ""
                emitted = self._classify_line(line)
                if emitted is not None:
                    out.append(emitted + "\n")
                continue
            if not segment:
                continue
            if self._line_emitted:
                out.append(segment)
                self._line += segment
                continue
            self._line += segment
            if self._should_hold_partial(self._line):
                continue
            out.append(self._line)
            self._line_emitted = True
            self._at_output_start = False
            if self._wrapper_expected and not _could_be_prompt_prefix(self._line):
                self._wrapper_expected = False
        return "".join(out)

    def finish_command(self) -> str:
        out = ""
        if (
            self._line
            and not self._line_emitted
            and not _could_be_prompt_prefix(self._line)
        ):
            out = self._line
        self._escape_carry = ""
        self._pending_cr = False
        self._line = ""
        self._line_emitted = False
        self._at_output_start = True
        self._wrapper_expected = False
        self._wrapper_active = False
        self._wrapper_nonce = ""
        self._wrapper_nonce_seen = False
        self._wrapper_tail_seen = False
        return out

    def _normalize_newlines(self, text: str) -> str:
        text = text.replace("\r\n", "\n")
        if self._pending_cr:
            self._pending_cr = False
            if text.startswith("\n"):
                text = text[1:]
            text = "\n" + text
        if text.endswith("\r"):
            text = text[:-1]
            self._pending_cr = True
        return text.replace("\r", "\n")

    def _should_hold_partial(self, line: str) -> bool:
        if self._wrapper_active:
            return True
        return _could_be_prompt_prefix(line)

    def _classify_line(self, line: str) -> Optional[str]:
        if self._wrapper_active:
            if self._wrapper_nonce and f"{_SENTINEL_PREFIX}{self._wrapper_nonce}" in line:
                self._wrapper_nonce_seen = True
            if "$__cute_rc" in line:
                self._wrapper_tail_seen = True
            if self._wrapper_nonce_seen and self._wrapper_tail_seen:
                self._wrapper_active = False
                self._wrapper_expected = False
            return None
        if not line and self._at_output_start:
            return None
        if self._wrapper_expected and (
            _WRAPPER_START_RE.match(line) or line.strip() == "{"
        ):
            self._wrapper_active = True
            self._wrapper_nonce_seen = False
            self._wrapper_tail_seen = False
            return None
        if _PROMPT_RE.match(line):
            return None
        self._wrapper_expected = False
        self._at_output_start = False
        return line


@dataclass
class PendingCommand:
    command_id: str
    text: str
    submitted_at: float
    started: bool = False


@dataclass
class ShellSession:
    session_id: str
    client_request_id: str
    owner_key: str
    scope_id: str
    backend: str
    sandbox_id: str
    generation: int
    remote_pid: int
    tty: bool
    cwd: str
    workspace_root: Path
    skill_library_root: Optional[Path]
    disabled_skill_names: set[str]
    timeout_sec: int
    created_at: float
    last_used_at: float
    status: str = STATUS_STARTING
    active_command_id: Optional[str] = None
    command_status: Optional[str] = None
    command_text: str = ""
    command_exit_code: Optional[int] = None
    command_transcript_offset: int = 0
    exit_code: Optional[int] = None
    cursor: int = 0
    buffer: bytearray = field(default_factory=bytearray)
    buffer_truncated: bool = False
    transcript: bytearray = field(default_factory=bytearray)
    truncated: bool = False
    timed_out: bool = False
    sync_warning: Optional[str] = None
    handle: Any = None
    reader: Optional[threading.Thread] = None
    lease: Optional[SandboxLease] = None
    lease_held: bool = True
    workspace: Optional["_SessionWorkspace"] = None
    queue: Deque[PendingCommand] = field(default_factory=deque)
    background: bool = False
    completion_written: bool = False
    # completion 门控按 command_id 判定，不再用会话级布尔：
    # background_command_id = 已转后台、终态须靠 completion 通知的命令；
    # sync_consumed_command_id = 终态已被同步响应消费、不再写 completion 的命令；
    # completion_written_command_id = completion 已写过的命令（防重复）。
    background_command_id: Optional[str] = None
    sync_consumed_command_id: Optional[str] = None
    completion_written_command_id: Optional[str] = None
    # completion 已先行发出、工作区 settle 还在后台跑时为 True。
    sync_pending: bool = False
    settle_thread: Optional[threading.Thread] = field(default=None, repr=False)
    settle_done: threading.Event = field(default_factory=threading.Event, repr=False)
    finishing: bool = False
    stop_requested: bool = False
    lock: threading.RLock = field(default_factory=threading.RLock)
    cond: threading.Condition = field(init=False)
    raw_command_output: str = ""
    sentinel_nonce: str = ""
    sentinel_seen: threading.Event = field(default_factory=threading.Event)
    output_filter: _TerminalOutputFilter = field(
        init=False, repr=False
    )
    decoder: Any = None
    timeout_timer: Optional[threading.Timer] = None
    reader_generation: int = 0

    def __post_init__(self) -> None:
        self.cond = threading.Condition(self.lock)
        self.output_filter = _TerminalOutputFilter()
        self.settle_done.set()

    def start_command(self, command_id: str, text: str) -> None:
        # 每条新命令重置 completion 状态：旧实现 completion_written 是会话级
        # 一次性开关，tty 首条命令写过后后续命令永远不再写 completion。
        self.background = False
        self.background_command_id = None
        self.sync_consumed_command_id = None
        self.completion_written = False
        self.completion_written_command_id = None
        self.active_command_id = command_id
        self.command_text = text
        self.command_status = COMMAND_RUNNING
        self.command_exit_code = None
        self.command_transcript_offset = len(self.transcript)
        self.buffer.clear()
        self.buffer_truncated = False
        self.cursor = 0
        self.raw_command_output = ""
        self.sentinel_seen.clear()
        self.last_used_at = time.time()

    def append_output(self, data: bytes) -> None:
        if not data:
            return
        self.buffer.extend(data)
        if len(self.buffer) > _MAX_BUFFER_BYTES:
            # 环形保留头尾：头用于让模型看到命令开场，尾用于看到最新输出。
            # 只留尾部会让 `yes` 洪流把真实错误冲掉，头尾都给才可诊断。
            notice = b"\n...[output truncated]...\n"
            keep = max(0, (_MAX_BUFFER_BYTES - len(notice)) // 2)
            self.buffer = bytearray(
                self.buffer[:keep] + notice + self.buffer[-keep:]
            )
            self.buffer_truncated = True
            # 游标只能前进到尾部窗口起点：已读过的头部内容不再重复下发，
            # 未被读走的尾部仍然可见；buffer_truncated 告诉调用方中间有缺口。
            self.cursor = max(self.cursor, keep + len(notice))
            self.cursor = min(self.cursor, len(self.buffer))
        self.transcript.extend(data)
        if len(self.transcript) > _MAX_TRANSCRIPT_BYTES:
            keep = _MAX_TRANSCRIPT_BYTES // 2
            self.transcript = bytearray(
                self.transcript[:keep]
                + b"\n...[truncated]...\n"
                + self.transcript[-keep:]
            )
            self.truncated = True

    def append_text(self, text: str) -> None:
        cleaned = self.output_filter.feed(text)
        if cleaned:
            self.append_output(cleaned.encode("utf-8", errors="replace"))

    def finish_text(self) -> None:
        cleaned = self.output_filter.finish_command()
        if cleaned:
            self.append_output(cleaned.encode("utf-8", errors="replace"))


class _SessionWorkspace:
    """单会话工作区同步；所有命令级同步串行执行。

    登录用户走共享 Home（远端根 home，阶段 4）：prepare/begin 前
    ensure_watcher + push、settle pull、final push+pull，删除同步
    只同 owner 最后一家真删（owner inflight 计数）；系统技能推
    .cute-system-skills。visitor/无 Home 身份过渡回退旧会话镜像
    （阶段 6 删除）。
    """

    def __init__(
        self,
        lease: SandboxLease,
        session_id: str,
        owner_key: str,
        workspace_root: Path,
        skill_library_root: Optional[Path],
        disabled: set[str],
        command: str,
        manager: Any = None,
    ):
        self.lease = lease
        self.sandbox = lease.sandbox
        self.session_id = session_id
        self.owner_key = owner_key
        self.workspace_root = workspace_root
        self.skill_library_root = skill_library_root
        self.disabled = disabled
        self.manager = manager or get_user_sandbox_manager()
        self.identity = resolve_home_identity(workspace_root, owner_key)
        self.workdir = get_e2b_workdir()
        if self.identity is not None:
            self.remote_root = remote_home_root(self.workdir)
        else:
            self.remote_root = session_remote_root(session_id)
        self.lock = threading.Lock()
        self.sync_result = SyncResult(backend="e2b", state_version=2)
        self.produced_paths: List[Path] = []
        self.mirror: Any = None
        self.store: Any = None
        self.uploaded: Dict[str, Tuple[int, int]] = {}
        self.skill_names: List[str] = []
        self._before: Any = None
        self._owner_entered = False
        self._prepare(command)

    @property
    def is_home(self) -> bool:
        return self.identity is not None

    def _home_mirror(self) -> Any:
        assert self.identity is not None
        if self.store is None:
            self.store = self.identity.open_store()
        self.mirror = self.identity.mirror(
            self.sandbox,
            self.store,
            sandbox_id=self.lease.sandbox_id,
            generation=self.lease.generation,
            session_id=self.session_id,
            workdir=self.workdir,
        )
        return self.mirror

    def _push_skills(self, command: str) -> None:
        if (
            self.skill_library_root is None
            or not self.skill_library_root.is_dir()
        ):
            return
        names = _resolve_skills_to_push(
            command, self.skill_library_root, self.disabled
        )
        for name in names:
            if name not in self.skill_names:
                self.skill_names.append(name)
        if not names:
            return
        if self.identity is not None:
            cleanup_system_skill_links(
                self.sandbox, self.remote_root, names, self.workdir
            )
            _e2b_push_skills_incremental(
                self.sandbox,
                self.skill_library_root,
                self.remote_root,
                self.disabled,
                skill_upload_cache(
                    self.lease.sandbox_id, self.lease.generation
                ),
                only_names=set(names),
                remote_skills_dir=system_skills_remote_dir(self.workdir),
            )
            link_system_skills(
                self.sandbox,
                self.remote_root,
                names,
                home_dir=self.identity.home_dir,
                workdir=self.workdir,
            )
            return
        _e2b_push_skills_incremental(
            self.sandbox,
            self.skill_library_root,
            self.remote_root,
            self.disabled,
            self.uploaded,
            only_names=set(names),
        )
        for skill_name in names:
            skill_dir = self.skill_library_root / skill_name
            if not skill_dir.is_dir():
                continue
            for rel, path in _iter_skill_files(skill_dir):
                record_uploaded(
                    self.workspace_root,
                    f"{SKILLS_DIR}/{skill_name}/{rel.as_posix()}",
                    path,
                    owner_key=self.owner_key,
                    sandbox_id=self.lease.sandbox_id,
                    generation=self.lease.generation,
                )

    def _prepare(self, command: str) -> None:
        if self.identity is not None:
            self.manager.enter_owner(self.owner_key)
            try:
                ensure_watcher(self.sandbox, self.workdir)
                names = []
                if (
                    self.skill_library_root is not None
                    and self.skill_library_root.is_dir()
                ):
                    names = _resolve_skills_to_push(
                        command, self.skill_library_root, self.disabled
                    )
                cleanup_system_skill_links(
                    self.sandbox, self.remote_root, names, self.workdir
                )
                ensure_remote_dirs(
                    self.sandbox,
                    [
                        self.remote_root,
                        self.identity.remote_cwd(self.remote_root),
                    ],
                )
                result = self._home_mirror().push(
                    deletion_sync=(
                        self.manager.owner_inflight(self.owner_key) <= 1
                    ),
                    extra_paths=extract_tmp_references(command),
                )
                self.sync_result.merge(result)
                self._push_skills(command)
            finally:
                self.manager.leave_owner(self.owner_key)
            return
        mkdir_remote(self.sandbox, self.remote_root)
        self.mirror = SessionWorkspaceMirror(
            self.sandbox,
            self.workspace_root,
            self.session_id,
            owner_key=self.owner_key,
            sandbox_id=self.lease.sandbox_id,
            generation=self.lease.generation,
        )
        self.mirror.reconcile(deletion_sync=True)
        self.uploaded = {
            f"{self.remote_root}/{rel}": (fingerprint.size, fingerprint.mtime_ns)
            for rel, fingerprint in self.mirror.local_state().items()
        }
        self._push_skills(command)

    def begin_command(self, command: str = "") -> None:
        if self.identity is not None:
            # 每条命令执行前增量 push（含 tmp 引用）并计入 owner
            # 并发；首条命令 prepare 已推过，这里查水位线无变更。
            self.manager.enter_owner(self.owner_key)
            self._owner_entered = True
            try:
                ensure_watcher(self.sandbox, self.workdir)
                result = self._home_mirror().push(
                    deletion_sync=(
                        self.manager.owner_inflight(self.owner_key) <= 1
                    ),
                    extra_paths=extract_tmp_references(command),
                )
                self.sync_result.merge(result)
                self._push_skills(command)
            except Exception:
                self.manager.leave_owner(self.owner_key)
                self._owner_entered = False
                raise
            return
        if self.mirror is None:
            return
        self._before = self.mirror.snapshot_remote()

    def _leave_owner(self, *, settle: bool = False) -> None:
        if not self._owner_entered:
            return
        self._owner_entered = False
        self.manager.leave_owner(
            self.owner_key,
            on_last=self._settle_final_locked if settle else None,
        )

    def settle_command(self) -> Optional[str]:
        with self.lock:
            try:
                if self.identity is not None:
                    applied = self._home_mirror().pull(
                        deletion_sync=(
                            self.manager.owner_inflight(self.owner_key)
                            <= 1
                        ),
                        produced_paths=self.produced_paths,
                    )
                    self.sync_result.merge(applied)
                    self._sync_skills_back()
                    if applied.conflicts:
                        return (
                            "workspace sync conflicts: "
                            + ", ".join(
                                str(c.get("path") or "")
                                for c in applied.conflicts
                            )
                        )
                    return None
                if self.mirror is not None and self._before is not None:
                    applied = self.mirror.apply_remote_changes(
                        self._before,
                        produced_paths=self.produced_paths,
                        deletion_sync=True,
                    )
                    self.sync_result.merge(applied)
                self._sync_skills_back()
            except Exception as exc:
                logger.warning(
                    "[shell_session] settle failed session={} err={}: {}",
                    self.session_id,
                    type(exc).__name__,
                    exc,
                )
                return f"{type(exc).__name__}: {exc}"
            finally:
                self._before = None
                # 并发延后的删除由最后一家 leave 的 on_last 真删。
                self._leave_owner(settle=True)
            return None

    def _settle_final_locked(self) -> None:
        """owner 最后一家回调：push+pull 真删并关 store。"""
        try:
            result = self._home_mirror().push(deletion_sync=True)
            result.merge(
                self._home_mirror().pull(
                    deletion_sync=True,
                    produced_paths=self.produced_paths,
                )
            )
            self.sync_result.merge(result)
            self._sync_skills_back()
        finally:
            if self.store is not None:
                self.store.close()
                self.store = None

    def settle_final(self) -> Optional[str]:
        with self.lock:
            try:
                if self.identity is not None:
                    if self.manager.owner_inflight(self.owner_key) > 1:
                        # 还有别家在途：延后到最后一家 leave 回调真删。
                        self._leave_owner(settle=True)
                        return None
                    self._leave_owner(settle=False)
                    self._settle_final_locked()
                    return None
                if self.mirror is not None:
                    result = self.mirror.reconcile(deletion_sync=True)
                    self.sync_result.merge(result)
                self._sync_skills_back()
            except Exception as exc:
                logger.warning(
                    "[shell_session] final settle failed session={} err={}: {}",
                    self.session_id,
                    type(exc).__name__,
                    exc,
                )
                return f"{type(exc).__name__}: {exc}"
            return None

    def update_lease(self, lease: SandboxLease) -> None:
        """重连后更新 lease/sandbox，mirror 下次按新身份重建。"""
        self.lease = lease
        self.sandbox = lease.sandbox
        if self.mirror is not None:
            self.mirror.sandbox = lease.sandbox
            if hasattr(self.mirror, "sandbox_id"):
                self.mirror.sandbox_id = lease.sandbox_id
            if hasattr(self.mirror, "generation"):
                self.mirror.generation = lease.generation
            if hasattr(self.mirror, "replica_id"):
                self.mirror.replica_id = (
                    f"e2b:{lease.sandbox_id}:{lease.generation}"
                )

    def _sync_skills_back(self) -> None:
        if self.skill_library_root is None or not self.skill_names:
            return
        if self.identity is not None:
            _e2b_incremental_sync_skills(
                self.sandbox,
                self.remote_root,
                self.skill_library_root,
                skill_upload_cache(
                    self.lease.sandbox_id, self.lease.generation
                ),
                remote_skills_dir=system_skills_remote_dir(self.workdir),
            )
            return
        _e2b_incremental_sync_skills(
            self.sandbox,
            self.remote_root,
            self.skill_library_root,
            self.uploaded,
        )

    def home_env(self) -> Dict[str, str]:
        if self.identity is None:
            return {}
        return {
            "CUTE_HOME_ROOT": self.remote_root,
            "CUTE_SYSTEM_SKILLS_ROOT": system_skills_remote_dir(
                self.workdir
            ),
        }

def _record_from_session(session: ShellSession) -> ShellSessionRecord:
    remote_root = getattr(session.workspace, "remote_root", "") if session.workspace else ""
    if not remote_root:
        try:
            identity = resolve_home_identity(
                session.workspace_root, session.owner_key
            )
        except ValueError:
            identity = None
        remote_root = (
            remote_home_root()
            if identity is not None
            else session_remote_root(session.session_id)
        )
    return ShellSessionRecord(
        session_id=session.session_id,
        client_request_id=session.client_request_id,
        owner_key=session.owner_key,
        scope_id=session.scope_id,
        backend=session.backend,
        sandbox_id=session.sandbox_id,
        generation=session.generation,
        remote_pid=session.remote_pid,
        tty=session.tty,
        cwd=session.cwd,
        remote_root=remote_root,
        workspace_root=str(session.workspace_root),
        skill_library_root=(
            str(session.skill_library_root)
            if session.skill_library_root is not None
            else None
        ),
        disabled_skill_names=sorted(session.disabled_skill_names),
        timeout_sec=session.timeout_sec,
        status=session.status,
        active_command_id=session.active_command_id,
        command_status=session.command_status,
        command_text=session.command_text,
        command_exit_code=session.command_exit_code,
        exit_code=session.exit_code,
        cursor=session.cursor,
        truncated=session.truncated,
        timed_out=session.timed_out,
        sync_warning=session.sync_warning,
        sentinel_nonce=session.sentinel_nonce,
        created_at=session.created_at,
        last_used_at=session.last_used_at,
        background=session.background,
        completion_written=bool(
            session.completion_written
            and session.completion_written_command_id == session.active_command_id
        ),
    )


class ShellSessionRegistry:
    _ACTIVE_LIMIT = 16
    _TERMINAL_TTL_SEC = 600.0

    def __init__(self, ledger: Optional[ShellSessionLedger] = None) -> None:
        self._sessions: Dict[str, ShellSession] = {}
        self._by_client_request: Dict[Tuple[str, str, str], str] = {}
        self._completions: Deque[Dict[str, Any]] = deque(maxlen=1000)
        self._completion_seq = 0
        self._lock = threading.RLock()
        self._ledger = ledger or ShellSessionLedger()
        # 用户停止时 start 还在途、会话尚未创建：先记墓碑，bootstrap 随后
        # 检查到就自清理，不把已停止的命令真正跑起来。
        self._terminate_tombstones: Dict[str, Tuple[str, str, float]] = {}

    def put(self, session: ShellSession) -> None:
        with self._lock:
            self._sessions[session.session_id] = session
            self._by_client_request[
                (session.owner_key, session.scope_id, session.client_request_id)
            ] = session.session_id
        self.save(session)

    def save(self, session: ShellSession) -> None:
        try:
            self._ledger.save(_record_from_session(session))
        except Exception as exc:
            logger.warning(
                "[shell_session] persist failed session={} err={}: {}",
                session.session_id,
                type(exc).__name__,
                exc,
            )

    def record(self, session_id: str) -> Optional[ShellSessionRecord]:
        try:
            return self._ledger.get(session_id)
        except Exception as exc:
            logger.warning(
                "[shell_session] ledger read failed session={} err={}: {}",
                session_id,
                type(exc).__name__,
                exc,
            )
            return None

    def find_record_by_client_request(
        self, owner_key: str, scope_id: str, client_request_id: str
    ) -> Optional[ShellSessionRecord]:
        try:
            return self._ledger.find_by_client_request(
                owner_key, scope_id, client_request_id
            )
        except Exception as exc:
            logger.warning(
                "[shell_session] ledger request lookup failed err={}: {}",
                type(exc).__name__,
                exc,
            )
            return None

    def list_records(
        self, owner_key: str, scope_id: str
    ) -> List[ShellSessionRecord]:
        try:
            return self._ledger.list_for_owner(owner_key, scope_id)
        except Exception as exc:
            logger.warning(
                "[shell_session] ledger list failed err={}: {}",
                type(exc).__name__,
                exc,
            )
            return []

    def list_terminal_records(
        self, owner_key: str, sandbox_id: str
    ) -> List[ShellSessionRecord]:
        try:
            return self._ledger.list_terminal_for_sandbox(owner_key, sandbox_id)
        except Exception as exc:
            logger.warning(
                "[shell_session] ledger terminal list failed err={}: {}",
                type(exc).__name__,
                exc,
            )
            return []

    def mark_orphan_unconfirmed(
        self, session_id: str, evidence: List[Dict[str, Any]]
    ) -> None:
        try:
            self._ledger.mark_orphan_unconfirmed(session_id, evidence)
        except Exception as exc:
            logger.warning(
                "[shell_session] orphan evidence persist failed session={} err={}: {}",
                session_id,
                type(exc).__name__,
                exc,
            )

    def mark_terminate_tombstone(
        self, session_id: str, owner_key: str, scope_id: str
    ) -> None:
        with self._lock:
            self._terminate_tombstones[session_id] = (
                owner_key,
                scope_id,
                time.time() + _TERMINATE_TOMBSTONE_TTL_SEC,
            )

    def is_tombstoned(
        self, session_id: str, owner_key: str, scope_id: str
    ) -> bool:
        with self._lock:
            item = self._terminate_tombstones.get(session_id)
            if item is None:
                return False
            if item[2] < time.time():
                self._terminate_tombstones.pop(session_id, None)
                return False
            return item[0] == owner_key and item[1] == scope_id

    def sessions_snapshot(self) -> List[ShellSession]:
        with self._lock:
            return list(self._sessions.values())

    def get(self, session_id: str) -> Optional[ShellSession]:
        with self._lock:
            return self._sessions.get(session_id)

    def find_by_client_request(
        self, owner_key: str, scope_id: str, client_request_id: str
    ) -> Optional[ShellSession]:
        with self._lock:
            sid = self._by_client_request.get(
                (owner_key, scope_id, client_request_id)
            )
            return self._sessions.get(sid) if sid else None

    def list(self, owner_key: str, scope_id: str) -> List[ShellSession]:
        with self._lock:
            self._gc_locked()
            return [
                s
                for s in self._sessions.values()
                if s.owner_key == owner_key and s.scope_id == scope_id
            ]

    def _gc_locked(self) -> None:
        now = time.time()
        expired = [
            sid
            for sid, session in self._sessions.items()
            if session.status
            in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}
            and now - session.last_used_at > self._TERMINAL_TTL_SEC
        ]
        for sid in expired:
            session = self._sessions.pop(sid, None)
            if session is None:
                continue
            key = (
                session.owner_key,
                session.scope_id,
                session.client_request_id,
            )
            if self._by_client_request.get(key) == sid:
                self._by_client_request.pop(key, None)

    def active_count(self, owner_key: str) -> int:
        with self._lock:
            self._gc_locked()
            return sum(
                1
                for s in self._sessions.values()
                if s.owner_key == owner_key
                and s.status
                not in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}
            )

    def completion(
        self,
        session: ShellSession,
        exit_code: Optional[int],
        *,
        kind: str,
        command_id: Optional[str] = None,
        output: Optional[str] = None,
        sync_pending: bool = False,
        background: Optional[bool] = None,
        status: Optional[str] = None,
        command_status: Optional[str] = None,
    ) -> None:
        if output is None:
            if kind == "command":
                output = bytes(
                    session.transcript[session.command_transcript_offset:]
                ).decode("utf-8", errors="replace")
            else:
                output = bytes(session.transcript[-256 * 1024:]).decode(
                    "utf-8", errors="replace"
                )
        completed_at = time.time()
        item = {
            "seq": 0,
            "sessionId": session.session_id,
            "commandId": command_id or session.active_command_id,
            "ownerKey": session.owner_key,
            "scopeId": session.scope_id,
            "status": status or session.status,
            "exitCode": exit_code,
            "output": output,
            "syncWarning": session.sync_warning,
            "completedAt": completed_at,
            "background": session.background if background is None else background,
            "completionKind": kind,
            "commandStatus": command_status or session.command_status,
            "syncPending": bool(sync_pending),
        }
        try:
            item["seq"] = self._ledger.append_completion(
                session_id=session.session_id,
                command_id=item["commandId"],
                owner_key=session.owner_key,
                scope_id=session.scope_id,
                status=status or session.status,
                exit_code=exit_code,
                output=output,
                sync_warning=session.sync_warning,
                completed_at=completed_at,
                background=session.background if background is None else background,
                completion_kind=kind,
                sync_pending=sync_pending,
            )
        except Exception as exc:
            logger.warning(
                "[shell_session] completion persist failed session={} err={}: {}",
                session.session_id,
                type(exc).__name__,
                exc,
            )
        with self._lock:
            if not item["seq"]:
                self._completion_seq += 1
                item["seq"] = self._completion_seq
            self._completions.append(item)
        outbox = get_shell_completion_outbox()
        outbox.bind(self._ledger)
        outbox.notify(int(item["seq"]))

    def completions(self, since: int = 0) -> List[Dict[str, Any]]:
        try:
            return self._ledger.completions(since)
        except Exception as exc:
            logger.warning(
                "[shell_session] completion read failed err={}: {}",
                type(exc).__name__,
                exc,
            )
        with self._lock:
            return [item for item in self._completions if item["seq"] > since]

    def pending_completions(self, limit: int = 100) -> List[Dict[str, Any]]:
        try:
            rows = self._ledger.pending_completions(limit=limit)
        except Exception as exc:
            logger.warning(
                "[shell_session] pending completion read failed err={}: {}",
                type(exc).__name__,
                exc,
            )
            return []
        return [
            {"seq": int(row["seq"]), "envelope": build_envelope(row)}
            for row in rows
        ]

    def ack_completion(self, seq: int) -> bool:
        row = self._ledger.get_completion(seq)
        if row is None:
            return False
        self._ledger.mark_completion_delivered(seq)
        return True

    def requeue_completion(self, seq: int) -> bool:
        requeued = self._ledger.requeue_completion(seq)
        if requeued:
            outbox = get_shell_completion_outbox()
            outbox.bind(self._ledger)
            outbox.notify(seq)
        return requeued

    def completion_stats(self) -> Dict[str, Any]:
        return self._ledger.completion_stats()


_registry = ShellSessionRegistry()
get_shell_completion_outbox().bind(_registry._ledger)
if _registry._ledger.pending_completions(limit=1):
    get_shell_completion_outbox().notify()


def get_shell_session_registry() -> ShellSessionRegistry:
    return _registry


class ShellSessionService:
    def __init__(self, registry: Optional[ShellSessionRegistry] = None):
        self.registry = registry or get_shell_session_registry()
        self.manager = get_user_sandbox_manager()

    # ── start ──────────────────────────────────────────────────────────
    def start(self, body: ShellStartRequest) -> ShellSessionResponse:
        existing = self.registry.find_by_client_request(
            body.owner_key, body.scope_id, body.client_request_id
        )
        if existing is not None:
            response = self._response(existing, wait_ms=body.yield_time_ms)
            self._persist(existing)
            return response
        record = self.registry.find_record_by_client_request(
            body.owner_key, body.scope_id, body.client_request_id
        )
        if record is not None:
            restored = self._run_with_bootstrap_deadline(
                lambda: self._restore_session(record),
                body,
                tracker=_BootstrapStages(
                    session_id=record.session_id,
                    client_request_id=body.client_request_id,
                    attempt=1,
                    initial_stage="restore",
                ),
            )
            response = self._response(restored, wait_ms=body.yield_time_ms)
            self._persist(restored)
            return response
        if self.registry.active_count(body.owner_key) >= self.registry._ACTIVE_LIMIT:
            raise ShellSessionError(
                "active shell session limit reached",
                error_code="SHELL_SESSION_LIMIT",
                status_code=429,
            )

        session_id = (
            require_valid_session_id(body.session_id)
            if body.session_id
            else "sh_" + uuid.uuid4().hex
        )
        if self.registry.is_tombstoned(session_id, body.owner_key, body.scope_id):
            raise ShellSessionError(
                "shell session was terminated before it started",
                error_code="SHELL_SESSION_TERMINATED",
                status_code=409,
            )
        clash = self.registry.get(session_id)
        if clash is not None and clash.client_request_id != body.client_request_id:
            raise ShellSessionError(
                "shell session id already exists",
                error_code="SHELL_SESSION_EXISTS",
                status_code=409,
            )

        workspace_root = Path(body.workspace_root).expanduser().resolve()
        workspace_root.mkdir(parents=True, exist_ok=True)
        lib_root = (
            Path(body.skill_library_root).expanduser().resolve()
            if body.skill_library_root and body.skill_library_root.strip()
            else None
        )
        session = self._bootstrap_with_retry(
            body, session_id, workspace_root, lib_root
        )
        if self.registry.is_tombstoned(session_id, body.owner_key, body.scope_id):
            self._kill_quietly(session)
            self._release(session)
            raise ShellSessionError(
                "shell session was terminated before it started",
                error_code="SHELL_SESSION_TERMINATED",
                status_code=409,
            )
        self.registry.put(session)
        self._start_reader(session)
        self._start_timeout_timer(session)
        self._wait_for_start(session, body.yield_time_ms)
        if self._command_finished(session):
            self._await_settle_short(session)
        claim = None
        with session.cond:
            if self._command_finished(session):
                self._mark_sync_consumed_locked(session)
            else:
                # yield 到期未结束：转后台，终态靠 completion 通知。
                # 命令已 done 但还在 settle（tty syncing）时同样转后台并
                # 立即写 completion，不等 settle。
                self._mark_background_locked(session)
                claim = self._claim_completion_locked(session)
            response = self._response(
                session, wait_ms=0, max_output_tokens=body.max_output_tokens
            )
        if claim is not None:
            self._emit_completion(session, claim)
        self._persist(session)
        return response

    def _bootstrap_timeout_error(
        self, tracker: _BootstrapStages, snapshot: Dict[str, Any], note: str = ""
    ) -> ShellSessionError:
        message = (
            "shell session bootstrap timed out after "
            f"{_START_BOOTSTRAP_DEADLINE_SEC:.0f}s at stage={snapshot['stage']} "
            f"(stage_elapsed={snapshot['stage_elapsed_sec']:.1f}s "
            f"total_elapsed={snapshot['total_elapsed_sec']:.1f}s "
            f"attempt={tracker.attempt}/{_BOOTSTRAP_MAX_ATTEMPTS} "
            f"completed=[{tracker.summary()}])"
        )
        if note:
            message += f"; {note}"
        return ShellSessionError(
            message,
            error_code="SHELL_START_TIMEOUT",
            status_code=504,
            stage=str(snapshot["stage"]),
            attempt=tracker.attempt,
        )

    def _bootstrap_with_retry(
        self, body, session_id, workspace_root, lib_root
    ) -> ShellSession:
        """bootstrap 超时自动重试一次（同 session_id/client_request_id）。

        重试前必须等旧 worker 线程退出：它在阶段边界 check_abandoned
        自清理（kill 进程 + manager.release 释放 owner 锁/in_flight），
        确认退出才不会与重试竞态双跑。旧 worker 若在清理等待内其实
        已成功建好会话，直接采用其结果，不再重跑。清理等待超时则
        不重试，返回带阶段名的结构化 504。
        """
        for attempt in range(1, _BOOTSTRAP_MAX_ATTEMPTS + 1):
            tracker = _BootstrapStages(
                session_id=session_id,
                client_request_id=body.client_request_id,
                attempt=attempt,
            )
            try:
                return self._run_with_bootstrap_deadline(
                    lambda abandoned, deadline, tracker=tracker: (
                        self._bootstrap_new_session(
                            body,
                            session_id,
                            workspace_root,
                            lib_root,
                            abandoned,
                            deadline,
                            tracker,
                        )
                    ),
                    body,
                    cancellable=True,
                    tracker=tracker,
                )
            except _BootstrapTimeout as timeout:
                if attempt >= _BOOTSTRAP_MAX_ATTEMPTS:
                    raise self._bootstrap_timeout_error(
                        tracker, timeout.snapshot
                    ) from None
                logger.warning(
                    "[shell_session] bootstrap attempt timed out session={} "
                    "client_request={} attempt={} stage={} "
                    "stage_elapsed_ms={} total_ms={} completed=[{}]; "
                    "waiting up to {:.0f}s for old worker cleanup before retry",
                    session_id,
                    body.client_request_id,
                    attempt,
                    timeout.snapshot["stage"],
                    int(timeout.snapshot["stage_elapsed_sec"] * 1000),
                    int(timeout.snapshot["total_elapsed_sec"] * 1000),
                    tracker.summary(),
                    _BOOTSTRAP_CLEANUP_WAIT_SEC,
                )
                timeout.worker.join(timeout=_BOOTSTRAP_CLEANUP_WAIT_SEC)
                if timeout.worker.is_alive():
                    logger.warning(
                        "[shell_session] bootstrap retry skipped session={} "
                        "attempt={}: old worker still running after {:.0f}s "
                        "cleanup wait, stage={}",
                        session_id,
                        attempt,
                        _BOOTSTRAP_CLEANUP_WAIT_SEC,
                        tracker.snapshot()["stage"],
                    )
                    raise self._bootstrap_timeout_error(
                        tracker,
                        tracker.snapshot(),
                        note=(
                            "retry skipped: previous bootstrap worker still "
                            f"running after {_BOOTSTRAP_CLEANUP_WAIT_SEC:.0f}s "
                            "cleanup wait"
                        ),
                    ) from None
                if "value" in timeout.holder:
                    # deadline 后、abandoned 检查前其实已建好：采用结果，
                    # 避免重复 acquire/起进程。
                    logger.info(
                        "[shell_session] bootstrap late success adopted "
                        "session={} attempt={} completed=[{}]",
                        session_id,
                        attempt,
                        tracker.summary(),
                    )
                    return timeout.holder["value"]
                worker_error = timeout.holder.get("error")
                if worker_error is not None and not (
                    isinstance(worker_error, ShellSessionError)
                    and worker_error.error_code == "SHELL_START_TIMEOUT"
                ):
                    # 旧 worker 的真实错误（如绑定丢失）优先于超时文案。
                    raise worker_error
                if self.registry.is_tombstoned(
                    session_id, body.owner_key, body.scope_id
                ):
                    # 用户已停止：abandoned 与墓碑同为 SHELL_START_TIMEOUT，
                    # 不能靠重试把已停止的命令复活。
                    raise ShellSessionError(
                        "shell session was terminated before it started",
                        error_code="SHELL_SESSION_TERMINATED",
                        status_code=409,
                    ) from None
                logger.warning(
                    "[shell_session] bootstrap retrying session={} "
                    "client_request={} attempt={}->{} after stage={} timeout; "
                    "old worker exited and released owner lock",
                    session_id,
                    body.client_request_id,
                    attempt,
                    attempt + 1,
                    timeout.snapshot["stage"],
                )
        raise AssertionError("unreachable")  # pragma: no cover

    def _run_with_bootstrap_deadline(
        self, fn, body, *, cancellable=False, tracker=None
    ):
        """bootstrap 串行段（锁/mirror/skills/远程快照）此前无总 deadline，
        任一段挂住 start 就假活到 Java 660s 超时。这里给整段一个总预算：
        超时返回结构化 SHELL_START_TIMEOUT（带卡住的阶段名），worker
        随后在阶段边界自清理。cancellable 路径抛 _BootstrapTimeout，
        由 _bootstrap_with_retry 决定是否重试一次。
        """
        if tracker is None:
            tracker = _BootstrapStages(
                session_id=getattr(body, "session_id", "") or "unknown",
                client_request_id=body.client_request_id,
                attempt=1,
                initial_stage="restore",
            )
        deadline = time.monotonic() + _START_BOOTSTRAP_DEADLINE_SEC
        abandoned = threading.Event()
        holder: Dict[str, Any] = {}

        def run() -> None:
            try:
                holder["value"] = (
                    fn(abandoned, deadline) if cancellable else fn()
                )
            except BaseException as exc:  # noqa: BLE001 - 原样透传给调用方
                holder["error"] = exc

        worker = threading.Thread(
            target=run, name="shell-start-bootstrap", daemon=True
        )
        worker.start()
        worker.join(timeout=max(0.01, deadline - time.monotonic()))
        if worker.is_alive():
            abandoned.set()
            snapshot = tracker.snapshot()
            logger.warning(
                "[shell_session] bootstrap deadline exceeded session={} "
                "attempt={} stage={} stage_elapsed_ms={} total_ms={} "
                "completed=[{}]",
                tracker.session_id,
                tracker.attempt,
                snapshot["stage"],
                int(snapshot["stage_elapsed_sec"] * 1000),
                int(snapshot["total_elapsed_sec"] * 1000),
                tracker.summary(),
            )
            if cancellable:
                raise _BootstrapTimeout(worker, holder, tracker, snapshot)
            raise self._bootstrap_timeout_error(tracker, snapshot)
        if "error" in holder:
            raise holder["error"]
        logger.info(
            "[shell_session] bootstrap done session={} attempt={} "
            "total_ms={} stages=[{}]",
            tracker.session_id,
            tracker.attempt,
            int(tracker.snapshot()["total_elapsed_sec"] * 1000),
            tracker.summary(),
        )
        return holder["value"]

    def _bootstrap_new_session(
        self, body, session_id, workspace_root, lib_root, abandoned, deadline,
        tracker: _BootstrapStages,
    ) -> ShellSession:
        def check_abandoned(session: Optional[ShellSession] = None) -> None:
            if abandoned.is_set() or self.registry.is_tombstoned(
                session_id, body.owner_key, body.scope_id
            ):
                if session is not None:
                    self._kill_quietly(session)
                    self._release(session)
                snap = tracker.snapshot()
                raise ShellSessionError(
                    "shell session bootstrap abandoned "
                    "(deadline exceeded or terminated while starting) "
                    f"at stage={snap['stage']} attempt={tracker.attempt}",
                    error_code="SHELL_START_TIMEOUT",
                    status_code=504,
                    stage=str(snap["stage"]),
                    attempt=tracker.attempt,
                )

        # 上一条命令的异步 settle 还没把文件同步回本地时，新会话的 mirror
        # reconcile 会与它竞态；先短等，超时带 syncPending 继续而不是挂死。
        with tracker.stage("settle"):
            self._wait_pending_settles(body.owner_key, body.scope_id, deadline)
            check_abandoned()
        with tracker.stage("acquire"):
            lease = self.manager.acquire(
                body.owner_key,
                timeout_sec=max(1, body.timeout_sec),
                ensure_desktop=False,
                wait_timeout_sec=max(0.0, deadline - time.monotonic()),
            )
        session = ShellSession(
            session_id=session_id,
            client_request_id=body.client_request_id,
            owner_key=body.owner_key,
            scope_id=body.scope_id,
            backend="e2b-pty" if body.tty else "e2b-pipe",
            sandbox_id=lease.sandbox_id,
            generation=lease.generation,
            remote_pid=-1,
            tty=body.tty,
            cwd=body.cwd or ".",
            workspace_root=workspace_root,
            skill_library_root=lib_root,
            disabled_skill_names={
                n.strip() for n in body.disabled_skill_names if n and n.strip()
            },
            timeout_sec=max(1, body.timeout_sec),
            created_at=time.time(),
            last_used_at=time.time(),
            lease=lease,
            decoder=codecs.getincrementaldecoder("utf-8")(errors="replace"),
        )
        try:
            with tracker.stage("sync"):
                check_abandoned(session)
                try:
                    self._reconcile_terminal_orphans(lease, body.owner_key)
                except Exception as exc:
                    logger.warning(
                        "[shell_session] startup orphan reconcile failed owner={} err={}: {}",
                        body.owner_key,
                        type(exc).__name__,
                        exc,
                    )
                check_abandoned(session)
                session.workspace = _SessionWorkspace(
                    lease,
                    session.session_id,
                    body.owner_key,
                    workspace_root,
                    lib_root,
                    session.disabled_skill_names,
                    body.command,
                    manager=self.manager,
                )
                check_abandoned(session)
            with tracker.stage("start"):
                remote_root = (
                    getattr(session.workspace, "remote_root", "")
                    or session_remote_root(session.session_id)
                )
                if body.tty:
                    self._start_pty(session, body, remote_root)
                else:
                    self._start_pipe(session, body, remote_root)
                check_abandoned(session)
        except ShellSessionError as exc:
            # check_abandoned 已自清理；其余结构化错误（如 cwd 越界）也要
            # kill + release，不能把 lease 漏掉。
            if exc.error_code != "SHELL_START_TIMEOUT":
                self._kill_quietly(session)
                self.manager.release(body.owner_key)
            raise
        except Exception:
            self._kill_quietly(session)
            self.manager.release(body.owner_key)
            raise
        return session

    def _wait_pending_settles(
        self, owner_key: str, scope_id: str, deadline: float
    ) -> None:
        wait_until = min(
            deadline, time.monotonic() + _PENDING_SETTLE_WAIT_SEC
        )
        for other in self.registry.sessions_snapshot():
            if other.owner_key != owner_key or other.scope_id != scope_id:
                continue
            thread = other.settle_thread
            if not other.sync_pending or thread is None:
                continue
            remaining = wait_until - time.monotonic()
            if remaining <= 0:
                break
            thread.join(timeout=remaining)
            if other.sync_pending:
                logger.warning(
                    "[shell_session] pending settle still running session={}; "
                    "continuing with syncPending",
                    other.session_id,
                )


    # ── completion 门控 / settle 解耦 ──────────────────────────────────
    @staticmethod
    def _mark_background_locked(session: ShellSession) -> None:
        if session.active_command_id:
            session.background = True
            session.background_command_id = session.active_command_id

    @staticmethod
    def _mark_sync_consumed_locked(session: ShellSession) -> None:
        if session.active_command_id:
            session.sync_consumed_command_id = session.active_command_id
            if session.background_command_id == session.active_command_id:
                session.background = False
                session.background_command_id = None

    def _claim_completion_locked(
        self, session: ShellSession
    ) -> Optional[Dict[str, Any]]:
        """按 command_id 判定是否该写 completion；调用方须持有 session.cond。

        只给「已转后台、未被同步响应消费、未写过」且命令已结束（done 或
        会话终态）的命令写。输出在此刻快照，避免下一条命令改掉
        transcript offset 后 completion 串话。
        """
        command_id = session.active_command_id
        if not command_id:
            return None
        if session.background_command_id != command_id:
            return None
        if session.sync_consumed_command_id == command_id:
            return None
        if session.completion_written_command_id == command_id:
            return None
        terminal = session.status in {
            STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST
        }
        command_done = session.command_status == COMMAND_DONE
        if not terminal and not command_done:
            return None
        if not terminal and not session.tty:
            # pipe 会话命令 done 即将终态，等 _finish_session 写 session 级
            # completion，不要抢先写 command 级把任务提前结算。
            return None
        session.completion_written = True
        session.completion_written_command_id = command_id
        if terminal:
            output = bytes(session.transcript[-256 * 1024:]).decode(
                "utf-8", errors="replace"
            )
            return {
                "kind": "session",
                "command_id": command_id,
                "exit_code": session.exit_code,
                "output": output,
                "status": session.status,
                "command_status": session.command_status,
                "sync_pending": session.sync_pending,
            }
        output = bytes(
            session.transcript[session.command_transcript_offset:]
        ).decode("utf-8", errors="replace")
        return {
            "kind": "command",
            "command_id": command_id,
            "exit_code": session.command_exit_code,
            "output": output,
            # 命令级 completion 的 status 语义是命令结束后的会话状态 idle，
            # 即使此刻还在 settle（syncing）也如此，Java 侧按 idle/done 结算。
            "status": STATUS_IDLE,
            "command_status": session.command_status,
            "sync_pending": session.sync_pending,
        }

    def _emit_completion(
        self, session: ShellSession, claim: Dict[str, Any]
    ) -> None:
        self.registry.completion(
            session,
            claim["exit_code"],
            kind=claim["kind"],
            command_id=claim["command_id"],
            output=claim["output"],
            sync_pending=claim["sync_pending"],
            # claim 只发生在后台命令上；emit 时同步 poll 可能已把
            # session.background 清掉，payload 必须用 claim 时刻的事实。
            background=True,
            status=claim["status"],
            command_status=claim["command_status"],
        )

    def _spawn_settle(self, session: ShellSession, kind: str) -> bool:
        """settle 异步化：completion 先行，文件同步在后台跑并标 syncPending。

        kind=command：settle 完回 idle 并处理排队命令；
        kind=final：settle 完释放 lease。
        """
        if session.workspace is None:
            session.sync_pending = False
            session.settle_done.set()
            return False
        session.sync_pending = True
        session.settle_done.clear()
        thread = threading.Thread(
            target=self._run_settle,
            args=(session, kind),
            name=f"shell-settle-{session.session_id[-8:]}",
            daemon=True,
        )
        session.settle_thread = thread
        thread.start()
        return True

    def _run_settle(self, session: ShellSession, kind: str) -> None:
        warning = None
        try:
            if kind == "command":
                warning = session.workspace.settle_command()
            else:
                warning = session.workspace.settle_final()
        except Exception as exc:  # settle_* 内部已兜底，这里防线程静默死
            warning = f"{type(exc).__name__}: {exc}"
        process_queue = False
        release = False
        with session.cond:
            session.sync_pending = False
            if warning:
                session.sync_warning = warning
            if kind == "command" and session.status == STATUS_SYNCING:
                session.status = STATUS_IDLE
                if session.queue and not session.stop_requested:
                    # 排队命令马上要跑，lease 继续持有，不先 release 再抢跑。
                    process_queue = True
                else:
                    release = True
            elif kind == "final":
                release = True
        self._persist(session)
        if release:
            self._release(session)
        with session.cond:
            session.cond.notify_all()
        session.settle_done.set()
        if process_queue:
            try:
                self._process_queue(session)
            except Exception as exc:
                logger.warning(
                    "[shell_session] queued command start failed session={} err={}: {}",
                    session.session_id,
                    type(exc).__name__,
                    exc,
                )

    @staticmethod
    def _await_settle_short(session: ShellSession) -> None:
        if session.sync_pending:
            session.settle_done.wait(timeout=_SETTLE_SYNC_WAIT_SEC)

    def _persist(self, session: ShellSession) -> None:
        self.registry.save(session)

    def _start_timeout_timer(self, session: ShellSession) -> None:
        if session.timeout_timer is not None:
            return
        remaining = session.created_at + session.timeout_sec - time.time()
        session.timeout_timer = threading.Timer(
            max(0.05, remaining), self._timeout_session, args=(session,)
        )
        session.timeout_timer.daemon = True
        session.timeout_timer.start()

    def _build_session_from_record(
        self, record: ShellSessionRecord
    ) -> ShellSession:
        workspace_root = Path(record.workspace_root).expanduser().resolve()
        lib_root = (
            Path(record.skill_library_root).expanduser().resolve()
            if record.skill_library_root
            else None
        )
        return ShellSession(
            session_id=record.session_id,
            client_request_id=record.client_request_id,
            owner_key=record.owner_key,
            scope_id=record.scope_id,
            backend=record.backend,
            sandbox_id=record.sandbox_id,
            generation=record.generation,
            remote_pid=record.remote_pid,
            tty=record.tty,
            cwd=record.cwd,
            workspace_root=workspace_root,
            skill_library_root=lib_root,
            disabled_skill_names=set(record.disabled_skill_names),
            timeout_sec=record.timeout_sec,
            created_at=record.created_at,
            last_used_at=time.time(),
            status=record.status,
            active_command_id=record.active_command_id,
            command_status=record.command_status,
            command_text=record.command_text,
            command_exit_code=record.command_exit_code,
            exit_code=record.exit_code,
            cursor=0,
            truncated=record.truncated,
            timed_out=record.timed_out,
            sync_warning=record.sync_warning,
            sentinel_nonce=record.sentinel_nonce,
            decoder=codecs.getincrementaldecoder("utf-8")(errors="replace"),
            lease_held=False,
            background=record.background,
            completion_written=record.completion_written,
            background_command_id=(
                record.active_command_id if record.background else None
            ),
            completion_written_command_id=(
                record.active_command_id if record.completion_written else None
            ),
        )

    def _restore_session(self, record: ShellSessionRecord) -> ShellSession:
        session = self._build_session_from_record(record)
        if session.status in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}:
            self.registry.put(session)
            return session
        acquired: Optional[SandboxLease] = None
        try:
            acquired = self.manager.acquire(
                session.owner_key,
                timeout_sec=max(1, session.timeout_sec),
                ensure_desktop=False,
            )
            if (
                acquired.sandbox_id != session.sandbox_id
                or acquired.generation != session.generation
            ):
                raise RuntimeError(
                    "sandbox binding changed while shell session was offline"
                )
            if session.tty and session.status == STATUS_IDLE:
                self.manager.release(session.owner_key)
                acquired = None
                session.lease_held = False
                session.sync_warning = (
                    "restored after restart; earlier in-memory output is unavailable"
                )
                self.registry.put(session)
                self._start_timeout_timer(session)
                return session
            if session.tty:
                pty = getattr(acquired.sandbox, "pty", None)
                connect = getattr(pty, "connect", None)
                if not callable(connect):
                    raise RuntimeError("E2B pty.connect is unavailable")
                try:
                    handle = connect(session.remote_pid, timeout=0)
                except TypeError:
                    handle = connect(session.remote_pid)
            else:
                commands = getattr(acquired.sandbox, "commands", None)
                connect = getattr(commands, "connect", None)
                if not callable(connect):
                    raise RuntimeError("E2B commands.connect is unavailable")
                try:
                    handle = connect(
                        session.remote_pid, timeout=0, retain_output=False
                    )
                except TypeError:
                    try:
                        handle = connect(session.remote_pid, timeout=0)
                    except TypeError:
                        handle = connect(session.remote_pid)
            session.lease = acquired
            session.lease_held = True
            session.handle = handle
            acquired = None
            session.workspace = _SessionWorkspace(
                session.lease,
                session.session_id,
                session.owner_key,
                session.workspace_root,
                session.skill_library_root,
                session.disabled_skill_names,
                session.command_text or "bash",
                manager=self.manager,
            )
            if session.tty:
                if session.status == STATUS_SYNCING:
                    session.status = STATUS_IDLE
                    session.command_status = COMMAND_DONE
                else:
                    session.status = STATUS_RUNNING_COMMAND
            else:
                session.status = (
                    STATUS_EXITING
                    if session.status == STATUS_EXITING
                    else STATUS_RUNNING_COMMAND
                )
                session.command_status = COMMAND_RUNNING
            session.sync_warning = (
                "restored after restart; earlier in-memory output is unavailable"
            )
            self.registry.put(session)
            self._start_reader(session)
            self._start_timeout_timer(session)
            return session
        except Exception as exc:
            if acquired is not None:
                try:
                    self._reconcile_records(acquired.sandbox, [record])
                except Exception:
                    pass
                try:
                    self.manager.release(session.owner_key)
                except Exception:
                    pass
            elif session.lease_held:
                self._release(session)
            session.status = STATUS_LOST
            session.lease_held = False
            session.sync_warning = f"shell session restore failed: {exc}"
            self.registry.put(session)
            raise ShellSessionError(
                session.sync_warning,
                error_code="SHELL_SESSION_LOST",
                status_code=410,
            ) from exc

    def _require_owned_session(
        self, session_id: str, owner_key: str, scope_id: str
    ) -> ShellSession:
        require_valid_session_id(session_id)
        session = self.registry.get(session_id)
        if session is None:
            record = self.registry.record(session_id)
            if record is None:
                raise ShellSessionError(
                    "shell session not found",
                    error_code="SHELL_SESSION_NOT_FOUND",
                    status_code=404,
                )
            if record.owner_key != owner_key or record.scope_id != scope_id:
                raise ShellSessionError(
                    "shell session is not owned by this caller",
                    error_code="SHELL_SESSION_NOT_OWNED",
                    status_code=403,
                )
            return self._restore_session(record)
        if session.owner_key != owner_key or session.scope_id != scope_id:
            raise ShellSessionError(
                "shell session is not owned by this caller",
                error_code="SHELL_SESSION_NOT_OWNED",
                status_code=403,
            )
        return session

    def _reconcile_records(
        self, sandbox: Any, records: List[ShellSessionRecord]
    ) -> None:
        if not records:
            return
        results = reconcile_orphan_sessions(sandbox, records)
        for item in results:
            if item.get("status") != "orphan_unconfirmed":
                continue
            session_id = str(item.get("session_id") or "")
            evidence = list(item.get("evidence") or [])
            self.registry.mark_orphan_unconfirmed(session_id, evidence)
            logger.warning(
                "[shell_session] orphan_unconfirmed session={} pids={}",
                session_id,
                [entry.get("pid") for entry in evidence],
            )

    def _reconcile_terminal_orphans(
        self, lease: SandboxLease, owner_key: str
    ) -> None:
        records = self.registry.list_terminal_records(
            owner_key, lease.sandbox_id
        )
        self._reconcile_records(lease.sandbox, records)

    def _wait_for_start(self, session: ShellSession, yield_ms: int) -> None:
        deadline = time.monotonic() + max(0.25, yield_ms / 1000.0)
        with session.cond:
            while time.monotonic() < deadline:
                if self._command_finished(session):
                    break
                session.cond.wait(min(0.25, max(0.01, deadline - time.monotonic())))

    @staticmethod
    def _command_finished(session: ShellSession) -> bool:
        if session.status in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}:
            return True
        if session.tty:
            return session.status == STATUS_IDLE and (
                session.command_status != COMMAND_QUEUED
            )
        return False

    def _start_pipe(
        self, session: ShellSession, body: ShellStartRequest, remote_root: str
    ) -> None:
        session.start_command(
            "cmd_" + uuid.uuid4().hex, body.command
        )
        if session.workspace is not None:
            session.workspace.begin_command(body.command)
        cwd = _resolve_remote_cwd(session, body.cwd, remote_root)
        handle = session.lease.sandbox.commands.run(
            body.command,
            background=True,
            stdin=True,
            cwd=cwd,
            envs={
                "DISPLAY": ":0",
                **(
                    session.workspace.home_env()
                    if session.workspace is not None
                    and hasattr(session.workspace, "home_env")
                    else {}
                ),
                **shell_process_env(
                    session.owner_key,
                    session.scope_id,
                    session.session_id,
                    session.created_at,
                ),
            },
            timeout=0,
            retain_output=False,
        )
        session.handle = handle
        session.remote_pid = int(handle.pid)
        session.cwd = cwd
        session.status = STATUS_RUNNING_COMMAND

    def _start_pty(
        self, session: ShellSession, body: ShellStartRequest, remote_root: str
    ) -> None:
        from e2b.sandbox.commands.command_handle import PtySize

        cwd = _resolve_remote_cwd(session, body.cwd, remote_root)
        handle = session.lease.sandbox.pty.create(
            PtySize(rows=40, cols=120),
            cwd=cwd,
            envs={
                "DISPLAY": ":0",
                **(
                    session.workspace.home_env()
                    if session.workspace is not None
                    and hasattr(session.workspace, "home_env")
                    else {}
                ),
                **shell_process_env(
                    session.owner_key,
                    session.scope_id,
                    session.session_id,
                    session.created_at,
                ),
            },
            timeout=0,
        )
        session.handle = handle
        session.remote_pid = int(handle.pid)
        session.cwd = cwd
        session.status = STATUS_IDLE
        command = (body.command or "").strip()
        if command and command != "bash":
            self._send_pty_command(session, command)

    # ── input ──────────────────────────────────────────────────────────
    def input(
        self, session_id: str, body: ShellInputRequest
    ) -> ShellSessionResponse:
        session = self._require_owned_session(
            session_id, body.owner_key, body.scope_id
        )
        with session.cond:
            session.last_used_at = time.time()
            if session.status in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}:
                self._mark_sync_consumed_locked(session)
                response = self._response(
                    session,
                    wait_ms=0,
                    cursor=body.cursor,
                    max_output_tokens=body.max_output_tokens,
                )
                self._persist(session)
                return response
            if body.command_id and body.command_id != session.active_command_id:
                if any(item.command_id == body.command_id for item in session.queue):
                    response = self._response(
                        session,
                        wait_ms=0,
                        cursor=body.cursor,
                        max_output_tokens=body.max_output_tokens,
                    )
                    self._persist(session)
                    return response
                raise ShellSessionError(
                    "command is no longer active",
                    error_code="SHELL_COMMAND_NOT_FOUND",
                    status_code=404,
                )

            if session.tty:
                if session.status == STATUS_IDLE and not session.lease_held:
                    self._reacquire_for_input(
                        session, body.chars.rstrip("\r\n")
                    )
                if session.status == STATUS_IDLE and body.chars:
                    self._send_pty_command(session, body.chars.rstrip("\r\n"))
                elif session.status == STATUS_SYNCING and body.chars:
                    pending = PendingCommand(
                        command_id="cmd_" + uuid.uuid4().hex,
                        text=body.chars.rstrip("\r\n"),
                        submitted_at=time.monotonic(),
                    )
                    session.queue.append(pending)
                    session.active_command_id = pending.command_id
                    session.command_status = COMMAND_QUEUED
                    # 排队命令的同步响应只是「已排队」，终态必须靠
                    # completion 通知，先按后台登记。
                    session.background = True
                    session.background_command_id = pending.command_id
                    session.completion_written = False
                    session.completion_written_command_id = None
                    session.sync_consumed_command_id = None
                elif body.chars:
                    self._write_stdin(session, body.chars)
            else:
                if body.chars:
                    self._write_stdin(session, body.chars)

            if session.command_status == COMMAND_QUEUED:
                response = self._response(
                    session,
                    wait_ms=0,
                    cursor=body.cursor,
                    max_output_tokens=body.max_output_tokens,
                )
                self._persist(session)
                return response
            deadline = time.monotonic() + max(0.25, body.yield_time_ms / 1000.0)
            while (
                time.monotonic() < deadline
                and not self._command_finished(session)
            ):
                session.cond.wait(min(0.25, max(0.01, deadline - time.monotonic())))
            claim = None
            finished = self._command_finished(session)
            if finished:
                self._mark_sync_consumed_locked(session)
            else:
                # input yield 到期同样转后台：旧实现只在 start 置 background，
                # tty 首条短命令后 write_stdin 发长命令永远没有 completion。
                self._mark_background_locked(session)
                claim = self._claim_completion_locked(session)
        if finished:
            self._await_settle_short(session)
        if claim is not None:
            self._emit_completion(session, claim)
        response = self._response(
            session,
            wait_ms=0,
            cursor=body.cursor,
            max_output_tokens=body.max_output_tokens,
        )
        self._persist(session)
        return response

    def _write_stdin(self, session: ShellSession, chars: str) -> None:
        data = chars.encode("utf-8")
        try:
            if session.tty:
                session.lease.sandbox.pty.send_stdin(session.remote_pid, data)
            else:
                session.handle.send_stdin(data)
        except Exception as exc:
            if session.status in {STATUS_EXITED, STATUS_TERMINATED}:
                return
            raise ShellSessionError(
                f"stdin write failed: {exc}",
                error_code="SHELL_STDIN_CLOSED",
                status_code=409,
            ) from exc

    def _reacquire_for_input(
        self, session: ShellSession, command_text: str = ""
    ) -> None:
        lease = self.manager.acquire(
            session.owner_key,
            timeout_sec=max(1, session.timeout_sec),
            ensure_desktop=False,
        )
        if (
            lease.sandbox_id != session.sandbox_id
            or lease.generation != session.generation
        ):
            self.manager.release(session.owner_key)
            session.status = STATUS_LOST
            session.sync_warning = "sandbox binding changed while shell was idle"
            session.cond.notify_all()
            self._persist(session)
            raise ShellSessionError(
                session.sync_warning,
                error_code="SHELL_SESSION_LOST",
                status_code=410,
            )
        try:
            handle = lease.sandbox.pty.connect(session.remote_pid, timeout=0)
        except Exception as exc:
            self.manager.release(session.owner_key)
            session.status = STATUS_LOST
            session.sync_warning = f"pty reconnect failed: {exc}"
            session.cond.notify_all()
            self._persist(session)
            raise ShellSessionError(
                session.sync_warning,
                error_code="SHELL_SESSION_LOST",
                status_code=410,
            ) from exc
        session.lease = lease
        session.lease_held = True
        session.handle = handle
        session.decoder = codecs.getincrementaldecoder("utf-8")(errors="replace")
        session.raw_command_output = ""
        try:
            if session.workspace is None:
                session.workspace = _SessionWorkspace(
                    lease,
                    session.session_id,
                    session.owner_key,
                    session.workspace_root,
                    session.skill_library_root,
                    session.disabled_skill_names,
                    command_text or "bash",
                    manager=self.manager,
                )
            elif hasattr(session.workspace, "update_lease"):
                session.workspace.update_lease(lease)
            else:
                session.workspace.lease = lease
        except Exception as exc:
            self._release(session)
            session.status = STATUS_LOST
            session.sync_warning = f"workspace restore failed: {exc}"
            self._persist(session)
            raise ShellSessionError(
                session.sync_warning,
                error_code="SHELL_SESSION_LOST",
                status_code=410,
            ) from exc
        self._persist(session)
        self._start_reader(session)

    def _send_pty_command(
        self,
        session: ShellSession,
        command: str,
        *,
        raw: bool = False,
        command_id: Optional[str] = None,
        background: bool = False,
    ) -> str:
        command_id = command_id or "cmd_" + uuid.uuid4().hex
        if raw:
            # 只写原始输入，不建立新的逻辑命令（running_command 的 stdin 语义）。
            self._write_stdin(session, command)
            return session.active_command_id or command_id
        session.start_command(command_id, command)
        if background:
            # 排队命令提交时已按后台登记，真正开跑时保留该标记，
            # 否则 start_command 的重置会把 completion 门控又关掉。
            session.background = True
            session.background_command_id = command_id
        session.status = STATUS_RUNNING_COMMAND
        session.command_status = COMMAND_RUNNING
        if session.workspace is not None:
            session.workspace.begin_command(command)
        nonce = secrets.token_hex(8)
        session.sentinel_nonce = nonce
        session.output_filter.reset(command, nonce)
        self._persist(session)
        marker = f"{_SENTINEL_PREFIX}{nonce}"
        wrapped = (
            "{ \n"
            + _PTY_STARTUP_COMMAND
            + "\n"
            + command
            + "\n}; __cute_rc=$?; printf '\\036"
            + marker
            + ":%s\\036\\n' \"$__cute_rc\"\n"
        )
        self._write_stdin(session, wrapped)
        return command_id

    # ── terminate / get ────────────────────────────────────────────────
    def terminate(
        self, session_id: str, body: ShellTerminateRequest
    ) -> ShellSessionResponse:
        try:
            session = self._require_owned_session(
                session_id, body.owner_key, body.scope_id
            )
        except ShellSessionError as exc:
            # 用户停止时 start 还在途、会话尚未创建：记墓碑让 bootstrap
            # 自清理，而不是回 404 后命令照样跑起来。仅限 abort 路径，
            # 普通 TaskStop 的 not-found 语义不变。
            if (
                exc.error_code == "SHELL_SESSION_NOT_FOUND"
                and getattr(body, "reason", "") == "user_stop_abort"
            ):
                require_valid_session_id(session_id)
                self.registry.mark_terminate_tombstone(
                    session_id, body.owner_key, body.scope_id
                )
                return ShellSessionResponse(
                    sessionId=session_id,
                    status=STATUS_TERMINATED,
                    commandStatus=COMMAND_DONE,
                    backend="",
                    cwd=".",
                )
            raise
        with session.cond:
            if session.status in {STATUS_EXITED, STATUS_TERMINATED}:
                return self._response(session, wait_ms=0)
            if not session.lease_held:
                self._ensure_lease_for_terminate(session)
            session.stop_requested = True
            session.status = STATUS_EXITING
            self._kill_quietly(session)
            session.cond.notify_all()
        self._finish_session(session, STATUS_TERMINATED)
        response = self._response(session, wait_ms=0)
        self._persist(session)
        return response

    def describe(
        self, session_id: str, owner_key: str, scope_id: str
    ) -> ShellSessionResponse:
        session = self._require_owned_session(session_id, owner_key, scope_id)
        response = self._response(session, wait_ms=0)
        self._persist(session)
        return response

    def list(
        self, owner_key: str, scope_id: str
    ) -> List[ShellSessionResponse]:
        sessions = self.registry.list(owner_key, scope_id)
        known = {session.session_id for session in sessions}
        for record in self.registry.list_records(owner_key, scope_id):
            if record.session_id in known:
                continue
            sessions.append(self._build_session_from_record(record))
        return [self._response(session, wait_ms=0) for session in sessions]

    def _ensure_lease_for_terminate(self, session: ShellSession) -> None:
        lease = self.manager.acquire(
            session.owner_key,
            timeout_sec=max(1, session.timeout_sec),
            ensure_desktop=False,
        )
        if (
            lease.sandbox_id != session.sandbox_id
            or lease.generation != session.generation
        ):
            self.manager.release(session.owner_key)
            session.status = STATUS_LOST
            session.sync_warning = "sandbox binding changed before terminate"
            self._persist(session)
            raise ShellSessionError(
                session.sync_warning,
                error_code="SHELL_SESSION_LOST",
                status_code=410,
            )
        session.lease = lease
        session.lease_held = True

    # ── reader ─────────────────────────────────────────────────────────
    def _start_reader(self, session: ShellSession) -> None:
        with session.cond:
            session.reader_generation += 1
            generation = session.reader_generation
        target = self._read_pty if session.tty else self._read_pipe
        session.reader = threading.Thread(
            target=target,
            args=(session, generation),
            name=f"shell-{session.session_id[-8:]}",
            daemon=True,
        )
        session.reader.start()

    def _read_pipe(self, session: ShellSession, generation: int) -> None:
        try:
            for stdout, stderr, _pty in session.handle:
                with session.cond:
                    if generation != session.reader_generation:
                        return
                    if stdout:
                        session.append_output(stdout.encode("utf-8"))
                    if stderr:
                        session.append_output(stderr.encode("utf-8"))
                    session.cond.notify_all()
            result = getattr(session.handle, "_result", None)
            # 取不到退出码时不能默认 0：进程被外部 kill、handle 异常时
            # 会把失败报成成功，模型据此继续基于假结果推理。
            exit_code = (
                getattr(result, "exit_code", None) if result is not None else None
            )
            if session.stop_requested:
                return
            with session.cond:
                if generation != session.reader_generation:
                    return
                session.exit_code = (
                    int(exit_code) if exit_code is not None else None
                )
                session.status = STATUS_EXITING
                session.command_status = (
                    COMMAND_DONE if exit_code is not None else COMMAND_UNKNOWN
                )
                session.cond.notify_all()
            self._persist(session)
            self._finish_session(session, STATUS_EXITED)
        except Exception as exc:
            if session.stop_requested:
                return
            with session.cond:
                if generation != session.reader_generation:
                    return
            logger.warning(
                "[shell_session] pipe reader failed session={} err={}: {}",
                session.session_id,
                type(exc).__name__,
                exc,
            )
            with session.cond:
                if generation != session.reader_generation:
                    return
                session.status = STATUS_LOST
                session.sync_warning = f"{type(exc).__name__}: {exc}"
                session.cond.notify_all()
            self._persist(session)
            self._release(session)

    def _read_pty(self, session: ShellSession, generation: int) -> None:
        try:
            for _stdout, _stderr, pty in session.handle:
                with session.cond:
                    if generation != session.reader_generation:
                        return
                if not pty:
                    continue
                text = session.decoder.decode(pty)
                self._consume_pty_text(session, text, generation)
            if not session.stop_requested:
                with session.cond:
                    if generation != session.reader_generation:
                        return
                    if session.status == STATUS_IDLE and not session.lease_held:
                        return
                    if session.status not in {
                        STATUS_EXITED,
                        STATUS_TERMINATED,
                        STATUS_LOST,
                    }:
                        session.finish_text()
                        session.status = STATUS_EXITING
                        session.cond.notify_all()
                self._finish_session(session, STATUS_EXITED)
        except Exception as exc:
            if not session.stop_requested:
                with session.cond:
                    if generation != session.reader_generation:
                        return
                    if session.status == STATUS_IDLE and not session.lease_held:
                        return
                logger.warning(
                    "[shell_session] pty reader failed session={} err={}: {}",
                    session.session_id,
                    type(exc).__name__,
                    exc,
                )
                with session.cond:
                    if generation != session.reader_generation:
                        return
                    session.status = STATUS_LOST
                    session.sync_warning = f"{type(exc).__name__}: {exc}"
                    session.cond.notify_all()
                self._persist(session)
                self._release(session)

    def _consume_pty_text(
        self, session: ShellSession, text: str, generation: int
    ) -> None:
        if not text:
            return
        with session.cond:
            if (
                session.stop_requested
                or generation != session.reader_generation
            ):
                return
            session.raw_command_output += text
            marker = f"\x1e{_SENTINEL_PREFIX}{session.sentinel_nonce}:"
            idx = session.raw_command_output.find(marker)
            if idx < 0:
                # 只保留可能属于被切开 marker 的尾部前缀，普通输出立即透出。
                raw = session.raw_command_output
                hold = 0
                max_hold = min(len(raw), len(marker) - 1)
                for size in range(max_hold, 0, -1):
                    if raw.endswith(marker[:size]):
                        hold = size
                        break
                emit = raw[: len(raw) - hold]
                if emit:
                    session.raw_command_output = raw[len(raw) - hold:]
                    session.append_text(emit)
                session.cond.notify_all()
                return

            emit = session.raw_command_output[:idx]
            tail = session.raw_command_output[idx + len(marker):]
            match = re.match(r"(-?\d+)\x1e", tail)
            if match is None:
                if emit:
                    session.raw_command_output = session.raw_command_output[idx:]
                    session.append_text(emit)
                session.cond.notify_all()
                return
            exit_code = int(match.group(1))
            session.raw_command_output = ""
            session.append_text(emit)
            session.finish_text()
            session.command_exit_code = exit_code
            session.command_status = COMMAND_DONE
            session.status = STATUS_SYNCING
            session.sentinel_seen.set()
            session.cond.notify_all()
            self._persist(session)

        # completion 与 settle 解耦：先按 command_id 写 completion
        # （payload 标 syncPending），settle 异步跑；旧实现 settle 挂住
        # completion 就无限延迟。同步等待者仍等 idle（settle 完）才拿到
        # 结果，yield 先到期则转后台并由 yield 到期路径补写 completion。
        claim = None
        with session.cond:
            if (
                generation != session.reader_generation
                or session.stop_requested
                or session.status in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}
            ):
                return
            session.sync_pending = session.workspace is not None
            if session.sync_pending:
                # 必须在 notify 前清掉，否则同步等待者会看到旧的已完成事件
                # 直接返回，settle/release 还没跑完。
                session.settle_done.clear()
            claim = self._claim_completion_locked(session)
            session.cond.notify_all()
            self._persist(session)
        if claim is not None:
            self._emit_completion(session, claim)
        if not self._spawn_settle(session, "command"):
            with session.cond:
                if session.status == STATUS_SYNCING:
                    session.status = STATUS_IDLE
                session.cond.notify_all()
            self._persist(session)
            self._release(session)
            self._process_queue(session)

    def _process_queue(self, session: ShellSession) -> None:
        with session.cond:
            if (
                session.status != STATUS_IDLE
                or not session.queue
                or session.stop_requested
            ):
                return
            pending = session.queue.popleft()
        self._send_pty_command(
            session, pending.text, command_id=pending.command_id, background=True
        )

    # ── finish / response ──────────────────────────────────────────────
    def _finish_session(self, session: ShellSession, final_status: str) -> None:
        claim = None
        with session.cond:
            if (
                session.finishing
                or session.status in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}
            ):
                return
            session.finishing = True
            if session.timeout_timer is not None:
                session.timeout_timer.cancel()
            # 终态先行 + completion 先写，settle 异步：settle 挂住不再
            # 挡住 completion 与同步等待者，payload/响应标 syncPending。
            session.status = final_status
            session.sync_pending = session.workspace is not None
            if session.sync_pending:
                session.settle_done.clear()
            claim = self._claim_completion_locked(session)
            session.cond.notify_all()
        self._persist(session)
        if claim is not None:
            self._emit_completion(session, claim)
        if not self._spawn_settle(session, "final"):
            self._release(session)

    def _timeout_session(self, session: ShellSession) -> None:
        with session.cond:
            if session.status in {STATUS_EXITED, STATUS_TERMINATED, STATUS_LOST}:
                return
            session.timed_out = True
            session.stop_requested = True
            session.status = STATUS_EXITING
            self._kill_quietly(session)
            session.cond.notify_all()
        self._finish_session(session, STATUS_TERMINATED)

    def _release(self, session: ShellSession) -> None:
        if not session.lease_held:
            return
        session.lease_held = False
        try:
            self.manager.release(session.owner_key)
        except Exception as exc:
            logger.debug(
                "[shell_session] release failed session={}: {}",
                session.session_id,
                exc,
            )

    def _kill_quietly(self, session: ShellSession) -> None:
        self._cleanup_process_tree(session)
        if session.handle is not None:
            try:
                session.handle.kill()
                return
            except Exception:
                pass
        if session.lease is None or session.remote_pid <= 0:
            return
        try:
            if session.tty:
                session.lease.sandbox.pty.kill(session.remote_pid)
            else:
                session.lease.sandbox.commands.kill(session.remote_pid)
        except Exception:
            pass

    def _cleanup_process_tree(self, session: ShellSession) -> None:
        sandbox = session.lease.sandbox if session.lease is not None else None
        if sandbox is None or session.remote_pid <= 0:
            return
        try:
            processes, listed = inspect_remote_processes(sandbox)
            record = _record_from_session(session)
            confirmed, unconfirmed = classify_session_processes(
                record, processes, listed
            )
            if unconfirmed:
                self.registry.mark_orphan_unconfirmed(
                    session.session_id, unconfirmed
                )
                evidence_pids = [item.get("pid") for item in unconfirmed]
                warning = f"orphan_unconfirmed pids={evidence_pids}"
                session.sync_warning = (
                    f"{session.sync_warning}; {warning}"
                    if session.sync_warning
                    else warning
                )
            if confirmed:
                cleanup_confirmed_processes(
                    sandbox,
                    confirmed,
                    remote_root=record.remote_root,
                    session_id=session.session_id,
                    owner_key=session.owner_key,
                    scope_id=session.scope_id,
                )
        except Exception as exc:
            logger.debug(
                "[shell_session] process tree cleanup skipped session={} err={}: {}",
                session.session_id,
                type(exc).__name__,
                exc,
            )

    def _response(
        self,
        session: ShellSession,
        *,
        wait_ms: int,
        cursor: Optional[int] = None,
        max_output_tokens: int = 10000,
    ) -> ShellSessionResponse:
        with session.cond:
            if session.status == STATUS_STARTING:
                deadline = time.monotonic() + max(0.25, wait_ms / 1000.0)
                while (
                    session.status == STATUS_STARTING
                    and time.monotonic() < deadline
                ):
                    session.cond.wait(0.05)
            output, new_cursor = _take_output(
                session, cursor, max_output_tokens
            )
            return ShellSessionResponse(
                sessionId=session.session_id,
                commandId=session.active_command_id,
                status=session.status,
                commandStatus=session.command_status,
                output=output,
                cursor=new_cursor,
                exitCode=session.exit_code,
                commandExitCode=session.command_exit_code,
                truncated=session.truncated,
                  bufferTruncated=session.buffer_truncated,
                timedOut=session.timed_out,
                backend=session.backend,
                pty=session.tty,
                cwd=session.cwd,
                syncWarning=session.sync_warning,
                syncPending=session.sync_pending,
            )


def _resolve_remote_cwd(
    session: ShellSession, requested: str, remote_root: str
) -> str:
    """把请求里的 cwd 解析成沙箱内绝对路径。

    `cwd` 此前被存进 session 却从未参与进程启动，模型以为切换了目录，
    实际所有相对路径都落在会话根，后续操作全部错位。这里显式解析：
    相对路径拼到 remote_root 下，结果必须仍在 remote_root 内。
    """
    workspace = getattr(session, "workspace", None)
    if workspace is not None and getattr(workspace, "is_home", False):
        try:
            return resolve_home_cwd(requested, remote_root)
        except ValueError as exc:
            raise ShellSessionError(
                f"cwd 必须位于 Home 内: {requested}",
                error_code="SHELL_CWD_INVALID",
                status_code=400,
            ) from exc
    raw = (requested or "").strip() or "."
    if raw.startswith("/"):
        candidate = posixpath.normpath(raw)
    else:
        candidate = posixpath.normpath(posixpath.join(remote_root, raw))
    root = posixpath.normpath(remote_root)
    if candidate != root and not candidate.startswith(root + "/"):
        raise ShellSessionError(
            f"cwd 必须位于会话工作区内: {requested}",
            error_code="SHELL_CWD_INVALID",
            status_code=400,
        )
    return candidate


def _take_output(
    session: ShellSession, cursor: Optional[int], max_output_tokens: int
) -> Tuple[str, int]:
    start = session.cursor
    if cursor is not None and 0 <= cursor <= len(session.buffer):
        start = cursor
    data = bytes(session.buffer[start:])
    if not data:
        session.cursor = start
        return "", start
    max_bytes = max(256, int(max_output_tokens) * 4)
    truncated = len(data) > max_bytes
    chunk = data[:max_bytes] if truncated else data
    text = chunk.decode("utf-8", errors="replace")
    new_cursor = start + len(chunk)
    session.cursor = new_cursor
    if truncated:
        session.truncated = True
    return text, new_cursor


_service: Optional[ShellSessionService] = None
_service_lock = threading.Lock()


def get_shell_session_service() -> ShellSessionService:
    global _service
    with _service_lock:
        if _service is None:
            _service = ShellSessionService()
        return _service
