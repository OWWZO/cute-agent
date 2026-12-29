# -*- coding: utf-8 -*-
"""用户级 E2B 沙箱生命周期：同 ownerKey 复用，pause 而非 kill。"""

from __future__ import annotations

import sqlite3
import os
import threading
import uuid
from contextlib import contextmanager
from dataclasses import dataclass
from typing import Any, Callable, Dict, Iterator, Optional, Tuple

from loguru import logger

from cute_tool.tool.sandbox_backend_config import (
    build_e2b_create_kwargs,
    connect_e2b_sandbox,
    create_e2b_sandbox,
    get_e2b_full_pause_debounce_sec,
    get_e2b_fs_only_idle_sec,
    get_e2b_sandbox_effective_timeout_seconds,
    get_e2b_sandbox_info,
    get_e2b_sandbox_db_path,
    get_e2b_user_operating_hold_sec,
    ensure_e2b_desktop_chromium_ready,
    pause_e2b_sandbox,
    set_e2b_sandbox_timeout,
)

STATE_MISSING = "MISSING"
STATE_LOST = "LOST"
STATE_CREATING = "CREATING"
STATE_RUNNING = "RUNNING"
STATE_FULL_PAUSING = "FULL_PAUSING"
STATE_FULL_PAUSED = "FULL_PAUSED"
STATE_COMPACTING = "COMPACTING"
STATE_FS_ONLY_PAUSED = "FS_ONLY_PAUSED"
HOLD_MODE_USER_OPERATING = "user_operating"
BINDING_OK = "OK"
BINDING_PRESENT = "PRESENT"
BINDING_MISSING = "MISSING"
BINDING_UNAVAILABLE = "UNAVAILABLE"
_STARTUP_SCAN_DELAY_SEC = 30.0
_LEASE_TTL_SEC = 300.0
_HEARTBEAT_INTERVAL_SEC = 30.0

CreateFn = Callable[..., Any]
ConnectFn = Callable[..., Any]
InfoFn = Callable[[str], Any]
PauseFn = Callable[..., bool]
TimeFn = Callable[[], float]


@dataclass
class SandboxLease:
    owner_key: str
    sandbox: Any
    sandbox_id: str
    generation: int


class SessionBusyError(RuntimeError):
    """同一会话已有命令正在执行。"""

    error_code = "SANDBOX_SESSION_BUSY"
    status_code = 503


class SandboxBindingLostError(RuntimeError):
    """已绑定的沙箱不存在；禁止静默创建新沙箱。"""

    error_code = "SANDBOX_BINDING_LOST"
    status_code = 410

    def __init__(self, owner_key: str, sandbox_id: str, reason: str = ""):
        detail = f"E2B sandbox binding lost for {owner_key}"
        if sandbox_id:
            detail += f" ({sandbox_id})"
        if reason:
            detail += f": {reason}"
        detail += "；系统不会自动重建，请人工恢复该用户的沙箱绑定。"
        super().__init__(detail)
        self.owner_key = owner_key
        self.sandbox_id = sandbox_id


class SandboxBindingUnavailableError(RuntimeError):
    """已绑定的沙箱暂时无法连接；保留绑定，不创建替代沙箱。"""

    error_code = "SANDBOX_BINDING_UNAVAILABLE"
    status_code = 503

    def __init__(self, owner_key: str, sandbox_id: str, reason: str = ""):
        detail = f"E2B sandbox binding unavailable for {owner_key}"
        if sandbox_id:
            detail += f" ({sandbox_id})"
        if reason:
            detail += f": {reason}"
        detail += "；系统不会自动重建，请稍后重试或人工检查。"
        super().__init__(detail)
        self.owner_key = owner_key
        self.sandbox_id = sandbox_id


_manager_guard = threading.Lock()
_manager: Optional["UserSandboxManager"] = None


def get_user_sandbox_manager() -> "UserSandboxManager":
    global _manager
    with _manager_guard:
        if _manager is None:
            _manager = UserSandboxManager()
        return _manager


def reset_user_sandbox_manager(
    manager: Optional["UserSandboxManager"] = None,
) -> None:
    global _manager
    with _manager_guard:
        if _manager is not None:
            _manager.shutdown()
        _manager = manager


