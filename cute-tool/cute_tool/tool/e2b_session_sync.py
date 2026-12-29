# -*- coding: utf-8 -*-
"""会话目录双向同步：本地 workspace <-> E2B sessions/{sessionId}/。

本地工作区是用户可见的真相源，E2B 远端是执行镜像。普通业务文件（含
``output/**``）双向同步；``input/**`` 只向远端推送；``skills/**`` 由 bash
的专用 skill 同步流程处理。
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shlex
import shutil
import stat
import tempfile
import threading
import time
from contextlib import contextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Tuple

from loguru import logger

from cute_tool.tool.e2b_file_upload import local_upload_data, write_e2b_files
from cute_tool.tool.sandbox_backend_config import get_e2b_workdir
from cute_tool.util.path_safety import safe_path_segment

SKILLS_DIR = "skills"
SYNC_STATE_VERSION = 2
_SKIP_DIR_NAMES = frozenset(
    {
        ".venv",
        "venv",
        "node_modules",
        "__pycache__",
        ".git",
        ".cache",
        ".pytest_cache",
        ".mypy_cache",
        "dist",
        "build",
    }
)
_E2B_MAX_NAME_BYTES = 200
_E2B_MAX_PATH_BYTES = 1000
_FINGERPRINT_REL = ".cute/e2b-sync.json"
_DEFAULT_MAX_FILE_BYTES = 400 * 1024 * 1024
_SKIP_FILE_NAMES = {"__last_source__.py"}
_SAFE_REMOTE_RELATIVE_PATH = re.compile(
    r"^(?!\.\.)(?!/)(?!\\)(?:[^\x00-\x1f:*?\"<>|\\]+/)*[^\x00-\x1f:*?\"<>|\\]+$"
)


def _deletion_sync_enabled() -> bool:
    raw = (os.getenv("E2B_WORKSPACE_DELETE_SYNC_ENABLED") or "true").strip()
    return raw.lower() not in {"0", "false", "no", "off"}


def _hash_on_mismatch_enabled() -> bool:
    raw = (os.getenv("E2B_SYNC_HASH_ON_MISMATCH") or "false").strip()
    return raw.lower() in {"1", "true", "yes", "on"}


@dataclass
class FileFingerprint:
    size: int
    mtime_ns: int
    sha256: str = ""

    def changed_from(self, other: Optional["FileFingerprint"]) -> bool:
        return not _same_fingerprint(self, other)


def _same_fingerprint(
    current: Optional[FileFingerprint], baseline: Optional[FileFingerprint]
) -> bool:
    """比较两个指纹；任一侧没有哈希时，size + mtime 就是结论。"""
    if current is None or baseline is None:
        return current is baseline
    if current.size != baseline.size or current.mtime_ns != baseline.mtime_ns:
        return False
    if current.sha256 and baseline.sha256:
        return current.sha256 == baseline.sha256
    return True


@dataclass
class FailedSyncEntry:
    """单个文件连续同步失败的隔离记录（quarantine）。

    attempts 是同一远端指纹下的连续失败次数；指纹变化视为新内容，计数重置。
    next_retry_at_ms 之前 reconcile 直接跳过该文件，避免坏/超大文件每轮
    bash 都重试、反复拖慢命令。
    """

    attempts: int = 0
    next_retry_at_ms: int = 0
    code: str = ""
    message: str = ""
    remote_size: int = 0
    remote_mtime_ns: int = 0


# 连续失败达到阈值才隔离：前两次失败下一轮照常重试（多半是瞬时故障），
# 第 3 次起按 60s -> 300s -> 900s -> 3600s 退避，封顶 1 小时。
_QUARANTINE_THRESHOLD = 3
_QUARANTINE_BACKOFF_MS = (60_000, 300_000, 900_000, 3_600_000)


def _quarantine_backoff_ms(attempts: int) -> int:
    if attempts < _QUARANTINE_THRESHOLD:
        return 0
    index = min(attempts - _QUARANTINE_THRESHOLD, len(_QUARANTINE_BACKOFF_MS) - 1)
    return _QUARANTINE_BACKOFF_MS[index]


def _force_retry_enabled() -> bool:
    raw = (os.getenv("E2B_SYNC_FORCE_RETRY") or "").strip()
    return raw.lower() in {"1", "true", "yes", "on"}


def _now_ms() -> int:
    return int(time.time() * 1000)


@dataclass
class SyncState:
    version: int = SYNC_STATE_VERSION
    workspace_scope_id: str = ""
    owner_key: str = ""
    sandbox_id: str = ""
    generation: int = 0
    local: Dict[str, FileFingerprint] = field(default_factory=dict)
    remote: Dict[str, Tuple[int, int]] = field(default_factory=dict)
    failed: Dict[str, FailedSyncEntry] = field(default_factory=dict)
    last_run_id: str = ""
    # 远端整树空快照待确认：第一次只记 pending 不删本地，连续第二次仍空才确认
    # 合法删光；中途远端恢复非空则取消。必须落盘，跨调用（下一次命令的
    # reconcile / apply）才能计数。
    pending_empty_remote_count: int = 0
    pending_empty_remote_files: List[str] = field(default_factory=list)

    @property
    def files(self) -> Dict[str, FileFingerprint]:
        """v1 兼容别名；旧调用方只认识 files。"""
        return self.local


# v1 名称保留，避免已有调用方和测试一次性断裂。
SyncManifest = SyncState


@dataclass
class SyncResult:
    backend: str = "e2b"
    uploaded: List[str] = field(default_factory=list)
    downloaded: List[str] = field(default_factory=list)
    deleted_local: List[str] = field(default_factory=list)
    deleted_remote: List[str] = field(default_factory=list)
    ignored_deletes: List[str] = field(default_factory=list)
    conflicts: List[Dict[str, str]] = field(default_factory=list)
    warnings: List[str] = field(default_factory=list)
    pending_retry: List[str] = field(default_factory=list)
    quarantined: List[str] = field(default_factory=list)
    quarantine_retry_after_ms: int = 0
    state_version: int = SYNC_STATE_VERSION
    deletion_sync_enabled: bool = field(default_factory=_deletion_sync_enabled)
    # Home 镜像基线重建轮次（e2b_home_sync）；旧会话镜像恒 False。
    baseline_rebuilt: bool = False

    def merge(self, other: "SyncResult") -> None:
        self.uploaded.extend(other.uploaded)
        self.downloaded.extend(other.downloaded)
        self.deleted_local.extend(other.deleted_local)
        self.deleted_remote.extend(other.deleted_remote)
        self.ignored_deletes.extend(other.ignored_deletes)
        self.conflicts.extend(other.conflicts)
        self.warnings.extend(other.warnings)
        self.pending_retry.extend(other.pending_retry)
        self.quarantined.extend(other.quarantined)
        self.baseline_rebuilt = self.baseline_rebuilt or other.baseline_rebuilt
        if other.quarantine_retry_after_ms:
            self.quarantine_retry_after_ms = (
                min(self.quarantine_retry_after_ms, other.quarantine_retry_after_ms)
                if self.quarantine_retry_after_ms
                else other.quarantine_retry_after_ms
            )

    def error_code(self) -> str:
        if self.conflicts:
            codes = {item.get("code", "") for item in self.conflicts}
            if "WORKSPACE_DELETE_CONFLICT" in codes:
                return "WORKSPACE_DELETE_CONFLICT"
            if "WORKSPACE_WRITE_CONFLICT" in codes:
                return "WORKSPACE_WRITE_CONFLICT"
        return "WORKSPACE_SYNC_FAILED"

    def to_workspace_sync(self) -> Dict[str, Any]:
        # warnings 也要能展示：ToolObservationFormatter 只在 status != "ok" 时打印。
        # 但 warnings 不是冲突：把「baseline 重建」这类提示升级成 conflict 会让
        # 调用方把成功执行判成失败并丢弃产物。冲突与提示必须分开。
        if self.conflicts:
            status = "conflict"
        elif self.warnings or self.pending_retry:
            status = "partial"
        else:
            status = "ok"
        payload: Dict[str, Any] = {
            "backend": self.backend,
            "status": status,
            "uploaded": list(dict.fromkeys(self.uploaded)),
            "downloaded": list(dict.fromkeys(self.downloaded)),
            "deletedLocal": list(dict.fromkeys(self.deleted_local)),
            "deletedRemote": list(dict.fromkeys(self.deleted_remote)),
            "ignoredDeletes": list(dict.fromkeys(self.ignored_deletes)),
            "conflicts": list(self.conflicts),
            "warnings": list(dict.fromkeys(self.warnings)),
            "stateVersion": self.state_version,
            "deletionSyncEnabled": self.deletion_sync_enabled,
        }
        if self.baseline_rebuilt:
            payload["baselineRebuilt"] = True
        if self.pending_retry:
            payload["pendingRetry"] = list(dict.fromkeys(self.pending_retry))
        if self.quarantined:
            payload["quarantined"] = list(dict.fromkeys(self.quarantined))
            payload["retryAfterMs"] = self.quarantine_retry_after_ms
        if self.conflicts:
            payload["errorCode"] = self.error_code()
        return payload


class WorkspaceSyncError(RuntimeError):
    def __init__(self, code: str, message: str, result: SyncResult | None = None):
        super().__init__(message)
        self.code = code
        self.result = result or SyncResult()


_MIRROR_LOCKS: Dict[str, threading.Lock] = {}
_MIRROR_LOCKS_GUARD = threading.Lock()
_MIRROR_LOCK_REL = ".cute/e2b-sync.lock"
_REPLACE_RETRY_DELAYS = (0.05, 0.15, 0.4, 1.0)


def _mirror_thread_lock(workspace: Path) -> threading.Lock:
    key = str(workspace)
    with _MIRROR_LOCKS_GUARD:
        lock = _MIRROR_LOCKS.get(key)
        if lock is None:
            lock = threading.Lock()
            _MIRROR_LOCKS[key] = lock
        return lock


@contextmanager
def mirror_lock(workspace: Path, timeout: float = 180.0):
    """同一个 workspace 的镜像串行执行；命令本身仍在远端并行。

    进程内用 threading.Lock（Windows 的字节锁在同一进程内可重入），
    跨进程再用文件锁兜底（cute-tool 多 worker 时必需）。
    """
    local = _mirror_thread_lock(workspace)
    if not local.acquire(timeout=timeout):
        raise WorkspaceSyncError(
            "WORKSPACE_SYNC_BUSY",
            f"workspace mirror lock not acquired within {timeout}s",
        )
    handle = None
    try:
        lock_path = workspace / _MIRROR_LOCK_REL
        lock_path.parent.mkdir(parents=True, exist_ok=True)
        handle = open(lock_path, "a+b")
        if os.name == "nt":
            import msvcrt

            if lock_path.stat().st_size == 0:
                handle.write(b"\0")
                handle.flush()
                os.fsync(handle.fileno())
            handle.seek(0)
            deadline = time.monotonic() + timeout
            while True:
                try:
                    msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
                    break
                except OSError:
                    if time.monotonic() >= deadline:
                        raise WorkspaceSyncError(
                            "WORKSPACE_SYNC_BUSY",
                            f"workspace mirror file lock busy for {timeout}s",
                        )
                    time.sleep(0.05)
        else:
            import fcntl

            deadline = time.monotonic() + timeout
            while True:
                try:
                    fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                    break
                except OSError:
                    if time.monotonic() >= deadline:
                        raise WorkspaceSyncError(
                            "WORKSPACE_SYNC_BUSY",
                            f"workspace mirror file lock busy for {timeout}s",
                        )
                    time.sleep(0.05)
        yield
    finally:
        if handle is not None:
            try:
                if os.name == "nt":
                    import msvcrt

                    handle.seek(0)
                    msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
                else:
                    import fcntl

                    fcntl.flock(handle.fileno(), fcntl.LOCK_UN)
            except OSError:
                pass
            finally:
                handle.close()
        local.release()


def _replace_with_retry(temp_name: str, target: Path) -> None:
    """Windows 上正在被读取的目标文件不能 replace；等一小会儿通常就过去了。"""
    for delay in (0.0,) + _REPLACE_RETRY_DELAYS:
        if delay:
            time.sleep(delay)
        if not os.path.exists(temp_name):
            return
        try:
            os.replace(temp_name, target)
            return
        except PermissionError:
            continue
    os.replace(temp_name, target)


def normalize_session_id(session_id: str) -> str:
    text = (session_id or "").strip()
    return safe_path_segment(text, label="session id") if text else "anonymous"


def session_remote_root(session_id: str, workdir: str | None = None) -> str:
    root = (workdir or get_e2b_workdir()).rstrip("/")
    remote_root = f"{root}/sessions/{normalize_session_id(session_id)}"
    if not e2b_remote_path_ok(remote_root):
        raise ValueError("session remote root is not a safe path")
    return remote_root


def fingerprint_path(workspace: Path) -> Path:
    return workspace / _FINGERPRINT_REL


def _normalise_rel(rel: Any) -> str:
    return str(rel or "").replace("\\", "/").strip("/")


def load_sync_state(workspace: Path) -> tuple[SyncState, bool, str]:
    """读取状态；返回 (state, usable, warning)。损坏/缺失时不推导删除。"""
    path = fingerprint_path(workspace)
    if not path.is_file():
        return SyncState(), False, ""
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except Exception as exc:
        return SyncState(), False, f"sync state is unreadable: {exc}"
    if not isinstance(raw, dict):
        return SyncState(), False, "sync state root is not an object"

    local: Dict[str, FileFingerprint] = {}
    raw_local = raw.get("local")
    if not isinstance(raw_local, dict):
        # v1 compatibility: files is the local baseline.
        raw_local = raw.get("files") or {}
    for rel, item in dict(raw_local).items():
        if not isinstance(item, dict):
            continue
        local[_normalise_rel(rel)] = FileFingerprint(
            size=int(item.get("size") or 0),
            mtime_ns=int(item.get("mtimeNs") or item.get("mtime_ns") or 0),
            sha256=str(item.get("sha256") or ""),
        )

    remote: Dict[str, Tuple[int, int]] = {}
    for rel, item in dict(raw.get("remote") or {}).items():
        if isinstance(item, dict):
            size = int(item.get("size") or 0)
            mtime_ns = int(item.get("mtimeNs") or item.get("mtime_ns") or 0)
        elif isinstance(item, (list, tuple)) and len(item) >= 2:
            size, mtime_ns = int(item[0]), int(item[1])
        else:
            continue
        remote[_normalise_rel(rel)] = (size, mtime_ns)

    failed: Dict[str, FailedSyncEntry] = {}
    for rel, item in dict(raw.get("failed") or {}).items():
        if not isinstance(item, dict):
            continue
        try:
            failed[_normalise_rel(rel)] = FailedSyncEntry(
                attempts=int(item.get("attempts") or 0),
                next_retry_at_ms=int(
                    item.get("nextRetryAtMs") or item.get("next_retry_at_ms") or 0
                ),
                code=str(item.get("code") or ""),
                message=str(item.get("message") or ""),
                remote_size=int(item.get("remoteSize") or item.get("remote_size") or 0),
                remote_mtime_ns=int(
                    item.get("remoteMtimeNs") or item.get("remote_mtime_ns") or 0
                ),
            )
        except (TypeError, ValueError):
            continue

    pending_empty = raw.get("pendingEmptyRemote")
    if not isinstance(pending_empty, dict):
        pending_empty = {}
    try:
        pending_empty_count = max(0, int(pending_empty.get("count") or 0))
    except (TypeError, ValueError):
        pending_empty_count = 0
    pending_empty_files = [
        _normalise_rel(rel)
        for rel in (pending_empty.get("files") or [])
        if _normalise_rel(rel)
    ]
    if not pending_empty_files:
        pending_empty_count = 0

    state = SyncState(
        version=int(raw.get("version") or 1),
        workspace_scope_id=str(raw.get("workspaceScopeId") or raw.get("workspace_scope_id") or ""),
        owner_key=str(raw.get("ownerKey") or raw.get("owner_key") or ""),
        sandbox_id=str(raw.get("sandboxId") or raw.get("sandbox_id") or ""),
        generation=int(raw.get("generation") or 0),
        local=local,
        remote=remote,
        failed=failed,
        last_run_id=str(raw.get("lastRunId") or raw.get("last_run_id") or ""),
        pending_empty_remote_count=pending_empty_count,
        pending_empty_remote_files=pending_empty_files,
    )
    return state, True, ""


def load_manifest(workspace: Path) -> SyncState:
    return load_sync_state(workspace)[0]


def save_manifest(workspace: Path, manifest: SyncState) -> None:
    path = fingerprint_path(workspace)
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "version": SYNC_STATE_VERSION,
        "workspaceScopeId": manifest.workspace_scope_id,
        "ownerKey": manifest.owner_key,
        "sandboxId": manifest.sandbox_id,
        "generation": manifest.generation,
        "local": {
            rel: {
                "size": item.size,
                "mtimeNs": item.mtime_ns,
                "sha256": item.sha256,
            }
            for rel, item in sorted(manifest.local.items())
        },
        "remote": {
            rel: {"size": signature[0], "mtimeNs": signature[1]}
            for rel, signature in sorted(manifest.remote.items())
        },
        "failed": {
            rel: {
                "attempts": item.attempts,
                "nextRetryAtMs": item.next_retry_at_ms,
                "code": item.code,
                "message": item.message,
                "remoteSize": item.remote_size,
                "remoteMtimeNs": item.remote_mtime_ns,
            }
            for rel, item in sorted(manifest.failed.items())
        },
        "lastRunId": manifest.last_run_id,
        "pendingEmptyRemote": {
            "count": manifest.pending_empty_remote_count,
            "files": list(manifest.pending_empty_remote_files),
        },
    }
    # 并发调用各自写自己的临时文件，最后原子替换；Windows 上目标被读时可能短暂占用。
    fd, temp_name = tempfile.mkstemp(
        prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)
    )
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(payload, handle, ensure_ascii=True, indent=2)
        for attempt in range(5):
            try:
                os.replace(temp_name, path)
                return
            except PermissionError:
                if attempt == 4:
                    raise
                time.sleep(0.01)
    finally:
        if os.path.exists(temp_name):
            try:
                os.unlink(temp_name)
            except OSError:
                pass


def merge_manifest(
    workspace: Path,
    *,
    local: Optional[Dict[str, FileFingerprint]] = None,
    remote: Optional[Dict[str, Tuple[int, int]]] = None,
    drop_local: Iterable[str] = (),
    drop_remote: Iterable[str] = (),
    expected_local: Optional[Dict[str, FileFingerprint]] = None,
    expected_remote: Optional[Dict[str, Tuple[int, int]]] = None,
    pending_retry: Iterable[str] = (),
    failed: Optional[Dict[str, FailedSyncEntry]] = None,
    drop_failed: Iterable[str] = (),
    scope: Optional[SyncState] = None,
    pending_empty_remote: Optional[Tuple[int, Iterable[str]]] = None,
) -> SyncState:
    """锁内重读-合并-保存，避免并行 reconcile 用旧快照互相覆盖。

    新增/更新按 key 合并；删除只有在锁内当前值仍等于锁外读到的旧值时才执行，
    否则说明另一个 reconcile 已经改过它，交给对方。
    """
    with mirror_lock(workspace):
        state, _, _ = load_sync_state(workspace)
        if scope is not None:
            state.version = SYNC_STATE_VERSION
            state.workspace_scope_id = scope.workspace_scope_id
            state.owner_key = scope.owner_key
            state.sandbox_id = scope.sandbox_id
            state.generation = scope.generation
        if local:
            state.local.update(local)
        if remote:
            state.remote.update(remote)
        for rel in drop_local:
            if expected_local is not None and rel in expected_local:
                current = state.local.get(rel)
                if current is not None and not _same_fingerprint(
                    current, expected_local[rel]
                ):
                    continue
            state.local.pop(rel, None)
        for rel in drop_remote:
            if expected_remote is not None and rel in expected_remote:
                if state.remote.get(rel) != expected_remote[rel]:
                    continue
            state.remote.pop(rel, None)
        if failed:
            state.failed.update(failed)
        for rel in drop_failed:
            state.failed.pop(rel, None)
        if pending_empty_remote is not None:
            count, files = pending_empty_remote
            state.pending_empty_remote_files = [
                _normalise_rel(rel) for rel in files if _normalise_rel(rel)
            ]
            state.pending_empty_remote_count = (
                max(0, int(count)) if state.pending_empty_remote_files else 0
            )
        for rel in pending_retry:
            # 回传失败的文件保留旧基线，下一轮仍会被识别为“远端有变化”并重试。
            if expected_remote is not None and rel in expected_remote:
                state.remote[rel] = expected_remote[rel]
            else:
                state.remote.pop(rel, None)
        save_manifest(workspace, state)
        return state


def file_sig(path: Path) -> Tuple[int, int]:
    st = path.stat()
    return int(st.st_size), int(
        getattr(st, "st_mtime_ns", int(st.st_mtime * 1_000_000_000))
    )


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def _file_fingerprint(path: Path, *, include_hash: bool = True) -> FileFingerprint:
    size, mtime_ns = file_sig(path)
    return FileFingerprint(
        size=size,
        mtime_ns=mtime_ns,
        sha256=file_sha256(path) if include_hash else "",
    )


def _max_file_bytes() -> int:
    raw = (os.getenv("E2B_SYNC_MAX_FILE_BYTES") or "").strip()
    try:
        return max(1, int(raw)) if raw else _DEFAULT_MAX_FILE_BYTES
    except ValueError:
        return _DEFAULT_MAX_FILE_BYTES


def _skip_oversized_remote(rel: str, size: int, result: "SyncResult") -> bool:
    """远端文件超过同步上限时只记 warning，不下载。

    下载成功也会在落盘时撞上限，把一次超大产物变成会话级同步失败；
    跳过并告知用户比让后续每次快照都失败更好。
    """
    limit = _max_file_bytes()
    if size <= limit:
        return False
    result.warnings.append(
        f"remote file {rel} is {size / (1024 * 1024):.1f} MB, over the "
        f"{limit / (1024 * 1024):.0f} MB sync limit; skipped download"
    )
    return True


def utf8_len(text: str) -> int:
    return len((text or "").encode("utf-8"))


def e2b_path_component_ok(name: str) -> bool:
    if not name or name in {".", ".."}:
        return False
    if utf8_len(name) > _E2B_MAX_NAME_BYTES:
        return False
    if "\x00" in name or "/" in name or "\\" in name:
        return False
    return True


def e2b_remote_path_ok(remote_path: str) -> bool:
    if not remote_path or utf8_len(remote_path) > _E2B_MAX_PATH_BYTES:
        return False
    normalized = remote_path.replace("\\", "/").strip()
    for part in normalized.split("/"):
        if not part or part == ".":
            continue
        if not e2b_path_component_ok(part):
            return False
    return True


def _is_safe_remote_relative_path(rel: Any) -> bool:
    text = str(rel)
    if not text or "\x00" in text or "\\" in text:
        return False
    if not _SAFE_REMOTE_RELATIVE_PATH.fullmatch(text):
        return False
    if any(part in {"", ".", ".."} for part in text.split("/")):
        return False
    return all(e2b_path_component_ok(part) for part in text.split("/"))


def should_skip_rel(rel: Path, *, skip_top: set[str] | None = None) -> bool:
    if not rel.parts:
        return True
    if skip_top and rel.parts[0] in skip_top:
        return True
    # code_execution rewrites this generated source before each sync. It is
    # execution state, not a workspace file, so it must not participate in
    # create/delete reconciliation.
    if rel.name in _SKIP_FILE_NAMES:
        return True
    for part in rel.parts:
        if part.startswith("."):
            return True
        if part in _SKIP_DIR_NAMES:
            return True
    return False


def scan_local_files(
    root: Path, *, skip_top: set[str] | None = None
) -> Dict[str, Path]:
    found: Dict[str, Path] = {}
    if not root.is_dir():
        return found
    resolved_root = root.resolve()
    for path in root.rglob("*"):
        if not path.is_file() or path.is_symlink():
            continue
        try:
            rel = path.resolve().relative_to(resolved_root)
        except ValueError:
            continue
        if should_skip_rel(rel, skip_top=skip_top):
            continue
        found[rel.as_posix()] = path
    return found


def snapshot_local_files(
    root: Path,
    *,
    skip_top: set[str] | None = None,
    include_hash: bool = False,
) -> Dict[str, FileFingerprint]:
    """记录本地文件指纹。

    默认只做 stat，不算 sha256；内容变更靠 size + mtime 判断。
    ``E2B_SYNC_HASH_ON_MISMATCH=true`` 恢复全量哈希严格模式。
    """
    snapshot: Dict[str, FileFingerprint] = {}
    limit = _max_file_bytes()
    compute_hash = include_hash or _hash_on_mismatch_enabled()
    for rel, path in scan_local_files(root, skip_top=skip_top).items():
        try:
            size, _ = file_sig(path)
            if size > limit:
                raise WorkspaceSyncError(
                    "WORKSPACE_FILE_TOO_LARGE",
                    f"workspace file {rel} is {size / (1024 * 1024):.1f} MB, "
                    f"over the {limit / (1024 * 1024):.0f} MB sync limit; "
                    "write a smaller file or split it, then retry",
                )
            snapshot[rel] = _file_fingerprint(path, include_hash=compute_hash)
        except WorkspaceSyncError:
            raise
        except OSError as exc:
            logger.warning("[e2b_sync] fingerprint {} failed: {}", path, exc)
    return snapshot


def mkdir_remote(sandbox: Any, remote_root: str) -> None:
    if not e2b_remote_path_ok(remote_root):
        raise ValueError("remote root is not a safe path")
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        raise RuntimeError("E2B sandbox does not support commands.run")
    result = run(
        f"mkdir -p {shlex.quote(remote_root)}/skills "
        f"{shlex.quote(remote_root)}/input "
        f"{shlex.quote(remote_root)}/output",
        timeout=30,
    )
    exit_code = getattr(result, "exit_code", None)
    if exit_code not in (None, 0) or getattr(result, "error", None):
        detail = " ".join(
            part.strip()
            for part in (
                str(getattr(result, "stdout", "") or ""),
                str(getattr(result, "stderr", "") or ""),
            )
            if part and part.strip()
        )
        raise RuntimeError(detail or f"E2B mkdir failed with exit code {exit_code}")


def run_remote_python(sandbox: Any, script: str, *, timeout: int = 60) -> str:
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        raise RuntimeError("E2B sandbox does not support commands.run")
    result = run(f"python -c {shlex.quote(script)}", timeout=timeout)
    exit_code = getattr(result, "exit_code", None)
    if exit_code not in (None, 0) or getattr(result, "error", None):
        detail = " ".join(
            part.strip()
            for part in (
                str(getattr(result, "stdout", "") or ""),
                str(getattr(result, "stderr", "") or ""),
            )
            if part and part.strip()
        )
        raise RuntimeError(
            detail or f"E2B Python CLI failed with exit code {exit_code}"
        )
    return str(getattr(result, "stdout", "") or "")


def write_files(sandbox: Any, files: list[dict[str, Any]], *, label: str) -> None:
    files_api = getattr(sandbox, "files", None)
    if files_api is None:
        raise RuntimeError("E2B sandbox has no files API")
    safe = [item for item in files if e2b_remote_path_ok(str(item.get("path") or ""))]
    if not safe:
        return
    write_e2b_files(files_api, safe, label=label)


def remove_remote_file(sandbox: Any, remote_path: str) -> None:
    if not e2b_remote_path_ok(remote_path):
        raise ValueError("remote path is not safe")
    files_api = getattr(sandbox, "files", None)
    remover = getattr(files_api, "remove", None) if files_api is not None else None
    if callable(remover):
        remover(remote_path)
        return
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        raise RuntimeError("E2B sandbox has no remote remove capability")
    result = run(f"rm -f {shlex.quote(remote_path)}", timeout=30)
    exit_code = getattr(result, "exit_code", None)
    if exit_code not in (None, 0) or getattr(result, "error", None):
        raise RuntimeError(f"E2B remove failed with exit code {exit_code}")


def snapshot_remote_files(
    sandbox: Any,
    remote_root: str,
    *,
    skip_top: Iterable[str] = ("input",),
    use_sync_scope: bool = False,
) -> Dict[str, Tuple[int, int]]:
    """全量远端快照：{相对路径: (size, mtime_ns)}。

    默认旧语义（任一段以点开头即跳过）供现行 SessionWorkspaceMirror
    使用，不切换调用方；``use_sync_scope=True`` 时改用全 Home
    黑名单谓词（home/sync_scope 注入远端脚本）：隐藏文件与
    ``.cute/artifacts`` 放行，密钥/依赖/编译产物/``.cute`` 临时区
    排除，目录级剪枝不进黑名单子树。阶段 4 Home 镜像用后者。
    """
    skip = list(skip_top)
    if use_sync_scope:
        # 延迟导入：旧路径不背 home 包的导入重量，也避免模块环。
        from cute_tool.home.sync_scope import remote_predicate_source

        script = f"""
