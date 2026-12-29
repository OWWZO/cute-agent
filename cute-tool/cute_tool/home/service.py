# -*- coding: utf-8 -*-
"""Home 服务：stat / list / tree / read（阶段 1）+ write/edit/glob/grep（阶段 2 子段 A，见 tool_ops）。

全部同步实现（FastAPI 同步端点跑线程池）。返回 dict 直接是 API 的
camelCase 契约形状。hash/version 只查 ``home_file`` 索引，未索引
返回 null、绝不现场算哈希（大文件 stat 不能变全量读）。

密钥类 denylist（``denylist.py``）：目标路径本身命中由
``HomeResolver`` 统一拒绝；list/tree 的子项命中直接隐藏（不展示、
不占分页/截断计数），不做「标记不可读」——条目契约没有该字段，
标记还会漏出存在性与 size/mtime/hash。
"""
from __future__ import annotations

import base64
import json
import os
from pathlib import Path
from typing import Any, Optional

from .config import HomeConfig
from .denylist import is_denied_logical, is_denied_parts
from .models import (
    HomeIsDirError,
    HomeNotDirError,
    HomeNotFoundError,
    HomePathError,
    HomeTooLargeError,
    ResolvedPath,
)
from .paths import HomeResolver
from .store import HomeStore
from .tool_ops import HomeToolOpsMixin

DEFAULT_LIMIT_BYTES = 1024 * 1024
MAX_LIMIT_BYTES = 16 * 1024 * 1024
DEFAULT_LIST_LIMIT = 200
MAX_LIST_LIMIT = 1000
DEFAULT_TREE_MAX_ENTRIES = 5000
MAX_TREE_MAX_ENTRIES = 20000
DEFAULT_LIMIT_LINES = 2000