class UserSandboxManager:
    def __init__(
        self,
        *,
        db_path: str | None = None,
        create_fn: CreateFn | None = None,
        connect_fn: ConnectFn | None = None,
        info_fn: InfoFn | None = None,
        pause_fn: PauseFn | None = None,
        debounce_sec: float | None = None,
        idle_sec: float | None = None,
        hold_sec: float | None = None,
        time_fn: TimeFn | None = None,
        start_reaper: bool = True,
    ):
        self._db_path = db_path or get_e2b_sandbox_db_path()
        self._create_fn = create_fn
        self._connect_fn = connect_fn
        self._info_fn = info_fn
        self._pause_fn = pause_fn
        self._debounce_sec = (
            get_e2b_full_pause_debounce_sec()
            if debounce_sec is None
            else max(0.05, float(debounce_sec))
        )
        self._idle_sec = (
            get_e2b_fs_only_idle_sec()
            if idle_sec is None
            else max(1.0, float(idle_sec))
        )
        self._hold_sec = (
            get_e2b_user_operating_hold_sec()
            if hold_sec is None
            else max(1.0, float(hold_sec))
        )
        self._time = time_fn or __import__("time").time
        self._db_lock = threading.Lock()
        self._meta_lock = threading.Lock()
        self._owner_locks: Dict[str, threading.RLock] = {}
        self._context_locks: Dict[Tuple[str, str], threading.Lock] = {}
        self._session_inflight: Dict[Tuple[str, str], int] = {}
        # owner 级在途计数（阶段 4）：同 owner 多会话共享 Home，
        # 删除同步只允许最后一家 settle 真删。含 shell 活动
        # （enter_owner/leave_owner）与会话调用（enter/leave_session）。
        self._owner_inflight: Dict[str, int] = {}
        self._owner_settle_locks: Dict[str, threading.RLock] = {}
        self._settle_locks: Dict[Tuple[str, str], threading.Lock] = {}
        self._session_lock = threading.Lock()
        self._live: Dict[str, Any] = {}
        self._pending_pause_at: Dict[str, float] = {}
        self._conn = sqlite3.connect(self._db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._conn.execute("PRAGMA journal_mode=WAL")
        self._init_schema()
        # 租约身份：重启后 instance id 变化，只有已过期或属于已死 instance 的 in_flight
        # 才能被回收，不能再靠“是否早于本进程启动时间”猜测。
        self._instance_id = f"{os.getpid()}-{uuid.uuid4().hex[:12]}"
        self._lease_ttl = _LEASE_TTL_SEC
        # 仅用于没有租约字段的历史行兜底判断。
        self._started_at = self._time()
        self._stop = threading.Event()
        self._reaper: threading.Thread | None = None
        self._startup_scan: threading.Thread | None = None
        self._heartbeat: threading.Thread | None = None
        if start_reaper:
            tick = min(1.0, max(0.05, self._debounce_sec / 2.0))
            self._reaper = threading.Thread(
                target=self._reaper_loop,
                args=(tick,),
                name="e2b-user-sandbox-reaper",
                daemon=True,
            )
            self._reaper.start()
            self._startup_scan = threading.Thread(
                target=self._run_startup_scan,
                name="e2b-user-sandbox-startup-scan",
                daemon=True,
            )
            self._startup_scan.start()
            self._heartbeat = threading.Thread(
                target=self._heartbeat_loop,
                name="e2b-user-sandbox-heartbeat",
                daemon=True,
            )
            self._heartbeat.start()

    def shutdown(self) -> None:
        self._stop.set()
        if self._heartbeat is not None:
            self._heartbeat.join(timeout=2)
            self._heartbeat = None
        if self._reaper is not None:
            self._reaper.join(timeout=2)
            self._reaper = None
        if self._startup_scan is not None:
            self._startup_scan.join(timeout=2)
            self._startup_scan = None
        self._clear_owned_leases()
        with self._db_lock:
            try:
                self._conn.close()
            except Exception:
                pass

    def _heartbeat_loop(self) -> None:
        # 长任务执行期间定期续租；进程被强杀后心跳停止，租约到期即可被回收。
        while not self._stop.wait(_HEARTBEAT_INTERVAL_SEC):
            try:
                self._renew_owned_leases()
            except Exception as exc:
                logger.warning("[user_sandbox] heartbeat failed: {}", exc)

    def _renew_owned_leases(self) -> None:
        expires_at = self._time() + self._lease_ttl
        with self._db_lock:
            self._conn.execute(
                """
                UPDATE e2b_user_sandbox SET lease_expires_at = ?
                WHERE lease_owner = ? AND in_flight > 0
                """,
                (expires_at, self._instance_id),
            )
            self._conn.commit()

    def _clear_owned_leases(self) -> None:
        with self._db_lock:
            try:
                self._conn.execute(
                    """
                    UPDATE e2b_user_sandbox
                    SET lease_owner = NULL, lease_expires_at = NULL
                    WHERE lease_owner = ?
                    """,
                    (self._instance_id,),
                )
                self._conn.commit()
            except sqlite3.Error:
                pass

    def acquire(
        self,
        owner_key: str,
        timeout_sec: int = 120,
        *,
        ensure_desktop: bool = True,
        wait_timeout_sec: Optional[float] = None,
    ) -> SandboxLease:
        owner = _normalize_owner(owner_key)
        lock = self._owner_lock(owner)
        # owner 锁此前无超时：同 owner 另一个调用卡住时 start 无限假活。
        # 调用方给了总 deadline 就把剩余预算传进来，超时结构化失败而不是挂死。
        if wait_timeout_sec is None:
            lock.acquire()
        elif not lock.acquire(timeout=max(0.0, float(wait_timeout_sec))):
            raise SessionBusyError(
                "sandbox owner lock busy; another call for this owner is still running"
            )
        try:
            return self._acquire_locked(owner, timeout_sec, ensure_desktop=ensure_desktop)
        finally:
            lock.release()

    def _acquire_locked(
        self,
        owner: str,
        timeout_sec: int,
        *,
        ensure_desktop: bool,
    ) -> SandboxLease:
        if True:
            # 可取消 3 秒 debounce；禁止改写 hold_until（只有桌面 open 能刷新）
            self._pending_pause_at.pop(owner, None)
            row = self._load(owner)
            sandbox = self._live.get(owner)
            generation = int(row["generation"] or 1) if row else 1
            sandbox_id = str(row["sandbox_id"] or "") if row else ""
            state = str(row["state"] or STATE_MISSING) if row else STATE_MISSING
            floor = int(row["timeout_floor"] or 0) if row else 0
            effective_timeout = get_e2b_sandbox_effective_timeout_seconds(
                float(timeout_sec), floor
            )

            if state == STATE_LOST:
                raise SandboxBindingLostError(
                    owner, sandbox_id, "binding state is LOST"
                )

            if sandbox is None and sandbox_id:
                if state not in {
                    STATE_FULL_PAUSED,
                    STATE_FS_ONLY_PAUSED,
                    STATE_FULL_PAUSING,
                    STATE_COMPACTING,
                    STATE_RUNNING,
                    STATE_CREATING,
                }:
                    raise SandboxBindingLostError(
                        owner, sandbox_id, f"unexpected binding state {state}"
                    )
                sandbox = self._connect_bound(
                    owner, sandbox_id, state, effective_timeout
                )

            if sandbox is None:
                if row is not None and state != STATE_CREATING:
                    raise SandboxBindingLostError(
                        owner,
                        sandbox_id,
                        f"no bound sandbox in state {state}",
                    )
                sandbox = self._create_bound(
                    owner, row, generation, sandbox_id, effective_timeout
                )
                sandbox_id = _sandbox_id(sandbox)
                generation = generation if row else 1

            sandbox = self._renew_timeout(
                owner, sandbox, sandbox_id, effective_timeout
            )

            if ensure_desktop:
                sandbox = self._ensure_desktop_with_reconnect(
                    owner, sandbox, sandbox_id, effective_timeout
                )

            current = self._load(owner)
            in_flight = (int(current["in_flight"]) if current else 0) + 1
            self._live[owner] = sandbox
            self._upsert(
                owner,
                sandbox_id=sandbox_id,
                state=STATE_RUNNING,
                keep_memory=1,
                last_used_at=self._time(),
                in_flight=in_flight,
                generation=generation,
            )
            return SandboxLease(
                owner_key=owner,
                sandbox=sandbox,
                sandbox_id=sandbox_id,
                generation=generation,
            )

    def _connect_bound(
        self,
        owner: str,
        sandbox_id: str,
        state: str,
        timeout_sec: int,
    ) -> Any:
        try:
            sandbox = self._connect(sandbox_id, timeout_sec)
        except Exception as exc:
            status = self.classify_binding_failure(sandbox_id, exc)
            if status == BINDING_MISSING:
                self._mark_lost(owner, sandbox_id, exc)
                raise SandboxBindingLostError(
                    owner, sandbox_id, str(exc)
                ) from exc
            if status != BINDING_PRESENT:
                raise SandboxBindingUnavailableError(
                    owner, sandbox_id, str(exc)
                ) from exc
            logger.warning(
                "[user_sandbox] paused on resume owner={} id={} state={}; "
                "reconnecting the same binding",
                owner,
                sandbox_id,
                state,
            )
            try:
                sandbox = self._connect(sandbox_id, timeout_sec)
            except Exception as retry_exc:
                retry_status = self.classify_binding_failure(
                    sandbox_id, retry_exc
                )
                if retry_status == BINDING_MISSING:
                    self._mark_lost(owner, sandbox_id, retry_exc)
                    raise SandboxBindingLostError(
                        owner, sandbox_id, str(retry_exc)
                    ) from retry_exc
                raise SandboxBindingUnavailableError(
                    owner, sandbox_id, str(retry_exc)
                ) from retry_exc
        logger.debug(
            "[user_sandbox] resume owner={} id={} state={}",
            owner,
            sandbox_id,
            state,
        )
        return sandbox

    def _create_bound(
        self,
        owner: str,
        row: Optional[sqlite3.Row],
        generation: int,
        sandbox_id: str,
        timeout_sec: int,
    ) -> Any:
        self._upsert(
            owner,
            sandbox_id=sandbox_id,
            state=STATE_CREATING,
            keep_memory=1,
            last_used_at=self._time(),
            in_flight=(int(row["in_flight"]) if row else 0),
            generation=generation,
        )
        sandbox = self._create(timeout_sec)
        bound_id = _sandbox_id(sandbox)
        # 沙箱一创建就落绑定，后续 readiness/续期失败才能保留原始 id。
        self._upsert(
            owner,
            sandbox_id=bound_id,
            state=STATE_CREATING,
            keep_memory=1,
            last_used_at=self._time(),
            in_flight=int(row["in_flight"]) if row else 0,
            generation=generation,
        )
        logger.info(
            "[user_sandbox] create owner={} id={} timeout_sec={}",
            owner,
            bound_id,
            int(timeout_sec),
        )
        floor = int(row["timeout_floor"] or 0) if row else 0
        if int(timeout_sec) > floor:
            self._set_timeout_floor(owner, int(timeout_sec))
        return sandbox

    def _renew_timeout(
        self,
        owner: str,
        sandbox: Any,
        sandbox_id: str,
        target: int,
    ) -> Any:
        try:
            set_e2b_sandbox_timeout(sandbox, target)
        except Exception as exc:
            status = self.classify_binding_failure(sandbox_id, exc)
            if status == BINDING_MISSING:
                self._mark_lost(owner, sandbox_id, exc)
                raise SandboxBindingLostError(
                    owner, sandbox_id, str(exc)
                ) from exc
            if status != BINDING_PRESENT:
                raise SandboxBindingUnavailableError(
                    owner, sandbox_id, str(exc)
                ) from exc
            logger.warning(
                "[user_sandbox] stale handle on set_timeout owner={} id={}; "
                "reconnecting the same binding",
                owner,
                sandbox_id,
            )
            self._live.pop(owner, None)
            try:
                sandbox = self._connect(sandbox_id, target)
                set_e2b_sandbox_timeout(sandbox, target)
            except Exception as retry_exc:
                retry_status = self.classify_binding_failure(
                    sandbox_id, retry_exc
                )
                if retry_status == BINDING_MISSING:
                    self._mark_lost(owner, sandbox_id, retry_exc)
                    raise SandboxBindingLostError(
                        owner, sandbox_id, str(retry_exc)
                    ) from retry_exc
                raise SandboxBindingUnavailableError(
                    owner, sandbox_id, str(retry_exc)
                ) from retry_exc
        floor = self._timeout_floor(owner)
        if target > floor:
            self._set_timeout_floor(owner, target)
        return sandbox

    def _ensure_desktop_with_reconnect(
        self,
        owner: str,
        sandbox: Any,
        sandbox_id: str,
        timeout_sec: int,
    ) -> Any:
        try:
            ensure_e2b_desktop_chromium_ready(sandbox)
            return sandbox
        except Exception as exc:
            status = self.classify_binding_failure(sandbox_id, exc)
            if status == BINDING_MISSING:
                self._mark_lost(owner, sandbox_id, exc)
                raise SandboxBindingLostError(
                    owner, sandbox_id, str(exc)
                ) from exc
            if status != BINDING_PRESENT:
                if status == BINDING_UNAVAILABLE:
                    raise SandboxBindingUnavailableError(
                        owner, sandbox_id, str(exc)
                    ) from exc
                raise
            logger.warning(
                "[user_sandbox] paused during desktop readiness owner={} id={}; "
                "reconnecting the same binding",
                owner,
                sandbox_id,
            )
            self._live.pop(owner, None)
            try:
                fresh = self._connect(sandbox_id, timeout_sec)
                set_e2b_sandbox_timeout(fresh, timeout_sec)
                ensure_e2b_desktop_chromium_ready(fresh)
            except Exception as retry_exc:
                retry_status = self.classify_binding_failure(
                    sandbox_id, retry_exc
                )
                if retry_status == BINDING_MISSING:
                    self._mark_lost(owner, sandbox_id, retry_exc)
                    raise SandboxBindingLostError(
                        owner, sandbox_id, str(retry_exc)
                    ) from retry_exc
                raise SandboxBindingUnavailableError(
                    owner, sandbox_id, str(retry_exc)
                ) from retry_exc
            return fresh

    def reconnect_sandbox(
        self,
        owner_key: str,
        sandbox_id: str,
        timeout_sec: int = 120,
    ) -> Any:
        """Reconnect an existing binding without ever creating a replacement."""
        owner = _normalize_owner(owner_key)
        with self._owner_lock(owner):
            row = self._load(owner)
            if row is None or str(row["sandbox_id"] or "") != sandbox_id:
                raise SandboxBindingLostError(
                    owner, sandbox_id, "binding no longer matches"
                )
            if str(row["state"] or "") == STATE_LOST:
                raise SandboxBindingLostError(
                    owner, sandbox_id, "binding state is LOST"
                )
            floor = int(row["timeout_floor"] or 0)
            effective_timeout = get_e2b_sandbox_effective_timeout_seconds(
                float(timeout_sec), floor
            )
            state = str(row["state"] or STATE_RUNNING)
            sandbox = self._connect_bound(
                owner, sandbox_id, state, effective_timeout
            )
            sandbox = self._renew_timeout(
                owner, sandbox, sandbox_id, effective_timeout
            )
            self._live[owner] = sandbox
            self._upsert(
                owner,
                sandbox_id=sandbox_id,
                state=STATE_RUNNING,
                keep_memory=1,
                last_used_at=float(row["last_used_at"] or self._time()),
                in_flight=int(row["in_flight"] or 0),
                generation=int(row["generation"] or 1),
            )
            return sandbox

    def classify_binding_failure(
        self, sandbox_id: str, exc: BaseException
    ) -> str:
        """Classify a failed sandbox operation using E2B's authoritative state."""
        if not sandbox_id:
            return BINDING_UNAVAILABLE
        if _has_explicit_missing(exc):
            return BINDING_MISSING
        if not _looks_like_binding_failure(exc):
            return BINDING_OK
        try:
            info = self._get_info(sandbox_id)
        except Exception as probe_exc:
            if _has_explicit_missing(probe_exc):
                return BINDING_MISSING
            logger.warning(
                "[user_sandbox] binding probe failed id={} reason={}: {}",
                sandbox_id,
                type(probe_exc).__name__,
                probe_exc,
            )
            return BINDING_UNAVAILABLE
        state = _sandbox_state(info)
        logger.info(
            "[user_sandbox] binding probe id={} state={}", sandbox_id, state
        )
        return BINDING_PRESENT

    def raise_if_binding_failure(
        self,
        owner_key: str,
        sandbox_id: str,
        exc: BaseException,
    ) -> None:
        """Translate only confirmed binding failures; leave other errors alone."""
        status = self.classify_binding_failure(sandbox_id, exc)
        self.raise_for_binding_status(owner_key, sandbox_id, status, exc)

    def raise_for_binding_status(
        self,
        owner_key: str,
        sandbox_id: str,
        status: str,
        exc: BaseException,
    ) -> None:
        """Raise for an already-classified binding failure."""
        if status == BINDING_OK:
            return
        owner = _normalize_owner(owner_key)
        if status == BINDING_MISSING:
            self._mark_lost(owner, sandbox_id, exc)
            raise SandboxBindingLostError(
                owner, sandbox_id, str(exc)
            ) from exc
        self._live.pop(owner, None)
        self._pending_pause_at.pop(owner, None)
        detail = (
            "sandbox paused or restarted during execution; retry will resume "
            f"the same binding: {exc}"
            if status == BINDING_PRESENT
            else str(exc)
        )
        raise SandboxBindingUnavailableError(
            owner, sandbox_id, detail
        ) from exc

    def _mark_lost(
        self, owner: str, sandbox_id: str, exc: BaseException
    ) -> None:
        with self._owner_lock(owner):
            row = self._load(owner)
            if row is None:
                return
            bound_id = str(row["sandbox_id"] or sandbox_id)
            if sandbox_id and bound_id and bound_id != sandbox_id:
                logger.warning(
                    "[user_sandbox] skip mark lost for stale id={} bound_id={}",
                    sandbox_id,
                    bound_id,
                )
                return
            if str(row["state"] or "") == STATE_LOST:
                return
            logger.warning(
                "[user_sandbox] lost owner={} id={} idle_sec={} reason={}: {}",
                owner,
                bound_id,
                self._idle_seconds(row),
                type(exc).__name__,
                exc,
            )
            self.delete_contexts_for_sandbox(bound_id)
            self._live.pop(owner, None)
            self._pending_pause_at.pop(owner, None)
            self._upsert(
                owner,
                sandbox_id=bound_id,
                state=STATE_LOST,
                keep_memory=1,
                last_used_at=self._time(),
                in_flight=0,
                generation=int(row["generation"] or 1) + 1,
            )

    def _get_info(self, sandbox_id: str) -> Any:
        if self._info_fn is not None:
            return self._info_fn(sandbox_id)
        return get_e2b_sandbox_info(sandbox_id)

    def release(self, owner_key: str) -> None:
        owner = _normalize_owner(owner_key)
        lock = self._owner_lock(owner)
        with lock:
            row = self._load(owner)
            if row is None:
                return
            if str(row["state"] or "") == STATE_LOST:
                return
            in_flight = max(0, int(row["in_flight"] or 0) - 1)
            self._upsert(
                owner,
                sandbox_id=str(row["sandbox_id"] or ""),
                state=str(row["state"] or STATE_RUNNING),
                keep_memory=int(row["keep_memory"] or 1),
                last_used_at=float(row["last_used_at"] or self._time()),
                in_flight=in_flight,
                generation=int(row["generation"] or 1),
            )
            if in_flight != 0:
                return
            now = self._time()
            if _hold_active(row, now):
                self._pending_pause_at.pop(owner, None)
                return
            if _hold_expired(row, now):
                self._pending_pause_at.pop(owner, None)
                self._full_pause(owner)
                return
            self._pending_pause_at[owner] = now + self._debounce_sec

    @contextmanager
    def context_gate(
        self,
        owner_key: str,
        session_id: str,
        wait_timeout_sec: Optional[float] = None,
    ) -> Iterator[None]:
        """同一会话的 code_execution 排队执行；默认一直等，不抢跑。"""
        key = (_normalize_owner(owner_key), (session_id or "").strip() or "anonymous")
        with self._meta_lock:
            lock = self._context_locks.get(key)
            if lock is None:
                lock = threading.Lock()
                self._context_locks[key] = lock
        wait_started_at = self._time()
        if wait_timeout_sec is None:
            acquired = lock.acquire()
        else:
            acquired = lock.acquire(timeout=max(0.0, float(wait_timeout_sec)))
        if not acquired:
            logger.warning(
                "[user_sandbox] context busy owner={} session={} waited_sec={:.3f}",
                key[0],
                key[1],
                max(0.0, self._time() - wait_started_at),
            )
            raise SessionBusyError("同会话正在执行，请稍后重试")
        waited_sec = max(0.0, self._time() - wait_started_at)
        if waited_sec >= 0.1:
            logger.info(
                "[user_sandbox] context gate acquired owner={} session={} waited_ms={}",
                key[0],
                key[1],
                int(waited_sec * 1000),
            )
        try:
            yield
        finally:
            lock.release()

    def _settle_lock(self, key: Tuple[str, str]) -> threading.Lock:
        with self._meta_lock:
            lock = self._settle_locks.get(key)
            if lock is None:
                lock = threading.Lock()
                self._settle_locks[key] = lock
            return lock

    def _owner_settle_lock(self, owner: str) -> threading.RLock:
        with self._meta_lock:
            lock = self._owner_settle_locks.get(owner)
            if lock is None:
                lock = threading.RLock()
                self._owner_settle_locks[owner] = lock
            return lock

    def owner_inflight(self, owner_key: str) -> int:
        """同 owner 当前在途活动数（会话调用 + shell 活动）。"""
        with self._session_lock:
            return self._owner_inflight.get(_normalize_owner(owner_key), 0)

    def enter_owner(self, owner_key: str) -> int:
        """登记一次 owner 级活动（shell 命令等），返回登记后并发数。

        owner 收尾（最后一家 settle 真删）期间新活动在这里等，
        避免删除与新调用竞态。
        """
        owner = _normalize_owner(owner_key)
        with self._owner_settle_lock(owner):
            with self._session_lock:
                count = self._owner_inflight.get(owner, 0) + 1
                self._owner_inflight[owner] = count
        return count

    def leave_owner(
        self,
        owner_key: str,
        on_last: Optional[Callable[[], None]] = None,
    ) -> bool:
        """注销一次 owner 级活动；最后一家时在锁内跑收尾回调。"""
        owner = _normalize_owner(owner_key)
        with self._owner_settle_lock(owner):
            with self._session_lock:
                count = self._owner_inflight.get(owner, 1) - 1
                if count > 0:
                    self._owner_inflight[owner] = count
                    last = False
                else:
                    self._owner_inflight.pop(owner, None)
                    last = True
            if last and on_last is not None:
                try:
                    on_last()
                except Exception as exc:
                    logger.warning(
                        "[workspace_sync] event=owner_settle_failed "
                        "owner={} err={}",
                        owner,
                        exc,
                    )
            return last

    def enter_session(self, owner_key: str, session_id: str) -> int:
        """登记一次工作区调用，返回登记后的并发数；收尾期间新调用会在这里等。"""
        key = (_normalize_owner(owner_key), (session_id or "").strip() or "anonymous")
        # 先等 owner 收尾锁（最后一家 settle 真删期间不进新调用），
        # 再登记会话 + owner 两级计数。
        with self._owner_settle_lock(key[0]):
            with self._settle_lock(key):
                with self._session_lock:
                    count = self._session_inflight.get(key, 0) + 1
                    self._session_inflight[key] = count
                    self._owner_inflight[key[0]] = (
                        self._owner_inflight.get(key[0], 0) + 1
                    )
        logger.info(
            "[workspace_concurrency] event=enter owner={} session={} in_flight={}",
            key[0],
            key[1],
            count,
        )
        return count

    def leave_session(
        self,
        owner_key: str,
        session_id: str,
        on_last: Optional[Callable[[], None]] = None,
        on_owner_last: Optional[Callable[[], None]] = None,
    ) -> bool:
        """注销一次调用；返回是否本会话最后一个，并在锁内执行收尾回调。

        ``on_last`` 是本会话最后一家时跑（旧会话镜像语义）；
        ``on_owner_last`` 是同 owner 最后一家时跑（Home 删除同步
        真删）。两者同时给时，owner 最后一家只跑 ``on_owner_last``，
        避免重复收尾；owner 还有别家在途时跑 ``on_last``。
        """
        key = (_normalize_owner(owner_key), (session_id or "").strip() or "anonymous")
        with self._owner_settle_lock(key[0]):
            with self._settle_lock(key):
                with self._session_lock:
                    count = self._session_inflight.get(key, 1) - 1
                    if count > 0:
                        self._session_inflight[key] = count
                        last = False
                    else:
                        count = 0
                        self._session_inflight.pop(key, None)
                        last = True
                    owner_count = self._owner_inflight.get(key[0], 1) - 1
                    if owner_count > 0:
                        self._owner_inflight[key[0]] = owner_count
                        owner_last = False
                    else:
                        self._owner_inflight.pop(key[0], None)
                        owner_last = True
                logger.info(
                    "[workspace_concurrency] event=leave owner={} session={} in_flight={} last={}",
                    key[0],
                    key[1],
                    count,
                    "true" if last else "false",
                )
                callback = None
                if owner_last and on_owner_last is not None:
                    callback = on_owner_last
                elif last and on_last is not None:
                    callback = on_last
                if callback is not None:
                    try:
                        callback()
                    except Exception as exc:
                        logger.warning(
                            "[workspace_sync] event=settle_failed owner={} session={} err={}",
                            key[0],
                            key[1],
                            exc,
                        )
                return last

    def session_inflight(self, owner_key: str, session_id: str) -> int:
        key = (_normalize_owner(owner_key), (session_id or "").strip() or "anonymous")
        with self._session_lock:
            return self._session_inflight.get(key, 0)

    @contextmanager
    def session_slot(
        self,
        owner_key: str,
        session_id: str,
        on_last: Optional[Callable[[], None]] = None,
        on_owner_last: Optional[Callable[[], None]] = None,
    ) -> Iterator[int]:
        inflight = self.enter_session(owner_key, session_id)
        try:
            yield inflight
        finally:
            self.leave_session(
                owner_key,
                session_id,
                on_last=on_last,
                on_owner_last=on_owner_last,
            )

    @contextmanager
    def session_execution(
        self,
        owner_key: str,
        session_id: str,
        on_last: Optional[Callable[[], None]] = None,
        on_owner_last: Optional[Callable[[], None]] = None,
    ) -> Iterator[int]:
        """code_execution 专用：会话计数 + 同会话 context 排队。"""
        inflight = self.enter_session(owner_key, session_id)
        try:
            with self.context_gate(owner_key, session_id):
                yield inflight
        finally:
            self.leave_session(
                owner_key,
                session_id,
                on_last=on_last,
                on_owner_last=on_owner_last,
            )

    def load_session_context(
        self, owner_key: str, session_id: str
    ) -> Optional[sqlite3.Row]:
        with self._db_lock:
            return self._conn.execute(
                """
                SELECT * FROM e2b_session_context
                WHERE owner_key = ? AND session_id = ?
                """,
                (_normalize_owner(owner_key), _normalize_session_id(session_id)),
            ).fetchone()

    def save_session_context(
        self,
        owner_key: str,
        session_id: str,
        sandbox_id: str,
        context_id: str,
    ) -> None:
        with self._db_lock:
            self._conn.execute(
                """
                INSERT INTO e2b_session_context (
                    owner_key, session_id, sandbox_id, context_id, last_used_at
                ) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(owner_key, session_id) DO UPDATE SET
                    sandbox_id = excluded.sandbox_id,
                    context_id = excluded.context_id,
                    last_used_at = excluded.last_used_at
                """,
                (
                    _normalize_owner(owner_key),
                    _normalize_session_id(session_id),
                    sandbox_id,
                    context_id,
                    self._time(),
                ),
            )
            self._conn.commit()

    def delete_session_context(self, owner_key: str, session_id: str) -> None:
        with self._db_lock:
            self._conn.execute(
                """
                DELETE FROM e2b_session_context
                WHERE owner_key = ? AND session_id = ?
                """,
                (_normalize_owner(owner_key), _normalize_session_id(session_id)),
            )
            self._conn.commit()

    def delete_contexts_for_sandbox(self, sandbox_id: str) -> None:
        if not sandbox_id:
            return
        with self._db_lock:
            self._conn.execute(
                "DELETE FROM e2b_session_context WHERE sandbox_id = ?",
                (sandbox_id,),
            )
            self._conn.commit()

    def oldest_session_contexts(
        self, owner_key: str, limit: int
    ) -> list[sqlite3.Row]:
        """按最久未用排序；limit <= 0 表示不限制条数。"""
        limit_value = -1 if int(limit) <= 0 else int(limit)
        with self._db_lock:
            rows = self._conn.execute(
                """
                SELECT * FROM e2b_session_context
                WHERE owner_key = ?
                ORDER BY last_used_at ASC
                LIMIT ?
                """,
                (_normalize_owner(owner_key), limit_value),
            ).fetchall()
        return list(rows)

    def now(self) -> float:
        """与 last_used_at 同一时钟，供调用方做时间比较。"""
        return self._time()

    def enter_user_operating(
        self, owner_key: str, ttl_sec: float | None = None
    ) -> Optional[float]:
        owner = _normalize_owner(owner_key)
        ttl = self._hold_sec if ttl_sec is None else max(1.0, float(ttl_sec))
        lock = self._owner_lock(owner)
        with lock:
            row = self._load(owner)
            if row is None:
                return None
            now = self._time()
            hold_until = now + ttl
            self._pending_pause_at.pop(owner, None)
            self._upsert(
                owner,
                sandbox_id=str(row["sandbox_id"] or ""),
                state=str(row["state"] or STATE_RUNNING),
                keep_memory=int(row["keep_memory"] or 1),
                last_used_at=float(row["last_used_at"] or now),
                in_flight=int(row["in_flight"] or 0),
                generation=int(row["generation"] or 1),
                hold_mode=HOLD_MODE_USER_OPERATING,
                hold_until=hold_until,
                update_hold=True,
            )
            sandbox = self._live.get(owner)
            if sandbox is not None:
                remaining = max(0.0, hold_until - now)
                target = int(max(120, remaining + 120))
                floor = self._timeout_floor(owner)
                # acquire 已经按 floor 续过租；hold 只需在更长的场景下再抬一次。
                if target > floor:
                    try:
                        set_e2b_sandbox_timeout(sandbox, target)
                    except Exception as exc:
                        logger.debug(
                            "[user_sandbox] hold set_timeout skipped: {}", exc
                        )
                    else:
                        self._set_timeout_floor(owner, target)
            return hold_until

    def exit_user_operating(self, owner_key: str) -> None:
        owner = _normalize_owner(owner_key)
        lock = self._owner_lock(owner)
        with lock:
            row = self._load(owner)
            if row is None:
                return
            had_hold = _row_hold_mode(row) == HOLD_MODE_USER_OPERATING
            self._upsert(
                owner,
                sandbox_id=str(row["sandbox_id"] or ""),
                state=str(row["state"] or STATE_RUNNING),
                keep_memory=int(row["keep_memory"] or 1),
                last_used_at=float(row["last_used_at"] or self._time()),
                in_flight=int(row["in_flight"] or 0),
                generation=int(row["generation"] or 1),
                hold_mode="",
                hold_until=None,
                update_hold=True,
            )
            if not had_hold or int(row["in_flight"] or 0) != 0:
                return
            state = str(row["state"] or "")
            if state in {
                STATE_FULL_PAUSED,
                STATE_FS_ONLY_PAUSED,
                STATE_COMPACTING,
                STATE_FULL_PAUSING,
            }:
                return
            self._pending_pause_at[owner] = self._time() + self._debounce_sec

    def process_due_pauses(self) -> None:
        now = self._time()
        due = {owner for owner, at in list(self._pending_pause_at.items()) if at <= now}
        due.update(self._expired_hold_owners(now))
        for owner in due:
            self._full_pause(owner)

    def reap_idle(self) -> None:
        self.process_due_pauses()
        now = self._time()
        with self._db_lock:
            rows = list(
                self._conn.execute(
                    "SELECT owner_key FROM e2b_user_sandbox WHERE state = ?",
                    (STATE_FULL_PAUSED,),
                ).fetchall()
            )
        for row in rows:
            owner = str(row["owner_key"])
            self._compact_if_idle(owner, now)

    def _expired_hold_owners(self, now: float) -> list[str]:
        with self._db_lock:
            rows = list(
                self._conn.execute(
                    """
                    SELECT owner_key FROM e2b_user_sandbox
                    WHERE hold_mode = ?
                      AND hold_until IS NOT NULL
                      AND hold_until <= ?
                    """,
                    (HOLD_MODE_USER_OPERATING, now),
                ).fetchall()
            )
        return [str(row["owner_key"]) for row in rows]

    def _full_pause(self, owner: str) -> None:
        lock = self._owner_lock(owner)
        with lock:
            now = self._time()
            row = self._load(owner)
            if row is None:
                self._pending_pause_at.pop(owner, None)
                return
            hold_active = _hold_active(row, now)
            hold_expired = _hold_expired(row, now)
            pending_due = (
                owner in self._pending_pause_at and self._pending_pause_at[owner] <= now
            )
            if int(row["in_flight"] or 0) > 0:
                # hold_until 是 deadline，busy 时不能 pop；只取消 3 秒 pending
                self._pending_pause_at.pop(owner, None)
                return
            if hold_active:
                self._pending_pause_at.pop(owner, None)
                return
            if not pending_due and not hold_expired:
                return
            state = str(row["state"] or "")
            if state in {
                STATE_FULL_PAUSED,
                STATE_FS_ONLY_PAUSED,
                STATE_COMPACTING,
                STATE_MISSING,
                STATE_LOST,
            }:
                self._pending_pause_at.pop(owner, None)
                if hold_expired:
                    self._clear_hold(owner, row)
                return
            sandbox = self._live.get(owner)
            if sandbox is None:
                sandbox = self._connect_for_hold_pause(owner, row, hold_expired)
            if sandbox is None:
                self._pending_pause_at.pop(owner, None)
                return
            self._upsert(
                owner,
                sandbox_id=str(row["sandbox_id"] or ""),
                state=STATE_FULL_PAUSING,
                keep_memory=1,
                last_used_at=float(row["last_used_at"] or now),
                in_flight=0,
                generation=int(row["generation"] or 1),
            )
            try:
                self._pause(sandbox, True)
            except Exception as exc:
                status = self.classify_binding_failure(
                    str(row["sandbox_id"] or ""), exc
                )
                if status == BINDING_MISSING:
                    self._mark_lost(
                        owner, str(row["sandbox_id"] or ""), exc
                    )
                    return
                if _is_busy(exc):
                    logger.warning(
                        "[user_sandbox] pause busy owner={}, keep RUNNING", owner
                    )
                    self._upsert(
                        owner,
                        sandbox_id=str(row["sandbox_id"] or ""),
                        state=STATE_RUNNING,
                        keep_memory=1,
                        last_used_at=float(row["last_used_at"] or self._time()),
                        in_flight=0,
                        generation=int(row["generation"] or 1),
                    )
                    if hold_expired:
                        return
                    self._pending_pause_at[owner] = self._time() + self._debounce_sec
                    return
                if status == BINDING_PRESENT:
                    # E2B 已经处于 paused：目标状态已经达成，不需要重建。
                    logger.warning(
                        "[user_sandbox] pause found sandbox already paused "
                        "owner={} id={}",
                        owner,
                        str(row["sandbox_id"] or ""),
                    )
                    self._live.pop(owner, None)
                    self._pending_pause_at.pop(owner, None)
                    self._upsert(
                        owner,
                        sandbox_id=str(row["sandbox_id"] or ""),
                        state=STATE_FULL_PAUSED,
                        keep_memory=1,
                        last_used_at=float(row["last_used_at"] or self._time()),
                        in_flight=0,
                        generation=int(row["generation"] or 1),
                        hold_mode="",
                        hold_until=None,
                        update_hold=True,
                    )
                    return
                logger.exception("[user_sandbox] pause failed owner={}", owner)
                self._upsert(
                    owner,
                    sandbox_id=str(row["sandbox_id"] or ""),
                    state=STATE_RUNNING,
                    keep_memory=1,
                    last_used_at=float(row["last_used_at"] or self._time()),
                    in_flight=0,
                    generation=int(row["generation"] or 1),
                )
                return
            logger.debug(
                "[user_sandbox] pause owner={} id={} keep_memory=true",
                owner,
                str(row["sandbox_id"] or ""),
            )
            self._live.pop(owner, None)
            self._pending_pause_at.pop(owner, None)
            self._upsert(
                owner,
                sandbox_id=str(row["sandbox_id"] or ""),
                state=STATE_FULL_PAUSED,
                keep_memory=1,
                last_used_at=float(row["last_used_at"] or self._time()),
                in_flight=0,
                generation=int(row["generation"] or 1),
                hold_mode="",
                hold_until=None,
                update_hold=True,
            )

    def _connect_for_hold_pause(
        self, owner: str, row: sqlite3.Row, hold_expired: bool
    ) -> Any | None:
        if not hold_expired:
            return None
        sandbox_id = str(row["sandbox_id"] or "")
        if not sandbox_id:
            self._clear_hold(owner, row)
            return None
        try:
            sandbox = self._connect(sandbox_id, 120)
            self._live[owner] = sandbox
            return sandbox
        except Exception as exc:
            if self.classify_binding_failure(sandbox_id, exc) == BINDING_MISSING:
                logger.warning(
                    "[user_sandbox] hold pause connect lost owner={} id={}",
                    owner,
                    sandbox_id,
                )
                self._mark_lost(owner, sandbox_id, exc)
                return None
            logger.warning(
                "[user_sandbox] hold pause connect failed owner={} id={}: {}",
                owner,
                sandbox_id,
                exc,
            )
            return None

    def _clear_hold(self, owner: str, row: sqlite3.Row) -> None:
        self._upsert(
            owner,
            sandbox_id=str(row["sandbox_id"] or ""),
            state=str(row["state"] or STATE_RUNNING),
            keep_memory=int(row["keep_memory"] or 1),
            last_used_at=float(row["last_used_at"] or self._time()),
            in_flight=int(row["in_flight"] or 0),
            generation=int(row["generation"] or 1),
            hold_mode="",
            hold_until=None,
            update_hold=True,
        )

    def _compact_if_idle(self, owner: str, now: float) -> None:
        lock = self._owner_lock(owner)
        with lock:
            row = self._load(owner)
            if row is None:
                return
            if int(row["in_flight"] or 0) > 0:
                return
            if str(row["state"] or "") != STATE_FULL_PAUSED:
                return
            last_used = float(row["last_used_at"] or 0)
            if now - last_used < self._idle_sec:
                return
            self._pause_to_fs_only(owner, row, now)

    def _pause_to_fs_only(
        self, owner: str, row: sqlite3.Row, now: float
    ) -> None:
        """压缩沙箱：同步磁盘后 pause(keep_memory=False)，内存中的 context 一并失效。"""
        lock = self._owner_lock(owner)
        with lock:
            current = self._load(owner)
            if current is None:
                return
            if int(current["in_flight"] or 0) > 0:
                return
            state = str(current["state"] or "")
            if state in {STATE_FS_ONLY_PAUSED, STATE_MISSING, STATE_LOST}:
                return
            sandbox_id = str(current["sandbox_id"] or "")
            generation = int(current["generation"] or 1)
            last_used = float(current["last_used_at"] or 0)
            self._upsert(
                owner,
                sandbox_id=sandbox_id,
                state=STATE_COMPACTING,
                keep_memory=1,
                last_used_at=last_used,
                in_flight=0,
                generation=generation,
            )
            try:
                sandbox = self._live.get(owner)
                if sandbox is None:
                    sandbox = self._connect(sandbox_id, 120)
                _sync_disk(sandbox)
                self._pause(sandbox, False)
                logger.info(
                    "[user_sandbox] compact owner={} id={} keep_memory=false",
                    owner,
                    sandbox_id,
                )
            except Exception as exc:
                if (
                    self.classify_binding_failure(sandbox_id, exc)
                    == BINDING_MISSING
                ):
                    logger.warning(
                        "[user_sandbox] compact lost owner={} id={}: {}",
                        owner,
                        sandbox_id,
                        exc,
                    )
                    self._mark_lost(owner, sandbox_id, exc)
                    return
                logger.exception(
                    "[user_sandbox] compact failed owner={} id={}: {}",
                    owner,
                    sandbox_id,
                    exc,
                )
                self._upsert(
                    owner,
                    sandbox_id=sandbox_id,
                    state=state or STATE_FULL_PAUSED,
                    keep_memory=1,
                    last_used_at=last_used,
                    in_flight=0,
                    generation=generation,
                )
                if state != STATE_FULL_PAUSED:
                    # 活跃态回退后 reaper 只扫 FULL_PAUSED，交回 pending 队列重试。
                    self._pending_pause_at[owner] = self._time() + self._debounce_sec
                return
            self._live.pop(owner, None)
            self._pending_pause_at.pop(owner, None)
            self._upsert(
                owner,
                sandbox_id=sandbox_id,
                state=STATE_FS_ONLY_PAUSED,
                keep_memory=0,
                last_used_at=last_used,
                in_flight=0,
                generation=generation,
            )
            self.delete_contexts_for_sandbox(sandbox_id)

    def recover_on_startup(self) -> None:
        """强杀/重启后对账：过期 RUNNING 压缩，未过期补定时器，清理失效 context 记录。"""
        now = self._time()
        for row in self._load_all():
            owner = str(row["owner_key"])
            sandbox_id = str(row["sandbox_id"] or "")
            state = str(row["state"] or "")
            try:
                if self._reset_orphan_in_flight(row):
                    refreshed = self._load(owner)
                    if refreshed is None:
                        continue
                    row = refreshed
                    state = str(row["state"] or "")
                if state == STATE_FS_ONLY_PAUSED:
                    self.delete_contexts_for_sandbox(sandbox_id)
                    continue
                if state in {
                    STATE_MISSING,
                    STATE_LOST,
                    STATE_CREATING,
                    STATE_COMPACTING,
                    STATE_FULL_PAUSING,
                }:
                    continue
                if int(row["in_flight"] or 0) > 0:
                    continue
                if _hold_active(row, now):
                    continue
                if state == STATE_RUNNING:
                    self._reconcile_contexts(owner, sandbox_id)
                refreshed = self._load(owner)
                if refreshed is not None:
                    self._recover_sandbox_row(refreshed, now)
            except Exception as exc:
                logger.warning(
                    "[user_sandbox] startup recovery failed owner={} id={}: {}",
                    owner,
                    sandbox_id,
                    exc,
                )

    def _reset_orphan_in_flight(self, row: sqlite3.Row) -> bool:
        """强杀/重启后回收孤儿 in_flight：只清理已过期或已死 instance 的租约。"""
        if int(row["in_flight"] or 0) <= 0:
            return False
        keys = row.keys()
        lease_owner = str(row["lease_owner"] or "") if "lease_owner" in keys else ""
        raw_expires = row["lease_expires_at"] if "lease_expires_at" in keys else None
        lease_expires_at = float(raw_expires) if raw_expires not in (None, "") else None
        if lease_owner == self._instance_id:
            # 本进程仍持有租约，调用还在内存里活着，不能当成孤儿。
            return False
        if lease_expires_at is not None and lease_expires_at > self._time():
            # 另一个进程的租约还没到期，可能仍在执行，不能抢。
            return False
        if lease_owner == "" and lease_expires_at is None:
            # 历史行没有租约信息，只能保守使用启动时间兜底。
            if float(row["updated_at"] or 0) >= self._started_at:
                return False
        logger.info(
            "[user_sandbox] reset orphan in_flight owner={} id={} in_flight={}",
            str(row["owner_key"]),
            str(row["sandbox_id"] or ""),
            int(row["in_flight"] or 0),
        )
        self._upsert(
            str(row["owner_key"]),
            sandbox_id=str(row["sandbox_id"] or ""),
            state=str(row["state"] or STATE_RUNNING),
            keep_memory=int(row["keep_memory"] or 1),
            last_used_at=float(row["last_used_at"] or 0),
            in_flight=0,
            generation=int(row["generation"] or 1),
        )
        return True

    def _recover_sandbox_row(self, row: sqlite3.Row, now: float) -> None:
        owner = str(row["owner_key"])
        state = str(row["state"] or "")
        if state in {
            STATE_FS_ONLY_PAUSED,
            STATE_MISSING,
            STATE_LOST,
            STATE_CREATING,
            STATE_COMPACTING,
            STATE_FULL_PAUSING,
        }:
            return
        if int(row["in_flight"] or 0) > 0:
            return
        if _hold_active(row, now):
            return
        last_used = float(row["last_used_at"] or 0)
        idle = now - last_used
        if idle < self._idle_sec:
            if state == STATE_RUNNING:
                self._pending_pause_at[owner] = now + self._debounce_sec
            return
        self._pause_to_fs_only(owner, row, now)

    def _reconcile_contexts(self, owner: str, sandbox_id: str) -> None:
        if not sandbox_id:
            return
        rows = self._contexts_for_sandbox(sandbox_id)
        if not rows:
            return
        try:
            sandbox = self._connect(sandbox_id, 30)
        except Exception as exc:
            if self.classify_binding_failure(sandbox_id, exc) == BINDING_MISSING:
                # 沙箱已经不存在（进程被强杀后超时回收），记录与 context 一起作废。
                self._mark_lost(owner, sandbox_id, exc)
                return
            logger.warning(
                "[user_sandbox] startup context reconcile skipped owner={} id={}: {}",
                owner,
                sandbox_id,
                exc,
            )
            return
        try:
            live_ids = {str(item.id) for item in sandbox.list_code_contexts()}
        except Exception as exc:
            logger.warning(
                "[user_sandbox] startup context list failed owner={} id={}: {}",
                owner,
                sandbox_id,
                exc,
            )
            return
        for row in rows:
            if str(row["context_id"]) not in live_ids:
                self.delete_session_context(
                    str(row["owner_key"]), str(row["session_id"])
                )

    def _run_startup_scan(self) -> None:
        if self._stop.wait(_STARTUP_SCAN_DELAY_SEC):
            return
        try:
            self.recover_on_startup()
        except Exception:
            logger.exception("[user_sandbox] startup recovery failed")

    def _reaper_loop(self, tick: float) -> None:
        while not self._stop.wait(tick):
            try:
                self.reap_idle()
            except Exception:
                logger.exception("[user_sandbox] reaper failed")

    def _create(self, timeout_sec: int) -> Any:
        kwargs = build_e2b_create_kwargs(
            float(timeout_sec), timeout_override=timeout_sec
        )
        if self._create_fn is not None:
            try:
                return self._create_fn(timeout_sec, **kwargs)
            except TypeError:
                return self._create_fn(**kwargs)
        return create_e2b_sandbox(
            float(timeout_sec), timeout_override=timeout_sec
        )

    def _connect(self, sandbox_id: str, timeout_sec: int) -> Any:
        if self._connect_fn is not None:
            try:
                return self._connect_fn(sandbox_id, timeout=timeout_sec)
            except TypeError:
                return self._connect_fn(sandbox_id)
        return connect_e2b_sandbox(sandbox_id, timeout_sec=timeout_sec)

    def _pause(self, sandbox: Any, keep_memory: bool) -> bool:
        if self._pause_fn is not None:
            return bool(self._pause_fn(sandbox, keep_memory))
        return pause_e2b_sandbox(sandbox, keep_memory=keep_memory)

    def _owner_lock(self, owner: str) -> threading.RLock:
        with self._meta_lock:
            lock = self._owner_locks.get(owner)
            if lock is None:
                lock = threading.RLock()
                self._owner_locks[owner] = lock
            return lock

    def _init_schema(self) -> None:
        with self._db_lock:
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS e2b_user_sandbox (
                    owner_key TEXT PRIMARY KEY,
                    sandbox_id TEXT,
                    state TEXT,
                    keep_memory INTEGER,
                    last_used_at REAL,
                    in_flight INTEGER,
                    generation INTEGER,
                    updated_at REAL,
                    hold_mode TEXT,
                    hold_until REAL,
                    timeout_floor INTEGER,
                    lease_owner TEXT,
                    lease_expires_at REAL
                )
                """
            )
            columns = {
                row[1]
                for row in self._conn.execute(
                    "PRAGMA table_info(e2b_user_sandbox)"
                ).fetchall()
            }
            if "hold_mode" not in columns:
                self._conn.execute(
                    "ALTER TABLE e2b_user_sandbox ADD COLUMN hold_mode TEXT"
                )
            if "hold_until" not in columns:
                self._conn.execute(
                    "ALTER TABLE e2b_user_sandbox ADD COLUMN hold_until REAL"
                )
            if "timeout_floor" not in columns:
                self._conn.execute(
                    "ALTER TABLE e2b_user_sandbox ADD COLUMN timeout_floor INTEGER"
                )
            if "lease_owner" not in columns:
                self._conn.execute(
                    "ALTER TABLE e2b_user_sandbox ADD COLUMN lease_owner TEXT"
                )
            if "lease_expires_at" not in columns:
                self._conn.execute(
                    "ALTER TABLE e2b_user_sandbox ADD COLUMN lease_expires_at REAL"
                )
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS e2b_session_context (
                    owner_key TEXT NOT NULL,
                    session_id TEXT NOT NULL,
                    sandbox_id TEXT NOT NULL,
                    context_id TEXT NOT NULL,
                    last_used_at REAL NOT NULL,
                    PRIMARY KEY (owner_key, session_id)
                )
                """
            )
            self._conn.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_e2b_session_context_sandbox
                    ON e2b_session_context (sandbox_id)
                """
            )
            self._conn.commit()

    def _load(self, owner: str) -> Optional[sqlite3.Row]:
        with self._db_lock:
            return self._conn.execute(
                "SELECT * FROM e2b_user_sandbox WHERE owner_key = ?",
                (owner,),
            ).fetchone()

    def _idle_seconds(self, row: Optional[sqlite3.Row]) -> int:
        """距上次使用过了多久；用于判断「是不是闲太久被回收」。"""
        if row is None:
            return -1
        last_used = float(row["last_used_at"] or 0)
        return int(self._time() - last_used) if last_used else -1

    def _load_all(self) -> list[sqlite3.Row]:
        with self._db_lock:
            rows = self._conn.execute(
                "SELECT * FROM e2b_user_sandbox"
            ).fetchall()
        return list(rows)

    def _timeout_floor(self, owner: str) -> int:
        row = self._load(owner)
        if row is None:
            return 0
        try:
            return int(row["timeout_floor"] or 0)
        except (IndexError, KeyError):
            return 0

    def _set_timeout_floor(self, owner: str, value: Optional[int]) -> None:
        with self._db_lock:
            self._conn.execute(
                "UPDATE e2b_user_sandbox SET timeout_floor = ?, updated_at = ? WHERE owner_key = ?",
                (value, self._time(), owner),
            )
            self._conn.commit()

    def _contexts_for_sandbox(self, sandbox_id: str) -> list[sqlite3.Row]:
        with self._db_lock:
            rows = self._conn.execute(
                "SELECT * FROM e2b_session_context WHERE sandbox_id = ?",
                (sandbox_id,),
            ).fetchall()
        return list(rows)

    def _upsert(
        self,
        owner: str,
        *,
        sandbox_id: str,
        state: str,
        keep_memory: int,
        last_used_at: float,
        in_flight: int,
        generation: int,
        hold_mode: str | None = None,
        hold_until: float | None = None,
        update_hold: bool = False,
    ) -> None:
        now = self._time()
        lease_owner = self._instance_id if in_flight > 0 else None
        lease_expires_at = now + self._lease_ttl if in_flight > 0 else None
        hold_sql = (
            """,
                    hold_mode = excluded.hold_mode,
                    hold_until = excluded.hold_until"""
            if update_hold
            else ""
        )
        with self._db_lock:
            self._conn.execute(
                f"""
                INSERT INTO e2b_user_sandbox (
                    owner_key, sandbox_id, state, keep_memory,
                    last_used_at, in_flight, generation, updated_at,
                    hold_mode, hold_until, lease_owner, lease_expires_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(owner_key) DO UPDATE SET
                    sandbox_id = excluded.sandbox_id,
                    state = excluded.state,
                    keep_memory = excluded.keep_memory,
                    last_used_at = excluded.last_used_at,
                    in_flight = excluded.in_flight,
                    generation = excluded.generation,
                    updated_at = excluded.updated_at,
                    lease_owner = excluded.lease_owner,
                    lease_expires_at = excluded.lease_expires_at{hold_sql}
                """,
                (
                    owner,
                    sandbox_id,
                    state,
                    keep_memory,
                    last_used_at,
                    in_flight,
                    generation,
                    now,
                    hold_mode,
                    hold_until,
                    lease_owner,
                    lease_expires_at,
                ),
            )
            self._conn.commit()


def _row_hold_mode(row: sqlite3.Row) -> str:
    keys = row.keys()
    if "hold_mode" not in keys:
        return ""
    return str(row["hold_mode"] or "")


def _row_hold_until(row: sqlite3.Row) -> Optional[float]:
    keys = row.keys()
    if "hold_until" not in keys:
        return None
    value = row["hold_until"]
    if value is None or value == "":
        return None
    return float(value)


def _hold_active(row: sqlite3.Row, now: float) -> bool:
    until = _row_hold_until(row)
    return (
        _row_hold_mode(row) == HOLD_MODE_USER_OPERATING
        and until is not None
        and until > now
    )


def _hold_expired(row: sqlite3.Row, now: float) -> bool:
    until = _row_hold_until(row)
    return (
        _row_hold_mode(row) == HOLD_MODE_USER_OPERATING
        and until is not None
        and until <= now
    )


def _normalize_owner(owner_key: str) -> str:
    return (owner_key or "").strip() or "visitor:anonymous"


def _normalize_session_id(session_id: str) -> str:
    return (session_id or "").strip() or "anonymous"


def _sandbox_id(sandbox: Any) -> str:
    sid = getattr(sandbox, "sandbox_id", None)
    if sid:
        return str(sid)
    return f"anon-{id(sandbox)}"


def _exception_chain(exc: BaseException) -> Iterator[BaseException]:
    seen: set[int] = set()
    current: Optional[BaseException] = exc
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        yield current
        current = current.__cause__ or current.__context__


def _has_explicit_missing(exc: BaseException) -> bool:
    for item in _exception_chain(exc):
        if type(item).__name__.casefold() == "sandboxnotfoundexception":
            return True
        if getattr(item, "status_code", None) == 404 and "sandbox" in str(
            item
        ).casefold():
            return True
    return False


def _looks_like_binding_failure(exc: BaseException) -> bool:
    for item in _exception_chain(exc):
        name = type(item).__name__.casefold()
        if any(
            token in name
            for token in (
                "sandboxnotfound",
                "sandboxnotrunning",
                "sandboxunreachable",
                "sandboxexception",
            )
        ):
            return True
        status = getattr(item, "status_code", None)
        if isinstance(status, int) and (
            status in {408, 409, 425, 429} or status >= 500
        ):
            return True
        text = str(item).casefold()
        if "sandbox" in text and any(
            token in text
            for token in (
                "not found",
                "killed",
                "timeout",
                "timed out",
                "paused",
                "not running",
                "no longer running",
                "unreachable",
            )
        ):
            return True
    return False


def _sandbox_state(info: Any) -> str:
    state = getattr(info, "state", None)
    value = getattr(state, "value", state)
    return str(value or "").casefold()


def is_binding_failure_candidate(exc: BaseException) -> bool:
    """Cheap shape check; never probes E2B and never marks a binding lost."""
    return _looks_like_binding_failure(exc)


def _is_busy(exc: BaseException) -> bool:
    text = str(exc).casefold()
    return "503" in text or "busy" in text or "unavailable" in text


def _sync_disk(sandbox: Any) -> None:
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if callable(run):
        run("sync", timeout=30)