import json
import os
from pathlib import Path
{remote_predicate_source()}
root = Path({remote_root!r})
skip_top = set({skip!r})
files = {{}}
if root.is_dir():
    for dirpath, dirnames, filenames in os.walk(root):
        rel_dir = Path(dirpath).relative_to(root)
        kept_dirs = []
        for dirname in dirnames:
            rel = (rel_dir / dirname).as_posix()
            if not rel_dir.parts and dirname in skip_top:
                continue
            if Path(dirpath, dirname).is_symlink():
                continue
            if not is_syncable_dir_rel(rel):
                continue
            kept_dirs.append(dirname)
        dirnames[:] = kept_dirs
        for filename in filenames:
            path = Path(dirpath, filename)
            if path.is_symlink() or not path.is_file():
                continue
            rel = (rel_dir / filename).as_posix()
            if not is_syncable_rel(rel):
                continue
            st = path.stat()
            files[rel] = [int(st.st_size), int(st.st_mtime_ns)]
print('__SESSION_SNAPSHOT__' + json.dumps(files, ensure_ascii=True))
"""
        stdout = run_remote_python(sandbox, script, timeout=60)
        return _parse_snapshot_stdout(stdout)
    script = f"""
import json
from pathlib import Path
root = Path({remote_root!r})
skip_top = set({skip!r})
skip_dirs = set({sorted(_SKIP_DIR_NAMES)!r})
skip_files = set({sorted(_SKIP_FILE_NAMES)!r})
files = {{}}
if root.is_dir():
    for path in root.rglob('*'):
        if not path.is_file() or path.is_symlink():
            continue
        try:
            rel = path.resolve().relative_to(root.resolve())
        except ValueError:
            continue
        parts = rel.parts
        if (
            not parts
            or parts[0] in skip_top
            or rel.name in skip_files
            or any(p.startswith('.') for p in parts)
        ):
            continue
        if any(p in skip_dirs for p in parts):
            continue
        st = path.stat()
        files[rel.as_posix()] = [int(st.st_size), int(st.st_mtime_ns)]
