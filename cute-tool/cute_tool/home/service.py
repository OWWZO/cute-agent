# -*- coding: utf-8 -*-
"""Home 服务：stat / list / tree / read（阶段 1）+ write/edit/glob/grep（阶段 2 子段 A，见 tool_ops）。

全部同步实现（FastAPI 同步端点跑线程池）。返回 dict 直接是 API 的
camelCase 契约形状。stat/list/tree 的 hash/version 只查
``home_file`` 索引，未索引返回 null、绝不现场算哈希（大文件
stat 不能变全量读）；read 例外：给存量/外部改动文件建版
（size+mtime 未变时跳过哈希），保证 write/edit 的 if-match
基线真实（阶段2验收 stale 漏检修复）。

密钥类 denylist（``denylist.py``）：目标路径本身命中由
``HomeResolver`` 统一拒绝；list/tree 的子项命中直接隐藏（不展示、
不占分页/截断计数），不做「标记不可读」——条目契约没有该字段，
标记还会漏出存在性与 size/mtime/hash。
"""
from __future__ import annotations

import base64
import codecs
import hashlib
import json
import os
import zipfile
from pathlib import Path
from typing import Any, Iterator, Optional

from .config import HomeConfig
from .denylist import is_denied_logical, is_denied_parts
from .denylist import _normalize_segment
from .sync_scope import CUTE_SKIP_PREFIXES, SYNC_SKIP_DIR_NAMES, TRANSIENT_FILE_NAMES
from .models import (
    HomeIsDirError,
    HomeNotDirError,
    HomeNotFoundError,
    HomePathError,
    HomeTooLargeError,
    ResolvedPath,
)
from . import text_codec
from .locking import owner_lock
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
        if not os.path.lexists(resolved.absolute_path):
            from .transfer import materialize_legacy_output
            materialize_legacy_output(owner_id, resolved.logical_path,
                                      resolved.absolute_path, self.store)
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
            child_counts=True,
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

    # ---- mkdir ---------------------------------------------------
    def mkdir(
        self, owner_id: str, path: str = "", cwd: Optional[str] = None
    ) -> dict[str, Any]:
        """幂等建目录（含父级）：已存在目录不报错，已存在文件报错。

        Java 直读 Home 迁移第一批：建 Home/workspace/cwd 目录改走
        此接口，Java 不再本地 createDirectories 用户 Home。路径
        守卫（逃逸/denylist）与 stat/list 共用 resolver；系统技能
        只读根拒绝。目录本身不记账（home_file 只记文件），
        homeVersion 原样返回作探针基线。
        """
        resolved = self.resolver.resolve(owner_id, path, cwd)
        if resolved.readonly:
            raise HomePathError(
                f"path is readonly: {resolved.logical_path}")
        absolute = resolved.absolute_path
        created = not os.path.lexists(absolute)
        if not created and not absolute.is_dir():
            raise HomePathError(
                f"path exists and is not a directory: {resolved.logical_path}")
        if created:
            with owner_lock(self.store.db_path, owner_id):
                # 锁内复核：并发 mkdir 同一路径只有一个算 created。
                created = not os.path.lexists(absolute)
                if created:
                    absolute.mkdir(parents=True, exist_ok=True)
                elif not absolute.is_dir():
                    raise HomePathError(
                        "path exists and is not a directory: "
                        f"{resolved.logical_path}")
        return {
            "ownerId": owner_id,
            "path": resolved.logical_path,
            "created": created,
            "homeVersion": self.store.home_version(owner_id),
        }

    # ---- archive -------------------------------------------------
    def archive(
        self, owner_id: str, path: str = "", cwd: Optional[str] = None
    ) -> Iterator[bytes]:
        """流式 zip 打包（整包下载）：逐文件分块读、边压边吐。

        黑名单与文件面板同口径：复用 ``_visible_children`` 的
        denylist + sync_scope 跳过规则（node_modules/target/.git/
        .venv/dist/build 等与 ``.cute/tmp|trash|worktrees`` 不进包，
        ``.cute/artifacts`` 可进包）。symlink 一律不打包（防借链接
        带出 Home 外文件，与旧 Java 本地 walk 口径一致）。条目名
        相对打包根保持结构；根不存在回空 zip（旧口径：Home 尚未
        落盘时整包下载是空包而非报错）；根是文件时只打该文件。
        全程不把整包/整文件读进内存（2C4G 节点约束）。
        """
        resolved = self.resolver.resolve(owner_id, path, cwd)
        # 先把文件清单走完再开流：路径/权限类错误在响应头发出前
        # 抛给 API 层回 JSON 错误，不吐半截 zip。
        entries = self._archive_entries(resolved)
        return self._zip_stream(entries)

    def _archive_entries(
        self, resolved: ResolvedPath
    ) -> list[tuple[Path, str]]:
        absolute = resolved.absolute_path
        if not os.path.lexists(absolute) or absolute.is_symlink():
            return []
        if absolute.is_file():
            name = resolved.logical_path.rsplit("/", 1)[-1] or absolute.name
            return [(absolute, name)]
        if not absolute.is_dir():
            return []
        entries: list[tuple[Path, str]] = []
        # 栈式 DFS，子项逆序入栈保持目录优先、名称序（同 tree）。
        stack: list[tuple[Path, str, str]] = [
            (child, self._join_logical(resolved.logical_path, child.name),
             child.name)
            for child in reversed(
                self._visible_children(
                    resolved, absolute, resolved.logical_path))
        ]
        while stack:
            child, logical, relative = stack.pop()
            if child.is_symlink():
                continue
            if self._is_real_dir(child):
                for grandchild in reversed(
                        self._visible_children(resolved, child, logical)):
                    stack.append((
                        grandchild,
                        self._join_logical(logical, grandchild.name),
                        f"{relative}/{grandchild.name}",
                    ))
            elif child.is_file():
                entries.append((child, relative))
        return entries

    @staticmethod
    def _zip_stream(entries: list[tuple[Path, str]]) -> Iterator[bytes]:
        class _Sink:
            """zipfile 的不可寻址写端：攒块供生成器逐块吐出。"""

            def __init__(self) -> None:
                self.chunks: list[bytes] = []
                self.total = 0

            def write(self, data: bytes) -> int:
                self.chunks.append(bytes(data))
                self.total += len(data)
                return len(data)

            def flush(self) -> None:
                pass

            def tell(self) -> int:
                return self.total

            def seekable(self) -> bool:
                return False

            def drain(self) -> list[bytes]:
                chunks, self.chunks = self.chunks, []
                return chunks

        sink = _Sink()
        with zipfile.ZipFile(
                sink, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for absolute, entry_name in entries:
                try:
                    info = zipfile.ZipInfo.from_file(absolute, entry_name)
                except OSError:
                    # 清单与打包之间文件被删：跳过，不整包失败。
                    continue
                info.compress_type = zipfile.ZIP_DEFLATED
                try:
                    with open(absolute, "rb") as source, \
                            archive.open(info, "w") as target:
                        while True:
                            chunk = source.read(256 * 1024)
                            if not chunk:
                                break
                            target.write(chunk)
                            yield from sink.drain()
                except OSError:
                    continue
                yield from sink.drain()
        yield from sink.drain()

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

        if resolved.source == "home" and resolved.logical_path:
            self._ensure_indexed(owner_id, resolved)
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

    def _ensure_indexed(self, owner_id: str, resolved: ResolvedPath) -> None:
        """read 建版：索引缺失或与实际文件不一致时补记账。

        存量文件未索引时 version/hash 为 null，write/edit 无 CAS
        基线；外部编辑器改动后索引 hash 过期。size+mtime_ns 与
        索引一致时跳过哈希（大文件 read 不变全量读）；不一致才
        流式算 hash 并 record_upsert 推进 version。
        """
        absolute = resolved.absolute_path
        try:
            stat_result = absolute.stat()
        except OSError:
            return
        row = self.store.get_file(owner_id, resolved.logical_path)
        if (
            row is not None
            and not row.get("deleted")
            and row.get("hash")
            and row.get("size") == stat_result.st_size
            and row.get("mtime_ns") == stat_result.st_mtime_ns
        ):
            return
        with owner_lock(self.store.db_path, owner_id):
            # 锁内复核：并发 read/write 可能已建版。
            try:
                stat_result = absolute.stat()
            except OSError:
                return
            row = self.store.get_file(owner_id, resolved.logical_path)
            if (
                row is not None
                and not row.get("deleted")
                and row.get("hash")
                and row.get("size") == stat_result.st_size
                and row.get("mtime_ns") == stat_result.st_mtime_ns
            ):
                return
            digest = hashlib.sha256()
            with open(absolute, "rb") as handle:
                for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                    digest.update(chunk)
            file_hash = digest.hexdigest()
            if (
                row is not None
                and not row.get("deleted")
                and row.get("hash") == file_hash
                and row.get("size") == stat_result.st_size
            ):
                return
            self.store.record_upsert(
                owner_id,
                resolved.logical_path,
                size=stat_result.st_size,
                mtime_ns=stat_result.st_mtime_ns,
                file_hash=file_hash,
            )

    def _read_bytes(self, absolute: Path, offset: int, limit: int) -> dict[str, Any]:
        """字节切片：编码识别与 edit/text_codec 对齐。

        旧实现只试 UTF-8，GBK/UTF-16LE 文件回 content=None +
        base64，上层当二进制、与 edit 能正确解码的口径不一致。
        现按 text_codec.detect_encoding 探测（UTF-8 BOM ->
        UTF-16LE BOM -> 二进制判定 -> 严格 UTF-8 ->
        GB2312/GBK/GB18030 往返校验）；offset>0 时切片本身
        可能始于多字节字符中间，改用文件头样本探测。真二进制
        或切片无法按探测编码严格解码时仍回 base64 保字节原样。
        截断切在多字节字符中间时尾部残字节不进 content
        （增量解码器未 final 不吐残字），bytesRead/nextOffset
        仍按原始字节计。offset=0 剥 BOM，与行模式/edit 一致；
        换行不归一，保留字节切片原样。encoding 标注探测结果，
        UTF-8 沿用既有 "utf-8" 字面，其余用 text_codec wire 名
        （gbk/utf16le 等，与 edit 结果一致）。
        """
        with open(absolute, "rb") as handle:
            sample = handle.read(64 * 1024) if offset > 0 else b""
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
            encoding = text_codec.detect_encoding(
                sample if offset > 0 else data,
                allow_trailing_partial=truncated or len(sample) == 64 * 1024,
            )
            decoder = codecs.getincrementaldecoder(encoding.codec)(errors="strict")
            content = decoder.decode(data)
            if not truncated:
                content += decoder.decode(b"", final=True)
        except (text_codec.UnsupportedTextError, UnicodeDecodeError):
            result.update(
                {
                    "content": None,
                    "contentBase64": base64.b64encode(data).decode("ascii"),
                    "encoding": "base64",
                }
            )
            return result
        if offset == 0 and content.startswith("\ufeff"):
            content = content[1:]
        result.update(
            {
                "content": content,
                "contentBase64": None,
                "encoding": (
                    "utf-8"
                    if encoding is text_codec.Encoding.UTF8
                    else encoding.wire_name
                ),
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
        """行模式切片：编码识别与 text_codec 对齐（阶段2验收修复）。

        旧实现原始字节按行切再 UTF-8 replace 解码，GBK 乱码、
        UTF-16LE 带 NUL 且行界错位。现按文件头样本 detect_encoding
        后增量解码、按文本行切片；首行剥 BOM（U+FEFF），模型复制
        首行作 old_string 时 exact 能命中（BOM 写回保持在 edit 侧）。
        limit_bytes 按选中文本的原编码字节数计（近似原语义）。
        """
        if offset_line < 1:
            raise HomePathError("offsetLine is 1-based and must be >= 1")
        if limit_lines <= 0:
            raise HomePathError("limitLines must be > 0")
        with open(absolute, "rb") as handle:
            sample = handle.read(64 * 1024)
        try:
            encoding = text_codec.detect_encoding(sample, allow_trailing_partial=True)
        except text_codec.UnsupportedTextError:
            encoding = text_codec.Encoding.UTF8
        decoder = codecs.getincrementaldecoder(encoding.codec)(errors="replace")
        selected: list[str] = []
        selected_bytes = 0
        total_lines = 0
        byte_truncated = False
        pending = ""

        def consume(text: str, *, final: bool = False) -> None:
            nonlocal pending, total_lines, selected_bytes, byte_truncated
            pending += text
            while True:
                idx = pending.find("\n")
                if idx < 0:
                    break
                line, pending = pending[: idx + 1], pending[idx + 1 :]
                take(line)
            if final and pending:
                line, pending = pending, ""
                take(line)

        def take(line: str) -> None:
            nonlocal total_lines, selected_bytes, byte_truncated
            total_lines += 1
            if total_lines < offset_line or len(selected) >= limit_lines:
                return
            if total_lines == 1 and line.startswith("\ufeff"):
                line = line[1:]
            line_bytes = len(line.encode(encoding.codec, errors="replace"))
            if selected_bytes + line_bytes > limit_bytes:
                room = limit_bytes - selected_bytes
                if room > 0:
                    # 超长行截断交付并标记，剩余靠重读整行会死循环。
                    cut = line.encode(encoding.codec, errors="replace")[:room]
                    selected.append(cut.decode(encoding.codec, errors="replace"))
                    selected_bytes += room
                byte_truncated = True
                return
            selected.append(line)
            selected_bytes += line_bytes

        with open(absolute, "rb") as handle:
            for chunk in iter(lambda: handle.read(256 * 1024), b""):
                consume(decoder.decode(chunk))
            consume(decoder.decode(b"", final=True), final=True)
        end_line = offset_line + len(selected) - 1 if selected else offset_line - 1
        has_more_lines = total_lines > end_line
        return {
            "content": "".join(selected),
            "contentBase64": None,
            "encoding": encoding.wire_name,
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
        *,
        child_counts: bool = False,
    ) -> list[dict[str, Any]]:
        indexed: dict[str, dict[str, Any]] = {}
        if resolved.source == "home":
            indexed = self.store.get_files(
                resolved.owner_id, [logical for _, logical, _ in items]
            )
        return [
            self._entry(
                resolved, absolute, logical, depth=depth, indexed=indexed,
                child_count=child_counts,
            )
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
        child_count: bool = False,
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
        if child_count:
            # 懒加载面板（阶段5追加）：目录带可见子项数，未展开不下钻；
            # 黑名单子项已由 _visible_children 过滤，不计入也不展示。
            count: Optional[int] = None
            if is_dir and not is_symlink:
                try:
                    count = len(self._visible_children(resolved, absolute, logical))
                except HomeNotFoundError:
                    count = None
            entry["childCount"] = count
            entry["hasChildren"] = None if count is None else count > 0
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
        # Panel/list/tree visibility aligns with the E2B sync scope:
        # dependency/build/cache dirs and transient files are hidden
        # (not descended, no preview ticket is minted for them).
        # Only the child segment itself is judged, so explicitly
        # listing workspace/target still shows its contents.
        segment = _normalize_segment(child.name)
        if segment in SYNC_SKIP_DIR_NAMES or segment in TRANSIENT_FILE_NAMES:
            return False
        parts = tuple(_normalize_segment(part) for part in logical.split("/"))
        if parts in CUTE_SKIP_PREFIXES:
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