class HomeService(HomeToolOpsMixin):
    def __init__(
        self,
        resolver: HomeResolver,
        store: HomeStore,
    ):
        self.resolver = resolver
        self.store = store

    @classmethod
    def from_env(cls) -> "HomeService":
        config = HomeConfig.from_env()
        return cls(HomeResolver.from_config(config), HomeStore(config.db_path))

    @classmethod
    def from_config(cls, config: HomeConfig) -> "HomeService":
        return cls(HomeResolver.from_config(config), HomeStore(config.db_path))

    def close(self) -> None:
        self.store.close()

    def home_version(self, owner_id: str) -> int:
        # 先校验 owner，避免非法 owner 探到版本号形状。
        self.resolver.home_dir(owner_id)
        return self.store.home_version(owner_id)

    # ---- stat ----------------------------------------------------
    def stat(
        self, owner_id: str, path: str = "", cwd: Optional[str] = None
    ) -> dict[str, Any]:
        resolved = self.resolver.resolve(owner_id, path, cwd)
        version = self.store.home_version(owner_id)
        if not os.path.lexists(resolved.absolute_path):
            return {
                "ownerId": owner_id,
                "path": resolved.logical_path,
                "exists": False,
                "readonly": resolved.readonly,
                "homeVersion": version,
            }
        entry = self._entry(resolved, resolved.absolute_path, resolved.logical_path)
        entry.update(
            {
                "ownerId": owner_id,
                "exists": True,
                "readonly": resolved.readonly,
                "homeVersion": version,
            }
        )
        return entry

    # ---- list ----------------------------------------------------
    def list(
        self,
        owner_id: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        cursor: Optional[str] = None,
        limit: int = DEFAULT_LIST_LIMIT,
    ) -> dict[str, Any]:
        resolved = self.resolver.resolve(owner_id, path, cwd)
        self._require_dir(resolved)
        page_size = self._clamp(limit, 1, MAX_LIST_LIMIT, "limit")
        after = self._decode_cursor(cursor) if cursor else None

        children = self._visible_children(
            resolved, resolved.absolute_path, resolved.logical_path
        )
        if after is not None:
            children = [c for c in children if self._sort_key(c) > after]
        page = children[:page_size]
        has_more = len(children) > page_size
        entries = self._entries(
            resolved,
            [
                (child, self._join_logical(resolved.logical_path, child.name), None)
                for child in page
            ],
        )
        return {
            "ownerId": owner_id,
            "path": resolved.logical_path,
            "readonly": resolved.readonly,
            "entries": entries,
            "nextCursor": self._encode_cursor(page[-1]) if has_more and page else None,
            "homeVersion": self.store.home_version(owner_id),
        }

    # ---- tree ----------------------------------------------------
    def tree(
        self,
        owner_id: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        max_depth: Optional[int] = None,
        max_entries: int = DEFAULT_TREE_MAX_ENTRIES,
        known_version: Optional[int] = None,
    ) -> Optional[dict[str, Any]]:
        """扁平条目列表；known_version 与当前一致时返回 None（API 回 304）。"""
        resolved = self.resolver.resolve(owner_id, path, cwd)
        self._require_dir(resolved)
        version = self.store.home_version(owner_id)
        if known_version is not None and known_version == version:
            return None
        if max_depth is not None and max_depth < 0:
            raise HomePathError("maxDepth must be >= 0")
        cap = self._clamp(max_entries, 1, MAX_TREE_MAX_ENTRIES, "maxEntries")

        collected: list[tuple[Path, str, int]] = []
        truncated = False
        if max_depth == 0:
            truncated = self._has_visible_children(
                resolved, resolved.absolute_path, resolved.logical_path
            )
            stack = []
        else:
            # 栈式 DFS 前序；子项逆序入栈保持目录优先、名称序。
            stack = [
                (child, self._join_logical(resolved.logical_path, child.name), 1)
                for child in reversed(
                    self._visible_children(
                        resolved, resolved.absolute_path, resolved.logical_path
                    )
                )
            ]
        while stack:
            if len(collected) >= cap:
                truncated = True
                break
            absolute, logical, depth = stack.pop()
            collected.append((absolute, logical, depth))
            if self._is_real_dir(absolute):
                if max_depth is not None and depth >= max_depth:
                    if self._has_visible_children(resolved, absolute, logical):
                        truncated = True
                    continue
                children = self._visible_children(resolved, absolute, logical)
                for child in reversed(children):
                    stack.append(
                        (child, self._join_logical(logical, child.name), depth + 1)
                    )
        return {
            "ownerId": owner_id,
            "path": resolved.logical_path,
            "readonly": resolved.readonly,
            "entries": self._entries(resolved, collected),
            "truncated": truncated,
            "homeVersion": version,
        }

    # ---- read ----------------------------------------------------
    def read(
        self,
        owner_id: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        offset: int = 0,
        limit_bytes: Optional[int] = None,
        offset_line: Optional[int] = None,
        limit_lines: Optional[int] = None,
    ) -> dict[str, Any]:
        resolved = self.resolver.resolve(owner_id, path, cwd)
        if not os.path.lexists(resolved.absolute_path):
            raise HomeNotFoundError(f"path not found: {resolved.logical_path}")
        if resolved.absolute_path.is_dir():
            raise HomeIsDirError(f"path is a directory: {resolved.logical_path}")
        if offset < 0:
            raise HomePathError("offset must be >= 0")
        limit = DEFAULT_LIMIT_BYTES if limit_bytes is None else int(limit_bytes)
        if limit <= 0:
            raise HomePathError("limitBytes must be > 0")
        if limit > MAX_LIMIT_BYTES:
            raise HomeTooLargeError(
                f"limitBytes exceeds max {MAX_LIMIT_BYTES}: {limit}"
            )

        base = self._entry(resolved, resolved.absolute_path, resolved.logical_path)
        base.update(
            {
                "ownerId": owner_id,
                "exists": True,
                "readonly": resolved.readonly,
                "homeVersion": self.store.home_version(owner_id),
            }
        )
        try:
            if offset_line is not None or limit_lines is not None:
                base.update(
                    self._read_lines(
                        resolved.absolute_path,
                        offset_line=1 if offset_line is None else int(offset_line),
                        limit_lines=(
                            DEFAULT_LIMIT_LINES
                            if limit_lines is None
                            else int(limit_lines)
                        ),
                        limit_bytes=limit,
                    )
                )
            else:
                base.update(self._read_bytes(resolved.absolute_path, offset, limit))
        except FileNotFoundError as error:
            raise HomeNotFoundError(
                f"path not found: {resolved.logical_path}"
            ) from error
        return base

    def _read_bytes(self, absolute: Path, offset: int, limit: int) -> dict[str, Any]:
        with open(absolute, "rb") as handle:
            handle.seek(offset)
            data = handle.read(limit + 1)
        truncated = len(data) > limit
        data = data[:limit]
        result: dict[str, Any] = {
            "offset": offset,
            "bytesRead": len(data),
            "truncated": truncated,
            "nextOffset": offset + len(data) if truncated else None,
        }
        try:
            result.update(
                {
                    "content": data.decode("utf-8"),
                    "contentBase64": None,
                    "encoding": "utf-8",
                }
            )
        except UnicodeDecodeError:
            result.update(
                {
                    "content": None,
                    "contentBase64": base64.b64encode(data).decode("ascii"),
                    "encoding": "base64",
                }
            )
        return result

    def _read_lines(
        self,
        absolute: Path,
        *,
        offset_line: int,
        limit_lines: int,
        limit_bytes: int,
    ) -> dict[str, Any]:
        if offset_line < 1:
            raise HomePathError("offsetLine is 1-based and must be >= 1")
        if limit_lines <= 0:
            raise HomePathError("limitLines must be > 0")
        selected: list[bytes] = []
        selected_bytes = 0
        total_lines = 0
        byte_truncated = False
        with open(absolute, "rb") as handle:
            for raw_line in handle:
                total_lines += 1
                if total_lines < offset_line:
                    continue
                if len(selected) >= limit_lines:
                    continue  # 继续数 totalLines，不再收集
                if selected_bytes + len(raw_line) > limit_bytes:
                    # 单行超限也只切到字节上限，剩余靠 nextOffsetLine 重读整行
                    # 会死循环，故超长行直接截断交付并标记。
                    room = limit_bytes - selected_bytes
                    if room > 0:
                        selected.append(raw_line[:room])
                        selected_bytes += room
                    byte_truncated = True
                    continue
                selected.append(raw_line)
                selected_bytes += len(raw_line)
        end_line = offset_line + len(selected) - 1 if selected else offset_line - 1
        has_more_lines = total_lines > end_line
        return {
            "content": b"".join(selected).decode("utf-8", errors="replace"),
            "contentBase64": None,
            "encoding": "utf-8",
            "offsetLine": offset_line,
            "endLine": end_line,
            "totalLines": total_lines,
            "bytesRead": selected_bytes,
            "truncated": has_more_lines or byte_truncated,
            "nextOffsetLine": end_line + 1 if has_more_lines else None,
            "nextOffset": None,
        }

    # ---- 内部 ----------------------------------------------------
    def _require_dir(self, resolved: ResolvedPath) -> None:
        if not os.path.lexists(resolved.absolute_path):
            raise HomeNotFoundError(f"path not found: {resolved.logical_path}")
        if not resolved.absolute_path.is_dir():
            raise HomeNotDirError(f"path is not a directory: {resolved.logical_path}")

    def _entries(
        self,
        resolved: ResolvedPath,
        items: list[tuple[Path, str, Optional[int]]],
    ) -> list[dict[str, Any]]:
        indexed: dict[str, dict[str, Any]] = {}
        if resolved.source == "home":
            indexed = self.store.get_files(
                resolved.owner_id, [logical for _, logical, _ in items]
            )
        return [
            self._entry(resolved, absolute, logical, depth=depth, indexed=indexed)
            for absolute, logical, depth in items
        ]

    def _entry(
        self,
        resolved: ResolvedPath,
        absolute: Path,
        logical: str,
        *,
        depth: Optional[int] = None,
        indexed: Optional[dict[str, dict[str, Any]]] = None,
    ) -> dict[str, Any]:
        is_symlink = absolute.is_symlink()
        try:
            stat_result = absolute.stat()
            is_dir = absolute.is_dir()
            size: Optional[int] = None if is_dir else stat_result.st_size
            mtime_ms: Optional[int] = stat_result.st_mtime_ns // 1_000_000
            mtime_ns: Optional[int] = stat_result.st_mtime_ns
        except OSError:
            is_dir = False
            size = None
            mtime_ms = None
            mtime_ns = None
        entry_type = "dir" if is_dir else ("symlink" if is_symlink else "file")
        file_hash: Optional[str] = None
        version: Optional[int] = None
        if resolved.source == "home" and entry_type == "file" and logical:
            row = (
                indexed.get(logical)
                if indexed is not None
                else self.store.get_file(resolved.owner_id, logical)
            )
            if row is not None and not row.get("deleted"):
                file_hash = row.get("hash")
                version = row.get("version")
        entry: dict[str, Any] = {
            "name": logical.rsplit("/", 1)[-1] if logical else "",
            "path": logical,
            "type": entry_type,
            "isDir": is_dir,
            "size": size,
            "mtimeMs": mtime_ms,
            "mtimeNs": mtime_ns,
            "hash": file_hash,
            "version": version,
            "readonly": resolved.readonly,
        }
        if depth is not None:
            entry["depth"] = depth
        return entry

    @staticmethod
    def _join_logical(parent: str, name: str) -> str:
        return f"{parent}/{name}" if parent else name

    @staticmethod
    def _is_real_dir(absolute: Path) -> bool:
        # symlink 目录不下钻：防环、防借链接逃逸到根外。
        return absolute.is_dir() and not absolute.is_symlink()

    def _visible_children(
        self, resolved: ResolvedPath, absolute: Path, parent_logical: str
    ) -> list[Path]:
        """排序后的子项去掉 denylist 命中者（分页/截断计数前过滤）。"""
        return [
            child
            for child in self._sorted_children(absolute)
            if self._is_visible_child(
                resolved,
                child,
                self._join_logical(parent_logical, child.name),
            )
        ]

    @staticmethod
    def _is_visible_child(
        resolved: ResolvedPath, child: Path, logical: str
    ) -> bool:
        if is_denied_logical(logical):
            return False
        if child.is_symlink() and resolved.root_dir is not None:
            # 逻辑名无害但真实目标命中（如 link.txt -> .env）同样隐藏；
            # 指向根外的沿用既有展示，read 时由逃逸守卫拒绝。
            try:
                relative = child.resolve().relative_to(resolved.root_dir)
            except (OSError, ValueError):
                return True
            return not is_denied_parts(relative.parts)
        return True

    def _has_visible_children(
        self, resolved: ResolvedPath, absolute: Path, parent_logical: str
    ) -> bool:
        try:
            return bool(
                self._visible_children(resolved, absolute, parent_logical)
            )
        except HomeNotFoundError:
            return False

    @classmethod
    def _sorted_children(cls, absolute: Path) -> list[Path]:
        try:
            with os.scandir(absolute) as iterator:
                children = [Path(entry.path) for entry in iterator]
        except OSError as error:
            raise HomeNotFoundError(f"cannot list directory: {error}") from error
        children.sort(key=cls._sort_key)
        return children

    @staticmethod
    def _sort_key(absolute: Path) -> tuple[int, str, str]:
        # 目录优先，其次名称序（大小写不敏感、同名再按原样定序）。
        is_dir = absolute.is_dir() and not absolute.is_symlink()
        return (0 if is_dir else 1, absolute.name.casefold(), absolute.name)

    @staticmethod
    def _clamp(value: int, low: int, high: int, label: str) -> int:
        number = int(value)
        if number < low:
            raise HomePathError(f"{label} must be >= {low}")
        return min(number, high)

    @classmethod
    def _encode_cursor(cls, last: Path) -> str:
        payload = json.dumps(cls._sort_key(last), ensure_ascii=False)
        return base64.urlsafe_b64encode(payload.encode("utf-8")).decode("ascii")

    @staticmethod
    def _decode_cursor(cursor: str) -> tuple[int, str, str]:
        try:
            payload = base64.urlsafe_b64decode(cursor.encode("ascii"))
            group, folded, name = json.loads(payload.decode("utf-8"))
            return (int(group), str(folded), str(name))
        except Exception as error:
            raise HomePathError("invalid cursor") from error