print('__SESSION_SNAPSHOT__' + json.dumps(files, ensure_ascii=True))
"""
    stdout = run_remote_python(sandbox, script, timeout=60)
    return _parse_snapshot_stdout(stdout)


def _parse_snapshot_stdout(stdout: str) -> Dict[str, Tuple[int, int]]:
    for line in reversed(stdout.splitlines()):
        for marker in (
            "__SESSION_SNAPSHOT__",
            "__BASH_WORKSPACE_SNAPSHOT__",
            "__SANDBOX_SNAPSHOT__",
        ):
            if marker in line:
                raw = json.loads(line.split(marker, 1)[1].strip() or "{}")
                return {str(k): (int(v[0]), int(v[1])) for k, v in raw.items()}
    raise RuntimeError("E2B workspace snapshot output was missing its marker")


def stat_remote_files(
    sandbox: Any,
    remote_root: str,
    rels: Iterable[str],
) -> Dict[str, Tuple[int, int]]:
    """定点 stat 远端已知相对路径：{rel: (size, mtime_ns)}。

    只 stat 给定清单（增量同步确认推送结果/冲突探测用），不扫
    全树。远端不存在、是目录或 symlink 的 rel 不出现在结果里；
    rel 形态非法（绝对/``..``/控制字符）直接抛 ValueError，
    不静默吞掉调用方的路径 bug。清单按 500 一批分发脚本，
    避免单条命令过长。
    """
    if not e2b_remote_path_ok(remote_root):
        raise ValueError("remote root is not a safe path")
    ordered: list[str] = []
    seen: set[str] = set()
    for rel in rels:
        text = str(rel)
        if not _is_safe_remote_relative_path(text):
            raise ValueError(f"unsafe remote relative path: {rel!r}")
        if text not in seen:
            seen.add(text)
            ordered.append(text)
    result: Dict[str, Tuple[int, int]] = {}
    for start in range(0, len(ordered), 500):
        chunk = ordered[start : start + 500]
        script = f"""
