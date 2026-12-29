# -*- coding: utf-8 -*-
"""E2B 同步共享原语：SyncResult、远端快照/stat、文件下载。

共享 Home 增量同步在 ``e2b_home_sync``；旧会话镜像
（SessionWorkspaceMirror）已于阶段 6 删除，本模块只保留
Home 同步与本地执行仍共用的原语。
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shlex
import stat
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Tuple

from loguru import logger

from cute_tool.tool.e2b_file_upload import local_upload_data, write_e2b_files

SKILLS_DIR = "skills"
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
_DEFAULT_MAX_FILE_BYTES = 400 * 1024 * 1024
_SKIP_FILE_NAMES = {"__last_source__.py"}
_SAFE_REMOTE_RELATIVE_PATH = re.compile(
    r"^(?!\.\.)(?!/)(?!\\)(?:[^\x00-\x1f:*?\"<>|\\]+/)*[^\x00-\x1f:*?\"<>|\\]+$"
)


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
    state_version: int = 2
    deletion_sync_enabled: bool = True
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

    默认语义任一段以点开头即跳过；``use_sync_scope=True`` 时改用全 Home
    黑名单谓词（home/sync_scope 注入远端脚本）：隐藏文件与
    ``.cute/artifacts`` 放行，密钥/依赖/编译产物/``.cute`` 临时区
    排除，目录级剪枝不进黑名单子树。阶段 4 Home 镜像用后者。
    """
    skip = list(skip_top)
    if use_sync_scope:
        # 延迟导入避免模块环。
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


def _replace_with_retry(temp_name: str, target: Path) -> None:
    """Windows 上正在被读取的目标文件不能 replace；等一小会儿通常就过去了。"""
    for delay in (0.0, 0.05, 0.1, 0.2, 0.5):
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
