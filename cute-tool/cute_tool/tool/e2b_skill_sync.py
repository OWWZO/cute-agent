# -*- coding: utf-8 -*-
"""把 runtime/skills 增量推送到 E2B（会话目录或系统技能目录）。

bash 与 code_execution 共用同一套解析/推送逻辑：
从源码里抓 ``skills/<name>`` 字面量，或接受调用方显式声明的名字，
只推启用且真实存在的 skill，已推送文件按 size + mtime 跳过。
"""

from __future__ import annotations

import re
import os
import threading
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Set, Tuple

from loguru import logger

from cute_tool.tool.e2b_file_upload import local_upload_data
from cute_tool.tool.e2b_session_sync import (
    SKILLS_DIR,
    e2b_remote_path_ok,
    file_sig,
    write_files,
)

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

_SKILL_PATH_RE = re.compile(
    r"(?:^|[^\w.-])(?:\./)?skills[/\\]+([A-Za-z0-9._-]+)",
    re.IGNORECASE,
)


def resolve_configured_skill_root(requested: str | Path | None) -> Optional[Path]:
    """Resolve the server-owned skill root; never trust a request-only path.

    系统技能库评估结论（Java 直读 Home 迁移第三批）：留本地随部署走，
    Java 不再传物理 skillLibraryRoot；未传时用本机配置
    （SKILL_LIBRARY_ROOT/SKILL_DIR）或仓库 runtime/skills 副本。
    传了则必须与本机配置一致，防请求夹带任意路径。
    """
    configured = []
    for name in ("SKILL_LIBRARY_ROOT", "SKILL_DIR"):
        value = (os.getenv(name) or "").strip()
        if value:
            configured.append(Path(value).expanduser().resolve())
    repo_default = Path(__file__).resolve().parents[2].parent / "runtime" / "skills"
    configured.append(repo_default.resolve())
    if requested is None or not str(requested).strip():
        for root in configured:
            if root.is_dir():
                return root
        return None
    candidate = Path(str(requested).strip()).expanduser().resolve()
    if not any(candidate == root for root in configured):
        raise ValueError("skillLibraryRoot must match a server-configured skill root")
    return candidate


def referenced_skill_names(source: str) -> List[str]:
    """从源码/命令文本解析 ``skills/<name>``；保序去重（大小写不敏感）。"""
    names: List[str] = []
    seen: Set[str] = set()
    for match in _SKILL_PATH_RE.finditer(source or ""):
        raw = match.group(1)
        key = raw.lower()
        if key in seen:
            continue
        seen.add(key)
        names.append(raw)
    return names


def list_enabled_skill_names(lib_root: Path, disabled: Set[str]) -> List[str]:
    if not lib_root.is_dir():
        return []
    return [
        child.name
        for child in sorted(lib_root.iterdir())
        if child.is_dir()
        and not child.name.startswith(".")
        and child.name not in disabled
    ]


def iter_skill_files(skill_dir: Path):
    """遍历 skill 目录内可推送的文件，产出 ``(相对路径, 绝对路径)``。"""
    skill_root = skill_dir.resolve()
    for path in skill_dir.rglob("*"):
        if not path.is_file() or path.is_symlink():
            continue
        try:
            rel = path.resolve().relative_to(skill_root)
        except ValueError:
            continue
        if any(part.startswith(".") for part in rel.parts):
            continue
        if any(part in _SKIP_DIR_NAMES for part in rel.parts):
            continue
        yield rel, path