import json
from pathlib import Path
root = Path({remote_root!r})
rels = {chunk!r}
files = {{}}
for rel in rels:
    path = root.joinpath(*rel.split('/'))
    if path.is_symlink() or not path.is_file():
        continue
    st = path.stat()
    files[rel] = [int(st.st_size), int(st.st_mtime_ns)]
print('__SESSION_STAT__' + json.dumps(files, ensure_ascii=True))
"""
        stdout = run_remote_python(sandbox, script, timeout=60)
        for line in reversed(stdout.splitlines()):
            if "__SESSION_STAT__" in line:
                raw = json.loads(
                    line.split("__SESSION_STAT__", 1)[1].strip() or "{}"
                )
                for key, value in raw.items():
                    if str(key) in seen:
                        result[str(key)] = (int(value[0]), int(value[1]))
                break
        else:
            raise RuntimeError(
                "E2B workspace stat output was missing its marker"
            )
    return result


def _safe_local_path(workspace: Path, rel: str) -> Path:
    if not _is_safe_remote_relative_path(rel):
        raise WorkspaceSyncError("WORKSPACE_PATH_REJECTED", f"unsafe workspace path: {rel}")
    root = workspace.resolve()
    target = (root / rel).resolve()
    try:
        target.relative_to(root)
    except ValueError as exc:
        raise WorkspaceSyncError(
            "WORKSPACE_PATH_REJECTED", f"path escapes workspace: {rel}"
        ) from exc
    current = target
    while current != root:
        if current.is_symlink():
            raise WorkspaceSyncError(
                "WORKSPACE_PATH_REJECTED", f"symlink is not allowed: {rel}"
            )
        current = current.parent
    return target


def _open_remote_file_stream(
    sandbox: Any, remote_path: str, *, timeout: float = 300.0
) -> Any:
    files_api = getattr(sandbox, "files", None)
    if files_api is None:
        raise RuntimeError("E2B sandbox has no files API")
    try:
        stream = files_api.read(remote_path, format="stream", request_timeout=timeout)
    except TypeError:
        try:
            stream = files_api.read(remote_path, format="stream")
        except TypeError as exc:
            raise RuntimeError(
                "E2B files.read(format='stream') is required for workspace sync"
            ) from exc
    if stream is None:
        raise RuntimeError("E2B files.read(format='stream') returned no stream")
    return stream


def _iter_remote_stream(stream: Any):
    try:
        if isinstance(stream, (bytes, bytearray, memoryview)):
            yield bytes(stream)
            return
        if isinstance(stream, str):
            yield stream.encode("utf-8")
            return
        for chunk in stream:
            if not chunk:
                continue
            if isinstance(chunk, str):
                chunk = chunk.encode("utf-8")
            yield bytes(chunk)
    finally:
        close = getattr(stream, "close", None)
        if callable(close):
            close()


def _stream_remote_digest(
    sandbox: Any, remote_path: str, *, timeout: float = 300.0
) -> Tuple[int, str]:
    stream = _open_remote_file_stream(sandbox, remote_path, timeout=timeout)
    digest = hashlib.sha256()
    size = 0
    for chunk in _iter_remote_stream(stream):
        digest.update(chunk)
        size += len(chunk)
    return size, digest.hexdigest()


def download_remote_file_to_path(
    sandbox: Any,
    remote_path: str,
    target: Path,
    *,
    expected_size: Optional[int] = None,
    expected_hash: Optional[str] = None,
    max_bytes: Optional[int] = None,
    timeout: float = 300.0,
) -> Tuple[Path, int, str]:
    """把远端文件流式写入目标目录临时文件，校验通过后再原子替换。"""
    target = Path(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    if max_bytes is not None and expected_size is not None and int(expected_size) > max_bytes:
        # 落盘前就拒绝：沙箱里放个 3GB 文件时，不能先写满宿主磁盘再校验失败。
        raise ValueError(
            f"remote file too large for {remote_path}: "
            f"{expected_size} > {max_bytes} bytes"
        )
    fd, temp_name = tempfile.mkstemp(prefix=".cute-sync-", dir=str(target.parent))
    handle = None
    try:
        stream = _open_remote_file_stream(sandbox, remote_path, timeout=timeout)
        handle = os.fdopen(fd, "wb")
        fd = -1
        digest = hashlib.sha256()
        size = 0
        for chunk in _iter_remote_stream(stream):
            handle.write(chunk)
            digest.update(chunk)
            size += len(chunk)
            if max_bytes is not None and size > max_bytes:
                raise ValueError(
                    f"remote file too large for {remote_path}: "
                    f"exceeds {max_bytes} bytes"
                )
        handle.close()
        handle = None
        if expected_size is not None and size != int(expected_size):
            raise RuntimeError(
                f"remote file size mismatch for {remote_path}: "
                f"expected {expected_size}, got {size}"
            )
        actual_hash = digest.hexdigest()
        if expected_hash and actual_hash.lower() != str(expected_hash).lower():
            raise RuntimeError(
                f"remote file sha256 mismatch for {remote_path}"
            )
        _preserve_mode(temp_name, target)
        _replace_with_retry(temp_name, target)
        return target, size, actual_hash
    finally:
        if handle is not None:
            handle.close()
        if fd >= 0:
            try:
                os.close(fd)
            except OSError:
                pass
        if os.path.exists(temp_name):
            try:
                os.unlink(temp_name)
            except OSError:
                pass


def _preserve_mode(temp_path: str, target: Path) -> None:
    """让原子替换保留目标原有权限位。

    `mkstemp` 固定创建 0600，直接 `os.replace` 会把可执行脚本的执行位一并覆盖；
    目标不存在时退回 0644。Windows 没有 POSIX 位，直接跳过。
    """
    if os.name == "nt":
        return
    try:
        mode = stat.S_IMODE(target.stat().st_mode) if target.exists() else 0o644
        os.chmod(temp_path, mode)
    except OSError:
        pass


def _download_remote_file_to_workspace(
    sandbox: Any,
    remote_root: str,
    rel: str,
    workspace: Path,
    *,
    expected_size: Optional[int] = None,
    expected_hash: Optional[str] = None,
) -> Path:
    target = _safe_local_path(workspace, rel)
    path, _, _ = download_remote_file_to_path(
        sandbox,
        f"{remote_root}/{rel}",
        target,
        expected_size=expected_size,
        expected_hash=expected_hash,
    )
    return path


def _remote_matches_local(
    sandbox: Any,
    remote_root: str,
    workspace: Path,
    rel: str,
    fingerprint: Optional[FileFingerprint],
) -> bool:
    if fingerprint is None:
        return False
    try:
        local_path = _safe_local_path(workspace, rel)
        if not local_path.is_file():
            return False
        local_size, _ = file_sig(local_path)
        local_hash = file_sha256(local_path)
    except (OSError, WorkspaceSyncError):
        return False
    try:
        remote_size, remote_hash = _stream_remote_digest(
            sandbox, f"{remote_root}/{rel}"
        )
    except Exception:
        return False
    return local_size == remote_size == fingerprint.size and local_hash == remote_hash


def _remove_local_file(workspace: Path, rel: str) -> bool:
    target = _safe_local_path(workspace, rel)
    if not target.exists():
        return False
    if target.is_dir():
        raise WorkspaceSyncError(
            "WORKSPACE_PATH_REJECTED", f"expected file but found directory: {rel}"
        )
    target.unlink()
    root = workspace.resolve()
    parent = target.parent
    while parent != root:
        try:
            parent.rmdir()
        except OSError:
            break
        parent = parent.parent
    return True


def _reverse_managed(rel: str) -> bool:
    return (
        rel != SKILLS_DIR
        and not rel.startswith(f"{SKILLS_DIR}/")
        and not rel.startswith("input/")
    )


def _conflict(rel: str, code: str, message: str) -> Dict[str, str]:
    return {"path": rel, "code": code, "message": message}


def _quarantine_skip(
    state: SyncState,
    result: SyncResult,
    rel: str,
    signature: Optional[Tuple[int, int]],
) -> bool:
    """隔离期内返回 True 并明确报出；指纹变化/强制重试/到期则放行。

    放行时保留记录：若这次又失败，attempts 在原有基础上继续累加，
    退避随之升级；成功则由调用方清除。
    """
    entry = state.failed.get(rel)
    if entry is None:
        return False
    if signature is not None and (entry.remote_size, entry.remote_mtime_ns) != signature:
        # 远端内容已变，旧失败记录作废，立即按新内容重试。
        state.failed.pop(rel, None)
        return False
    if _force_retry_enabled():
        return False
    remaining_ms = entry.next_retry_at_ms - _now_ms()
    if remaining_ms <= 0:
        return False
    result.quarantined.append(rel)
    if rel not in result.pending_retry:
        result.pending_retry.append(rel)
    if not result.quarantine_retry_after_ms or remaining_ms < result.quarantine_retry_after_ms:
        result.quarantine_retry_after_ms = remaining_ms
    result.warnings.append(
        f"quarantined {rel}: sync failed {entry.attempts} times "
        f"({entry.message or entry.code or 'unknown error'}); "
        f"skipping retry for {remaining_ms // 1000}s"
    )
    return True


def _record_sync_failure(
    state: SyncState,
    result: SyncResult,
    rel: str,
    exc: BaseException,
    signature: Optional[Tuple[int, int]],
    *,
    label: str,
) -> None:
    """记录一次文件级同步失败；达到阈值后进入隔离退避。"""
    entry = state.failed.get(rel)
    if entry is None or (
        signature is not None
        and (entry.remote_size, entry.remote_mtime_ns) != signature
    ):
        entry = FailedSyncEntry()
    entry.attempts += 1
    entry.code = getattr(exc, "code", "") or "WORKSPACE_SYNC_FAILED"
    entry.message = str(exc)
    if signature is not None:
        entry.remote_size, entry.remote_mtime_ns = signature
    backoff_ms = _quarantine_backoff_ms(entry.attempts)
    entry.next_retry_at_ms = _now_ms() + backoff_ms if backoff_ms else 0
    state.failed[rel] = entry
    if rel not in result.pending_retry:
        result.pending_retry.append(rel)
    if backoff_ms:
        result.quarantined.append(rel)
        if (
            not result.quarantine_retry_after_ms
            or backoff_ms < result.quarantine_retry_after_ms
        ):
            result.quarantine_retry_after_ms = backoff_ms
        result.warnings.append(
            f"{label} {rel}: {exc} "
            f"(attempt {entry.attempts}, quarantined for {backoff_ms // 1000}s)"
        )
    else:
        result.warnings.append(f"{label} {rel}: {exc} (attempt {entry.attempts})")


def _clear_sync_failure(state: SyncState, rel: str) -> None:
    state.failed.pop(rel, None)


class SessionWorkspaceMirror:
    """一次 bash/code_execution 调用的统一工作区镜像编排。"""

    def __init__(
        self,
        sandbox: Any,
        workspace: Path,
        session_id: str,
        *,
        owner_key: str,
        sandbox_id: str,
        generation: int,
    ):
        self.sandbox = sandbox
        self.workspace = workspace.resolve()
        self.session_id = normalize_session_id(session_id)
        self.workspace_scope_id = self.session_id
        self.owner_key = owner_key
        self.sandbox_id = sandbox_id
        self.generation = generation
        self.remote_root = session_remote_root(self.session_id)
        self._state = SyncState()
        self._baseline_local: Dict[str, FileFingerprint] = {}
        self._baseline_remote: Dict[str, Tuple[int, int]] = {}
        self._reconciled = False

    def reconcile(self, deletion_sync: bool = True) -> SyncResult:
        mkdir_remote(self.sandbox, self.remote_root)
        result = SyncResult(
            deletion_sync_enabled=deletion_sync and _deletion_sync_enabled()
        )
        state, usable, warning = load_sync_state(self.workspace)
        baseline_rebuilt = False
        if usable and not state.workspace_scope_id:
            usable = False
            baseline_rebuilt = True
            result.deletion_sync_enabled = False
            result.warnings.append(
                "sync state has no workspace scope; baseline rebuilt without deletion sync"
            )
        if (
            usable
            and state.workspace_scope_id
            and state.workspace_scope_id != self.workspace_scope_id
        ):
            usable = False
            baseline_rebuilt = True
            result.deletion_sync_enabled = False
            result.warnings.append(
                "workspace scope changed; baseline rebuilt without deletion sync"
            )
        previous_local = dict(state.local)
        previous_remote = dict(state.remote)
        previous_failed = dict(state.failed)
        if warning:
            result.warnings.append(warning)
        if usable and state.local and not state.remote:
            # 本地有基线但远端基线为空，说明上一次上传从未真正建立远端快照。
            # 这种状态不能用来推断删除，必须按“基线不可信”重建。
            usable = False
            baseline_rebuilt = True
            result.deletion_sync_enabled = False
            result.warnings.append(
                "sync state has no remote baseline; baseline rebuilt without deletion sync"
            )
        if state.owner_key and state.owner_key != self.owner_key:
            usable = False
            result.warnings.append("sync owner changed; baseline rebuilt")
        if state.sandbox_id and (
            state.sandbox_id != self.sandbox_id
            or state.generation != self.generation
        ):
            usable = False
            result.warnings.append("sandbox generation changed; baseline rebuilt")

        local_before = self._snapshot_local(result)
        remote_before = snapshot_remote_files(
            self.sandbox, self.remote_root, skip_top=(SKILLS_DIR,)
        )
        local_current = local_before
        remote_current = remote_before

        # 上一轮 apply 记下的整树空快照待确认：本轮 reconcile 的远端快照就是
        # 第二次检查。仍空 = 合法删光确认（下面 recover 正常删本地）；
        # 已恢复非空 = 瞬时故障，取消待确认删除；删除同步被并发延后时保留
        # pending 且不把待删文件回推远端（回推会把删除意图抹掉）。
        push_exclude: set[str] = set()
        if usable and state.pending_empty_remote_count > 0:
            pending_files = list(state.pending_empty_remote_files)
            managed_remote_before = [
                rel for rel in remote_before if _reverse_managed(rel)
            ]
            if managed_remote_before:
                result.warnings.append(
                    "remote workspace snapshot recovered (no longer empty); "
                    f"cancelled pending full-tree deletion for "
                    f"{len(pending_files)} managed files"
                )
                state.pending_empty_remote_count = 0
                state.pending_empty_remote_files = []
            elif result.deletion_sync_enabled:
                result.warnings.append(
                    "remote workspace snapshot stayed empty on 2 consecutive "
                    f"checks; confirmed full-tree deletion of "
                    f"{len(pending_files)} managed files and applying it locally"
                )
                state.pending_empty_remote_count = 0
                state.pending_empty_remote_files = []
            else:
                push_exclude = set(pending_files)
                result.pending_retry.extend(pending_files)
                result.warnings.append(
                    "remote workspace snapshot is still empty "
                    f"({len(pending_files)} managed files missing, check 1/2) "
                    "but deletion sync is deferred by concurrent calls; local "
                    "files kept as pending_retry. Run one more command after "
                    "the concurrent calls finish to confirm the deletion, or "
                    "the files reappearing cancels it."
                )

        if usable:
            self._recover_remote_changes(state, local_before, remote_before, result)
            if result.downloaded or result.deleted_local:
                local_current = self._snapshot_local(result)
            self._delete_remote_for_local_deletes(
                state, local_current, remote_before, result
            )
            if result.deleted_remote:
                remote_current = snapshot_remote_files(
                    self.sandbox, self.remote_root, skip_top=(SKILLS_DIR,)
                )

        state.version = SYNC_STATE_VERSION
        state.workspace_scope_id = self.workspace_scope_id
        state.owner_key = self.owner_key
        state.sandbox_id = self.sandbox_id
        state.generation = self.generation
        if not usable:
            state.local = {}
            state.remote = {}
            state.failed = {}
            state.pending_empty_remote_count = 0
            state.pending_empty_remote_files = []
        if result.deletion_sync_enabled is False and not baseline_rebuilt:
            # 跨 scope / 显式禁用时保留旧基线，避免下一次调用把缺失项当成删除意图。
            for rel, fingerprint in previous_local.items():
                if rel not in local_current and not rel.startswith(f"{SKILLS_DIR}/"):
                    local_current[rel] = fingerprint
            for rel, signature in previous_remote.items():
                if rel not in remote_current and not rel.startswith(f"{SKILLS_DIR}/"):
                    remote_current[rel] = signature

        try:
            self._push_local_changes(
                state, local_current, remote_current, result, exclude=push_exclude
            )
        except WorkspaceSyncError:
            # 推送失败也不能丢隔离记录，否则坏文件下一轮又全速重试。
            try:
                merge_manifest(
                    self.workspace,
                    failed=dict(state.failed),
                    drop_failed=[rel for rel in previous_failed if rel not in state.failed],
                )
            except Exception:
                pass
            raise
        if result.uploaded:
            remote_current = snapshot_remote_files(
                self.sandbox, self.remote_root, skip_top=(SKILLS_DIR,)
            )
            missing_uploads = [
                rel
                for rel in result.uploaded
                if _reverse_managed(rel) and rel not in remote_current
            ]
            if missing_uploads:
                raise WorkspaceSyncError(
                    "WORKSPACE_SYNC_FAILED",
                    "remote workspace snapshot does not expose "
                    f"{len(missing_uploads)} uploaded baseline files; "
                    "refusing to save an incomplete baseline",
                    result,
                )

        self._baseline_local = local_current
        self._baseline_remote = remote_current
        skill_state = {
            rel: fingerprint
            for rel, fingerprint in state.local.items()
            if rel == SKILLS_DIR or rel.startswith(f"{SKILLS_DIR}/")
        }
        state.local = dict(self._baseline_local)
        state.local.update(skill_state)
        state.remote = dict(self._baseline_remote)
        if not result.deletion_sync_enabled and not baseline_rebuilt:
            # 删除判断延后到收尾：保留消失项，否则最后一次 reconcile 看不到删除意图。
            for rel, fingerprint in previous_local.items():
                if rel not in state.local and not rel.startswith(f"{SKILLS_DIR}/"):
                    state.local[rel] = fingerprint
            for rel, signature in previous_remote.items():
                if rel not in state.remote and not rel.startswith(f"{SKILLS_DIR}/"):
                    state.remote[rel] = signature
        state = merge_manifest(
            self.workspace,
            local=dict(state.local),
            remote=dict(state.remote),
            drop_local=[
                rel for rel in previous_local if rel not in state.local
            ],
            drop_remote=[
                rel for rel in previous_remote if rel not in state.remote
            ],
            expected_local=previous_local,
            expected_remote=previous_remote,
            pending_retry=result.pending_retry,
            failed=dict(state.failed),
            drop_failed=[rel for rel in previous_failed if rel not in state.failed],
            scope=state,
            pending_empty_remote=(
                state.pending_empty_remote_count,
                list(state.pending_empty_remote_files),
            ),
        )
        self._state = state
        self._reconciled = True
        return result

    def _snapshot_local(self, result: SyncResult) -> Dict[str, FileFingerprint]:
        try:
            return snapshot_local_files(self.workspace, skip_top={SKILLS_DIR})
        except WorkspaceSyncError as exc:
            raise WorkspaceSyncError(exc.code, str(exc), result) from exc

    def snapshot_remote(self) -> Dict[str, Tuple[int, int]]:
        return snapshot_remote_files(
            self.sandbox, self.remote_root, skip_top=(SKILLS_DIR,)
        )

    def apply_remote_changes(
        self,
        before_remote: Optional[Dict[str, Tuple[int, int]]] = None,
        *,
        produced_paths: Optional[List[Path]] = None,
        deletion_sync: bool = True,
    ) -> SyncResult:
        if not self._reconciled:
            raise WorkspaceSyncError(
                "WORKSPACE_STATE_INCONSISTENT",
                "workspace mirror reconcile must run before execution",
            )
        result = SyncResult(
            deletion_sync_enabled=deletion_sync and _deletion_sync_enabled()
        )
        previous_local = dict(self._state.local)
        previous_remote = dict(self._state.remote)
        previous_failed = dict(self._state.failed)
        before = before_remote if before_remote is not None else self._baseline_remote
        after_remote = self.snapshot_remote()
        local_before = self._baseline_local
        local_after = self._snapshot_local(result)
        managed_before = [rel for rel in before if _reverse_managed(rel)]
        managed_after = [rel for rel in after_remote if _reverse_managed(rel)]
        pending_files = list(self._state.pending_empty_remote_files)
        pending_count = self._state.pending_empty_remote_count
        # 并发延后时 before 快照可能已经是空的，此时以落盘的 pending 清单
        # 为准判断整树空；普通路径以执行前快照为准。
        full_tree_candidates = sorted(
            set(managed_before) | (set(pending_files) if pending_count else set())
        )
        confirmed_full_tree_delete: set[str] = set()
        if (
            result.deletion_sync_enabled
            and len(full_tree_candidates) > 1
            and not managed_after
            and local_before
            and local_after
        ):
            # 远端整棵树突然不可见时，无法区分“用户删光了文件”和
            # “挂载/沙箱快照故障”。第一次只降级为 partial + pending_retry：
            # 本地文件保留、baseline 不动、pending 落盘；连续第二次空快照
            # （下一次命令的 reconcile 或再次 apply）才确认合法删光；
            # 中途远端恢复非空则取消。不能再用 WORKSPACE_SYNC_FAILED
            # 失败关闭——合法删光会永远卡死、没有逃生通道。
            same_pending = pending_count > 0 and set(pending_files) == set(
                full_tree_candidates
            )
            if same_pending:
                confirmed_full_tree_delete = set(full_tree_candidates)
                result.warnings.append(
                    "remote workspace snapshot stayed empty on 2 consecutive "
                    f"checks; confirmed full-tree deletion of "
                    f"{len(full_tree_candidates)} managed files and applying "
                    "it locally"
                )
                self._state.pending_empty_remote_count = 0
                self._state.pending_empty_remote_files = []
            else:
                self._state.pending_empty_remote_count = 1
                self._state.pending_empty_remote_files = list(full_tree_candidates)
                result.pending_retry.extend(full_tree_candidates)
                result.warnings.append(
                    "remote workspace snapshot became empty after execution "
                    f"({len(full_tree_candidates)} managed files missing, "
                    "check 1/2); local files kept and marked pending_retry "
                    "instead of inferring a full-tree deletion. If you "
                    "intentionally deleted everything, run one more command "
                    "(for example `true`) in this workspace to confirm the "
                    "deletion; if this was a transient sandbox/mount fault, "
                    "the files reappearing on the next run cancels the "
                    "pending deletion."
                )
                try:
                    merge_manifest(
                        self.workspace,
                        pending_empty_remote=(1, list(full_tree_candidates)),
                    )
                except Exception:
                    # 落盘失败时内存态仍保留计数；下一次 reconcile 的空
                    # 快照本身也会走 recover 删除，不会永久卡死。
                    pass
                return result
        elif pending_count > 0 and managed_after:
            # 瞬时空快照恢复：取消待确认删除，本地文件原样保留。
            result.warnings.append(
                "remote workspace snapshot recovered (no longer empty); "
                f"cancelled pending full-tree deletion for "
                f"{len(pending_files)} managed files"
            )
            self._state.pending_empty_remote_count = 0
            self._state.pending_empty_remote_files = []

        for rel, signature in sorted(after_remote.items()):
            if before.get(rel) == signature:
                continue
            if (
                rel.startswith("input/")
                or rel == SKILLS_DIR
                or rel.startswith(f"{SKILLS_DIR}/")
            ):
                continue
            if not _same_fingerprint(local_after.get(rel), local_before.get(rel)):
                if _remote_matches_local(
                    self.sandbox,
                    self.remote_root,
                    self.workspace,
                    rel,
                    local_after.get(rel),
                ):
                    continue
                local_deleted = (
                    local_after.get(rel) is None
                    and local_before.get(rel) is not None
                )
                if local_deleted:
                    result.warnings.append(
                        f"remote changed {rel} after local deletion; kept local deletion"
                    )
                    continue
                result.conflicts.append(
                    _conflict(
                        rel,
                        "WORKSPACE_WRITE_CONFLICT",
                        "local and remote both changed; neither side was overwritten",
                    )
                )
                continue
            if _skip_oversized_remote(rel, signature[0], result):
                continue
            if _quarantine_skip(self._state, result, rel, signature):
                continue
            try:
                local_path = _download_remote_file_to_workspace(
                    self.sandbox,
                    self.remote_root,
                    rel,
                    self.workspace,
                    expected_size=signature[0],
                )
                result.downloaded.append(rel)
                _clear_sync_failure(self._state, rel)
                if produced_paths is not None:
                    produced_paths.append(local_path)
            except WorkspaceSyncError:
                raise
            except Exception as exc:
                _record_sync_failure(
                    self._state, result, rel, exc, signature, label="download pending"
                )

        for rel in sorted(
            (set(before) - set(after_remote)) | confirmed_full_tree_delete
        ):
            if not _is_safe_remote_relative_path(rel):
                raise WorkspaceSyncError(
                    "WORKSPACE_PATH_REJECTED",
                    f"unsafe workspace path: {rel}",
                    result,
                )
            if (
                rel.startswith("input/")
                or rel == SKILLS_DIR
                or rel.startswith(f"{SKILLS_DIR}/")
            ):
                result.ignored_deletes.append(rel)
                continue
            if not result.deletion_sync_enabled:
                result.ignored_deletes.append(rel)
                continue
            current = local_after.get(rel)
            baseline = local_before.get(rel)
            if current is None:
                continue
            if not _same_fingerprint(current, baseline):
                result.conflicts.append(
                    _conflict(
                        rel,
                        "WORKSPACE_DELETE_CONFLICT",
                        "remote deleted a file that changed locally",
                    )
                )
                continue
            if _quarantine_skip(self._state, result, rel, before.get(rel)):
                continue
            try:
                if _remove_local_file(self.workspace, rel):
                    result.deleted_local.append(rel)
                _clear_sync_failure(self._state, rel)
            except WorkspaceSyncError:
                raise
            except Exception as exc:
                _record_sync_failure(
                    self._state,
                    result,
                    rel,
                    exc,
                    before.get(rel),
                    label="local delete pending",
                )

        if result.conflicts:
            # 冲突轮次也要落隔离记录，否则坏文件下一轮又全速重试。
            try:
                merge_manifest(
                    self.workspace,
                    failed=dict(self._state.failed),
                    drop_failed=[
                        rel for rel in previous_failed if rel not in self._state.failed
                    ],
                    pending_empty_remote=(
                        self._state.pending_empty_remote_count,
                        list(self._state.pending_empty_remote_files),
                    ),
                )
            except Exception:
                pass
            return result

        final_local = self._snapshot_local(result)
        state = self._state
        skill_state = {
            rel: fingerprint
            for rel, fingerprint in state.local.items()
            if rel == SKILLS_DIR or rel.startswith(f"{SKILLS_DIR}/")
        }
        state.local = dict(final_local)
        state.local.update(skill_state)
        state.remote = dict(after_remote)
        for rel in result.pending_retry:
            if rel in previous_remote:
                state.remote[rel] = previous_remote[rel]
            else:
                state.remote.pop(rel, None)
        if not result.deletion_sync_enabled:
            for rel, fingerprint in previous_local.items():
                if rel not in state.local and not rel.startswith(f"{SKILLS_DIR}/"):
                    state.local[rel] = fingerprint
            for rel, signature in previous_remote.items():
                if rel not in state.remote and not rel.startswith(f"{SKILLS_DIR}/"):
                    state.remote[rel] = signature
        if not final_local:
            state.pending_empty_remote_count = 0
            state.pending_empty_remote_files = []
        state = merge_manifest(
            self.workspace,
            local=dict(state.local),
            remote=dict(state.remote),
            drop_local=[
                rel for rel in previous_local if rel not in state.local
            ],
            drop_remote=[
                rel for rel in previous_remote if rel not in state.remote
            ],
            expected_local=previous_local,
            expected_remote=previous_remote,
            pending_retry=result.pending_retry,
            failed=dict(state.failed),
            drop_failed=[rel for rel in previous_failed if rel not in state.failed],
            scope=state,
            pending_empty_remote=(
                state.pending_empty_remote_count,
                list(state.pending_empty_remote_files),
            ),
        )
        self._baseline_local = final_local
        self._baseline_remote = after_remote
        return result

    def local_state(self) -> Dict[str, FileFingerprint]:
        return dict(self._state.local)

    def _recover_remote_changes(
        self,
        state: SyncState,
        local: Dict[str, FileFingerprint],
        remote: Dict[str, Tuple[int, int]],
        result: SyncResult,
    ) -> None:
        baseline_remote_map = dict(state.remote)
        previous_failed = dict(state.failed)
        for rel, signature in sorted(remote.items()):
            if rel.startswith("input/") or rel.startswith(f"{SKILLS_DIR}/"):
                continue
            baseline_remote = state.remote.get(rel)
            if baseline_remote == signature:
                continue
            current_local = local.get(rel)
            baseline_local = state.local.get(rel)
            if baseline_remote is None and current_local is None:
                if _skip_oversized_remote(rel, signature[0], result):
                    continue
                if _quarantine_skip(state, result, rel, signature):
                    continue
                try:
                    _download_remote_file_to_workspace(
                        self.sandbox,
                        self.remote_root,
                        rel,
                        self.workspace,
                        expected_size=signature[0],
                    )
                    result.downloaded.append(rel)
                    _clear_sync_failure(state, rel)
                except WorkspaceSyncError as exc:
                    _record_sync_failure(
                        state, result, rel, exc, signature,
                        label="recovery download pending",
                    )
                    result.conflicts.append(_conflict(rel, exc.code, str(exc)))
                except Exception as exc:
                    _record_sync_failure(
                        state, result, rel, exc, signature,
                        label="recovery download pending",
                    )
                continue
            if current_local is None and baseline_local is not None:
                result.conflicts.append(
                    _conflict(
                        rel,
                        "WORKSPACE_DELETE_CONFLICT",
                        "remote changed after local deletion",
                    )
                )
                continue
            if not _same_fingerprint(current_local, baseline_local):
                if _remote_matches_local(
                    self.sandbox,
                    self.remote_root,
                    self.workspace,
                    rel,
                    current_local,
                ):
                    if current_local is not None:
                        state.local[rel] = current_local
                    continue
                result.conflicts.append(
                    _conflict(
                        rel,
                        "WORKSPACE_WRITE_CONFLICT",
                        "remote changed before reconcile while local also changed",
                    )
                )
                continue
            if _skip_oversized_remote(rel, signature[0], result):
                continue
            if _quarantine_skip(state, result, rel, signature):
                continue
            try:
                _download_remote_file_to_workspace(
                    self.sandbox,
                    self.remote_root,
                    rel,
                    self.workspace,
                    expected_size=signature[0],
                )
                result.downloaded.append(rel)
                _clear_sync_failure(state, rel)
            except WorkspaceSyncError as exc:
                _record_sync_failure(
                    state, result, rel, exc, signature,
                    label="recovery download pending",
                )
                result.conflicts.append(_conflict(rel, exc.code, str(exc)))
            except Exception as exc:
                _record_sync_failure(
                    state, result, rel, exc, signature,
                    label="recovery download pending",
                )

        for rel in sorted(set(state.remote) - set(remote)):
            if not _reverse_managed(rel):
                result.ignored_deletes.append(rel)
                continue
            if not result.deletion_sync_enabled:
                result.ignored_deletes.append(rel)
                continue
            current_local = local.get(rel)
            baseline_local = state.local.get(rel)
            if current_local is None:
                continue
            if not _same_fingerprint(current_local, baseline_local):
                result.conflicts.append(
                    _conflict(
                        rel,
                        "WORKSPACE_DELETE_CONFLICT",
                        "remote deleted while local changed",
                    )
                )
                continue
            if _quarantine_skip(state, result, rel, state.remote.get(rel)):
                continue
            try:
                if _remove_local_file(self.workspace, rel):
                    result.deleted_local.append(rel)
                _clear_sync_failure(state, rel)
            except WorkspaceSyncError as exc:
                _record_sync_failure(
                    state, result, rel, exc, state.remote.get(rel),
                    label="recovery delete pending",
                )
                result.conflicts.append(_conflict(rel, exc.code, str(exc)))
            except Exception as exc:
                _record_sync_failure(
                    state, result, rel, exc, state.remote.get(rel),
                    label="recovery delete pending",
                )

        if result.conflicts:
            # 冲突抛错前先落隔离记录，否则坏文件下一轮又全速重试。
            try:
                merge_manifest(
                    self.workspace,
                    failed=dict(state.failed),
                    drop_failed=[rel for rel in previous_failed if rel not in state.failed],
                )
            except Exception:
                pass
            raise WorkspaceSyncError(
                result.error_code(),
                "workspace recovery found conflicting local and remote changes",
                result,
            )
        state.remote = dict(remote)
        for rel in result.pending_retry:
            if rel in baseline_remote_map:
                state.remote[rel] = baseline_remote_map[rel]
            else:
                state.remote.pop(rel, None)

    def _delete_remote_for_local_deletes(
        self,
        state: SyncState,
        local: Dict[str, FileFingerprint],
        remote: Dict[str, Tuple[int, int]],
        result: SyncResult,
    ) -> None:
        if not result.deletion_sync_enabled:
            return
        for rel in sorted(set(state.local) - set(local)):
            if rel == SKILLS_DIR or rel.startswith(f"{SKILLS_DIR}/"):
                continue
            if rel not in remote:
                continue
            try:
                remove_remote_file(self.sandbox, f"{self.remote_root}/{rel}")
                result.deleted_remote.append(rel)
            except Exception as exc:
                raise WorkspaceSyncError(
                    "WORKSPACE_SYNC_FAILED",
                    f"failed to delete remote file {rel}: {exc}",
                    result,
                ) from exc

    def _push_local_changes(
        self,
        state: SyncState,
        local: Dict[str, FileFingerprint],
        remote: Dict[str, Tuple[int, int]],
        result: SyncResult,
        exclude: set[str] | None = None,
    ) -> None:
        batch: list[dict[str, Any]] = []
        staged: Dict[str, FileFingerprint] = {}
        for rel, fingerprint in sorted(local.items()):
            if exclude and rel in exclude:
                # 整树空快照待确认期间不回推：回推会抹掉删除意图，
                # 也会掩盖挂载/沙箱故障信号。
                continue
            if (
                rel in state.local
                and _same_fingerprint(state.local[rel], fingerprint)
                and rel in remote
            ):
                continue
            path = self.workspace / rel
            remote_path = f"{self.remote_root}/{rel}"
            if not e2b_remote_path_ok(remote_path):
                result.conflicts.append(
                    _conflict(
                        rel,
                        "WORKSPACE_PATH_REJECTED",
                        "remote path is not safe",
                    )
                )
                continue
            if rel not in state.local and rel in remote:
                if _quarantine_skip(state, result, rel, remote.get(rel)):
                    continue
                # manifest 不可用时不能全量回推：远端已有且内容不同，说明本地可能是旧版本。
                try:
                    local_size, _ = file_sig(path)
                    local_hash = file_sha256(path)
                    remote_size, remote_hash = _stream_remote_digest(
                        self.sandbox, remote_path
                    )
                    same = local_size == remote_size and local_hash == remote_hash
                except Exception as exc:
                    _record_sync_failure(
                        state, result, rel, exc, remote.get(rel),
                        label="skip upload, compare failed",
                    )
                    continue
                if not same:
                    result.warnings.append(
                        f"skip upload {rel}: remote differs and manifest has no baseline"
                    )
                    continue
            batch.append({"path": remote_path, "data": local_upload_data(path)})
            staged[rel] = fingerprint
            result.uploaded.append(rel)
            if len(batch) >= 32:
                write_files(self.sandbox, batch, label="session_sync")
                state.local.update(staged)
                for staged_rel in staged:
                    _clear_sync_failure(state, staged_rel)
                batch = []
                staged = {}
        if batch:
            write_files(self.sandbox, batch, label="session_sync")
            state.local.update(staged)
            for staged_rel in staged:
                _clear_sync_failure(state, staged_rel)

        if result.conflicts:
            raise WorkspaceSyncError(
                result.error_code(), "workspace push rejected unsafe paths", result
            )


def push_workspace(
    sandbox: Any,
    workspace: Path,
    session_id: str,
    *,
    owner_key: str,
    sandbox_id: str,
    generation: int,
    extra_files: Optional[Dict[str, Path]] = None,
) -> Tuple[int, int, int, SyncState]:
    """兼容入口：用统一镜像层完成一次本地 -> 远端 reconcile。"""
    if extra_files:
        for rel, source in extra_files.items():
            target = workspace / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)
    mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        session_id,
        owner_key=owner_key,
        sandbox_id=sandbox_id,
        generation=generation,
    )
    result = mirror.reconcile()
    return (
        len(result.uploaded),
        0,
        len(result.deleted_remote),
        mirror._state,
    )


def record_uploaded(
    workspace: Path,
    rel: str,
    path: Path,
    *,
    owner_key: str,
    sandbox_id: str,
    generation: int,
) -> None:
    manifest = load_manifest(workspace)
    manifest.version = SYNC_STATE_VERSION
    manifest.owner_key = owner_key
    manifest.sandbox_id = sandbox_id
    manifest.generation = generation
    manifest.local[_normalise_rel(rel)] = _file_fingerprint(path, include_hash=False)
    save_manifest(workspace, manifest)


def download_changed_files(
    sandbox: Any,
    remote_root: str,
    workspace: Path,
    before: Dict[str, Tuple[int, int]],
    produced_paths: Optional[List[Path]] = None,
    *,
    skip_top: Iterable[str] = ("input", SKILLS_DIR),
) -> List[str]:
    """兼容旧入口：只下载新增/修改文件；删除同步由 mirror 负责。"""
    after = snapshot_remote_files(sandbox, remote_root, skip_top=skip_top)
    if getattr(sandbox, "files", None) is None:
        return []
    changed_rels: List[str] = []
    for rel, signature in sorted(after.items()):
        if before.get(rel) == signature:
            continue
        try:
            local_path = _download_remote_file_to_workspace(
                sandbox,
                remote_root,
                rel,
                workspace,
                expected_size=signature[0],
            )
            if produced_paths is not None:
                produced_paths.append(local_path)
            changed_rels.append(rel)
        except Exception as exc:
            logger.warning("[e2b_sync] download {} failed: {}", rel, exc)
    return changed_rels