def resolve_skill_names(
    source: str,
    lib_root: Optional[Path],
    disabled: Set[str],
    explicit: Optional[Iterable[str]] = None,
) -> Tuple[List[str], List[str]]:
    """返回 ``(要推送的库目录真实名, 找不到/被禁用的名字)``。

    ``lib_root`` 为空表示部署未启用 skill 库，此时不做任何推送，也不报错。
    """
    if lib_root is None:
        return [], []
    enabled_map = {
        name.lower(): name
        for name in list_enabled_skill_names(lib_root, disabled)
    }
    requested: List[str] = []
    seen: Set[str] = set()
    for raw in list(explicit or []) + referenced_skill_names(source):
        name = str(raw or "").strip()
        key = name.lower()
        if not name or key in seen:
            continue
        seen.add(key)
        requested.append(name)

    resolved: List[str] = []
    missing: List[str] = []
    for raw in requested:
        actual = enabled_map.get(raw.lower())
        if actual is None:
            missing.append(raw)
            continue
        if actual not in resolved:
            resolved.append(actual)
    return resolved, missing


# Home 路径不再 record_uploaded 登记 manifest，跨调用增量跳过靠
# 进程内缓存（key=sandbox_id+generation）；进程重启后首轮全量
# 重推技能，正确性不受影响。
_UPLOAD_CACHES: Dict[Tuple[str, int], Dict[str, Tuple[int, int]]] = {}
_UPLOAD_CACHES_LOCK = threading.Lock()


def skill_upload_cache(
    sandbox_id: str, generation: int
) -> Dict[str, Tuple[int, int]]:
    """取（或建）某沙箱的技能上传指纹缓存，调用方直接传给 push。"""
    key = (str(sandbox_id), int(generation or 0))
    with _UPLOAD_CACHES_LOCK:
        cache = _UPLOAD_CACHES.get(key)
        if cache is None:
            if len(_UPLOAD_CACHES) >= 64:
                _UPLOAD_CACHES.clear()
            cache = {}
            _UPLOAD_CACHES[key] = cache
        return cache


def push_skills_incremental(
    sandbox: Any,
    lib_root: Path,
    remote_root: str,
    disabled: Set[str],
    uploaded: Dict[str, Tuple[int, int]],
    only_names: Optional[Set[str]] = None,
    *,
    label: str = "skill_sync",
    remote_skills_dir: Optional[str] = None,
) -> Tuple[int, int]:
    """增量推送 skill 文件；返回 ``(上传数, 跳过数)``。

    ``remote_skills_dir`` 缺省旧 ``<remote_root>/skills``；Home
    路径传 ``<workdir>/.cute-system-skills``，本体不进 Home。
    """
    if only_names is not None and not only_names:
        return 0, 0
    remote_skills = (
        remote_skills_dir.rstrip("/")
        if remote_skills_dir
        else f"{remote_root}/{SKILLS_DIR}"
    )
    batch: List[Dict[str, Any]] = []
    pending_sigs: Dict[str, Tuple[int, int]] = {}
    uploaded_n = 0
    skipped_n = 0
    for skill_dir in sorted(lib_root.iterdir()):
        if not skill_dir.is_dir() or skill_dir.name.startswith("."):
            continue
        if skill_dir.name in disabled:
            continue
        if only_names is not None and skill_dir.name not in only_names:
            continue
        for rel, path in iter_skill_files(skill_dir):
            remote_path = f"{remote_skills}/{skill_dir.name}/{rel.as_posix()}"
            if not e2b_remote_path_ok(remote_path):
                logger.warning(
                    "[{}] skip unsafe skill path: skill={} name={!r}",
                    label,
                    skill_dir.name,
                    path.name[:120],
                )
                skipped_n += 1
                continue
            sig = file_sig(path)
            if uploaded.get(remote_path) == sig:
                skipped_n += 1
                continue
            batch.append({"path": remote_path, "data": local_upload_data(path)})
            pending_sigs[remote_path] = sig
            uploaded_n += 1
            if len(batch) >= 32:
                write_files(sandbox, batch, label=label)
                uploaded.update(pending_sigs)
                batch = []
                pending_sigs = {}
    if batch:
        write_files(sandbox, batch, label=label)
        uploaded.update(pending_sigs)
    return uploaded_n, skipped_n
