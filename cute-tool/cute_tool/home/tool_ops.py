# -*- coding: utf-8 -*-
"""Home 工具语义操作：write / edit / glob / grep（阶段 2 子段 A）。

协议面（参数/结果/错误码）对齐 Java workspace 工具，执行语义在
Python 同机完成。Java 工具本子段不切（子段 B 切 HomeFileClient），
本层先把端点与语义落地并由黄金用例守住。

并发与 CAS（迁移计划 5.13）：
- 重试循环放 **Python 侧**：edit 的 if-match 版本冲突时同机重读
  最新内容、重新应用 8 级匹配再写，一次 HTTP 往返内收敛；放
  Java 则每轮重试都要跨机重读+重发 old/new，且匹配器已在
  Python，Java 重试只能整单重发、无法在冲突后先判匹配是否
  还成立。最多 3 次带退避（外部写入者在读-写窗口改文件时
  写前 hash 复核触发重试）；3 次仍冲突生成冲突副本并以
  409 汇报（details.conflictPath）。
- write 全量覆盖冲突不盲重试：if-match 不符或写前复核发现
  文件已变，直接 409 让 Agent 重读决定。
- if-match 语义：``None`` 不校验；``0`` 要求文件不存在
  （create-only）；正整数要求等于 ``home_file.version``。
  未索引的存量文件 version 为 null，带正整数 if-match 必冲突
  （无法证明读过的是当前版），edit 则走重读重应用收敛。read
  会给存量文件建版（索引 hash 与实际内容对齐）；外部编辑器
  改文件不推进 version，故正整数 if-match 还须索引 hash 与
  当前文件 hash 一致，否则判 stale（阶段2验收修复）。
- 写路径同机记账：落盘后 ``record_upsert`` 追加 home_change
  并更新 home_file，home_version 由此生产（原定阶段 3 的写
  记账随本子段写端点一并接入，否则 version 无生产者、
  if-match 无从校验）。幂等键同 owner 内重放返回首次结果、
  不重复落盘/记账；同 key 不同 op/path 判冲突。
- read-before-write/edit 的会话已读状态仍在 Java 协议面
  （session_state，阶段 3）；Python 侧以 if-match 为校验令牌，
  子段 B 由 Java 把已读 version 传进来。
"""
from __future__ import annotations

import hashlib
import os
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Optional

from . import edit_matcher, glob_support, structured_patch, text_codec, text_search
from .conflicts import next_conflict_rel
from .locking import owner_lock
from .models import HomeConflictError, HomePathError, HomeSemanticError, ResolvedPath
from .text_codec import DecodedText, Encoding, LineEndings

MAX_EDIT_FILE_SIZE_BYTES = 1024 * 1024 * 1024
MAX_GLOB_RESULTS = 100
_CAS_MAX_ATTEMPTS = 3

# owner 写锁已提升到 home.locking 公共位置（阶段 4：工具写入与
# E2B Home 镜像 push/pull 共用同一把锁），此处保留旧名别名。
_owner_lock = owner_lock


class HomeToolOpsMixin:
    """混入 HomeService：依赖 self.resolver / self.store。"""

    resolver: Any
    store: Any

    # ---- 公共 ----------------------------------------------------
    def _resolve_writable(
        self, owner_id: str, path: str, cwd: Optional[str]
    ) -> ResolvedPath:
        resolved = self.resolver.resolve(owner_id, path, cwd)
        if not resolved.logical_path:
            raise HomePathError("path must name a file inside Home")
        if resolved.readonly:
            raise HomeSemanticError(
                "HOME_READONLY",
                f"path is read-only (system skill): {resolved.logical_path}",
                status_code=403,
            )
        return resolved

    def _idempotent_replay(
        self, owner_id: str, key: Optional[str], op: str, logical: str
    ) -> Optional[dict[str, Any]]:
        if not key:
            return None
        existing = self.store.get_idempotency(owner_id, key)
        if existing is None:
            return None
        if existing["op"] != op or existing["path"] != logical:
            raise HomeSemanticError(
                "HOME_IDEMPOTENCY_CONFLICT",
                f"idempotency key already used for {existing['op']} {existing['path']}",
                status_code=409,
            )
        result = dict(existing["result"])
        result["idempotentReplay"] = True
        return result

    def _record_idempotent(
        self,
        owner_id: str,
        key: Optional[str],
        op: str,
        logical: str,
        result: dict[str, Any],
    ) -> None:
        if key:
            self.store.record_idempotency(
                owner_id, key, op=op, path=logical, result=result
            )

    def _current_index(self, owner_id: str, logical: str) -> tuple[Optional[int], Optional[str]]:
        row = self.store.get_file(owner_id, logical)
        if row is None or row.get("deleted"):
            return None, None
        return row.get("version"), row.get("hash")

    def _conflict(
        self, owner_id: str, logical: str, if_match: Optional[int], message: str
    ) -> HomeConflictError:
        version, file_hash = self._current_index(owner_id, logical)
        return HomeConflictError(
            message,
            details={
                "path": logical,
                "ifMatch": if_match,
                "currentVersion": version,
                "currentHash": file_hash,
            },
        )

    def _check_if_match(
        self,
        owner_id: str,
        logical: str,
        if_match: Optional[int],
        exists: bool,
        current_hash: Optional[str] = None,
    ) -> bool:
        """返回是否冲突（不抛错，edit 要据此走重应用）。

        正整数 if-match 双比：version 相等且索引 hash 与当前文件
        hash 一致。外部编辑器改文件不推进 version，只比 version
        会漏检 stale（阶段2验收真漏洞）；索引无 hash 同样判冲突
        （无法证明读过的是当前版）。
        """
        if if_match is None:
            return False
        if if_match == 0:
            return exists
        if not exists:
            return True
        version, index_hash = self._current_index(owner_id, logical)
        if version != if_match:
            return True
        if index_hash is None:
            return True
        return current_hash is not None and index_hash != current_hash

    @staticmethod
    def _has_symlink_component(resolved: ResolvedPath) -> bool:
        """逻辑路径任一段是 symlink 即拒写（Java PathGuard 同口径）。

        resolver 返回的 absolute_path 已是真实目标，查它查不出
        symlink，必须按逻辑段从 Home 根逐级 lexists 检查。
        """
        current = resolved.home_dir
        for part in resolved.logical_path.split("/"):
            current = current / part
            if current.is_symlink():
                return True
            if not os.path.lexists(current):
                return False
        return False

    @staticmethod
    def _snapshot(absolute: Path) -> tuple[bool, Optional[str]]:
        """(exists, sha256|None)：写前复核的基线。"""
        if not os.path.lexists(absolute):
            return False, None
        if absolute.is_dir():
            return True, None
        return True, hashlib.sha256(absolute.read_bytes()).hexdigest()

    def _unchanged(self, absolute: Path, snapshot: tuple[bool, Optional[str]]) -> bool:
        return self._snapshot(absolute) == snapshot

    def _finish_write(
        self,
        owner_id: str,
        resolved: ResolvedPath,
        data: bytes,
        session_id: Optional[str],
    ) -> dict[str, Any]:
        stat_result = resolved.absolute_path.stat()
        file_hash = hashlib.sha256(data).hexdigest()
        record = self.store.record_upsert(
            owner_id,
            resolved.logical_path,
            size=len(data),
            mtime_ns=stat_result.st_mtime_ns,
            file_hash=file_hash,
            source_session_id=session_id,
        )
        return {
            "version": record["version"],
            "hash": file_hash,
            "homeVersion": self.store.home_version(owner_id),
            "size": len(data),
            "mtimeMs": stat_result.st_mtime_ns // 1_000_000,
        }

    # ---- write ---------------------------------------------------
    def write(
        self,
        owner_id: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        content: Optional[str] = None,
        if_match: Optional[int] = None,
        idempotency_key: Optional[str] = None,
        session_id: Optional[str] = None,
    ) -> dict[str, Any]:
        if content is None:
            raise HomeSemanticError("write_content_required", "content is required")
        resolved = self._resolve_writable(owner_id, path, cwd)
        logical = resolved.logical_path
        with _owner_lock(self.store.db_path, owner_id):
            replay = self._idempotent_replay(owner_id, idempotency_key, "write", logical)
            if replay is not None:
                return replay
            absolute = resolved.absolute_path
            if self._has_symlink_component(resolved):
                raise HomeSemanticError(
                    "write_symlink_refused",
                    f"Refusing to write through symlink: {logical}. "
                    "Resolve the symlink and pass the real target path explicitly.",
                )
            exists = os.path.lexists(absolute)
            original: Optional[str] = None
            encoding: Optional[Encoding] = None
            line_endings: Optional[LineEndings] = None
            has_bom = False
            snapshot: tuple[bool, Optional[str]] = (False, None)
            if exists:
                if absolute.is_dir():
                    raise HomeSemanticError(
                        "write_path_is_directory",
                        f"Cannot write file content to a directory: {logical}",
                    )
                try:
                    decoded = text_codec.read_text(absolute)
                except text_codec.UnsupportedTextError as error:
                    raise HomeSemanticError(
                        "write_unsupported_encoding", f"{error.message}: {logical}"
                    ) from error
                original = decoded.content
                encoding = decoded.encoding
                line_endings = decoded.line_endings
                has_bom = decoded.has_bom
                snapshot = (True, hashlib.sha256(decoded.raw_bytes).hexdigest())
            if self._check_if_match(owner_id, logical, if_match, exists, snapshot[1]):
                raise self._conflict(
                    owner_id, logical, if_match,
                    f"File version conflict: {logical}. Re-read the file, then retry the write.",
                )
            try:
                data = text_codec.encode(
                    content, encoding, line_endings, has_bom=has_bom
                )
            except Exception as error:  # 编码不可表示（如 GBK 写不下）
                raise HomeSemanticError(
                    "write_unsupported_encoding", f"{error}: {logical}"
                ) from error
            if not self._unchanged(absolute, snapshot):
                raise self._conflict(
                    owner_id, logical, if_match,
                    f"File changed while writing: {logical}. Re-read the file, then retry the write.",
                )
            text_codec.atomic_write(absolute, data)
            created = original is None or original == ""
            normalized_content = text_codec.normalize_line_endings(
                content[1:] if content.startswith("\ufeff") else content
            )
            result: dict[str, Any] = {
                "type": "create" if created else "update",
                "filePath": logical,
                "path": logical,
                "content": content,
                "structuredPatch": []
                if created
                else structured_patch.create(original, normalized_content),
                "originalFile": None if created else original,
                "userModified": False,
                "encoding": (encoding or Encoding.UTF8).wire_name,
                "lineEndings": (
                    line_endings or text_codec.detect_line_endings(content)
                ).value,
                "hasBom": has_bom or content.startswith("\ufeff"),
            }
            result.update(self._finish_write(owner_id, resolved, data, session_id))
            self._record_idempotent(owner_id, idempotency_key, "write", logical, result)
            return result

    # ---- edit ----------------------------------------------------
    def edit(
        self,
        owner_id: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        old_string: Optional[str] = None,
        new_string: Optional[str] = None,
        replace_all: bool = False,
        if_match: Optional[int] = None,
        idempotency_key: Optional[str] = None,
        session_id: Optional[str] = None,
    ) -> dict[str, Any]:
        if old_string is None:
            raise HomeSemanticError(
                "edit_invalid_argument",
                'old_string is required (use "" only when creating a new file)',
            )
        if new_string is None:
            raise HomeSemanticError("edit_invalid_argument", "new_string is required")
        old = text_codec.normalize_line_endings(old_string) or ""
        requested_new = text_codec.normalize_line_endings(new_string) or ""
        if old == requested_new:
            raise HomeSemanticError(
                "edit_no_change",
                "No changes to make: old_string and new_string are exactly the same.",
            )
        resolved = self._resolve_writable(owner_id, path, cwd)
        logical = resolved.logical_path
        with _owner_lock(self.store.db_path, owner_id):
            replay = self._idempotent_replay(owner_id, idempotency_key, "edit", logical)
            if replay is not None:
                return replay
            if self._has_symlink_component(resolved):
                raise HomeSemanticError(
                    "edit_symlink_refused",
                    f"Refusing to write through symlink: {logical}. "
                    "Resolve the symlink and pass the real target path explicitly.",
                )
            cas_retried = False
            for attempt in range(1, _CAS_MAX_ATTEMPTS + 1):
                outcome = self._edit_once(
                    owner_id,
                    resolved,
                    old=old,
                    requested_new=requested_new,
                    replace_all=replace_all,
                    if_match=if_match if attempt == 1 else None,
                    session_id=session_id,
                )
                if outcome["kind"] == "done":
                    result = outcome["result"]
                    result["attempts"] = attempt
                    result["casRetried"] = cas_retried or outcome["cas_retried"]
                    self._record_idempotent(
                        owner_id, idempotency_key, "edit", logical, result
                    )
                    return result
                # kind == "raced"：读-写窗口被外部写入者改动，重读重应用。
                cas_retried = True
                if attempt < _CAS_MAX_ATTEMPTS:
                    time.sleep(0.01 * attempt)
                    continue
                conflict_path = self._write_conflict_copy(
                    owner_id, resolved, outcome["data"], session_id
                )
                error = self._conflict(
                    owner_id, logical, if_match,
                    f"File kept changing while editing: {logical}. "
                    f"Proposed content saved to {conflict_path}.",
                )
                assert error.details is not None
                error.details["conflictPath"] = conflict_path
                error.details["attempts"] = attempt
                raise error
            raise AssertionError("unreachable")  # pragma: no cover

    def _edit_once(
        self,
        owner_id: str,
        resolved: ResolvedPath,
        *,
        old: str,
        requested_new: str,
        replace_all: bool,
        if_match: Optional[int],
        session_id: Optional[str],
    ) -> dict[str, Any]:
        logical = resolved.logical_path
        absolute = resolved.absolute_path
        exists = os.path.lexists(absolute)
        cas_retried = False

        if not exists:
            cas_retried = self._check_if_match(owner_id, logical, if_match, exists)
            if old == "":
                if cas_retried and if_match:
                    # 期望的版本已消失：不静默复活已删文件。
                    raise self._conflict(
                        owner_id, logical, if_match,
                        f"File version conflict: {logical} no longer exists.",
                    )
                return self._perform_edit(
                    owner_id, resolved,
                    original="", actual_old="", actual_new=requested_new,
                    new_content=requested_new, decoded=None,
                    replace_all=replace_all, strategy=None, candidate_count=None,
                    snapshot=(False, None), session_id=session_id,
                    cas_retried=cas_retried,
                )
            raise HomeSemanticError(
                "FILE_NOT_EXIST", f"File does not exist: {logical}"
            )
        if absolute.is_dir():
            raise HomeSemanticError(
                "FILE_NOT_EXIST", f"File path is a directory: {logical}"
            )
        if absolute.stat().st_size > MAX_EDIT_FILE_SIZE_BYTES:
            raise HomeSemanticError(
                "FILE_TOO_LARGE",
                "File is too large to edit (1GB). Maximum editable file size is 1GB.",
            )
        try:
            decoded = text_codec.read_text(absolute)
        except text_codec.UnsupportedTextError as error:
            raise HomeSemanticError(
                "FILE_UNSUPPORTED_ENCODING", f"{error.message}: {logical}"
            ) from error
        content = decoded.content
        snapshot = (True, hashlib.sha256(decoded.raw_bytes).hexdigest())
        cas_retried = self._check_if_match(
            owner_id, logical, if_match, exists, snapshot[1]
        )

        if old == "":
            if content.strip("".join(chr(c) for c in range(0x21))):
                raise HomeSemanticError(
                    "FILE_EXISTS_NO_OLD_STRING",
                    "Cannot create new file - file already exists.",
                )
            return self._perform_edit(
                owner_id, resolved,
                original=content, actual_old="", actual_new=requested_new,
                new_content=requested_new, decoded=decoded,
                replace_all=replace_all, strategy=None, candidate_count=None,
                snapshot=snapshot, session_id=session_id, cas_retried=cas_retried,
            )
        if absolute.name.endswith(".ipynb"):
            raise HomeSemanticError(
                "NOTEBOOK_FILE",
                "File is a Jupyter Notebook. Use the NotebookEdit to edit this file.",
            )

        match = edit_matcher.find(content, old, replace_all)
        if match.status == "not_found":
            raise HomeSemanticError(
                "OLD_STRING_NOT_FOUND",
                f"String to replace not found in file.\nString: {old}",
                details={"casRetried": cas_retried},
            )
        if match.ambiguous:
            raise HomeSemanticError(
                "AMBIGUOUS_REPLACE",
                self._ambiguous_message(match.candidate_count, old),
                details={
                    "matchStrategy": match.strategy,
                    "matchCandidateCount": match.candidate_count,
                    "casRetried": cas_retried,
                },
            )
        actual_old = match.actual_string or ""
        match_count = edit_matcher.count_occurrences(content, actual_old)
        if not replace_all and match_count > 1:
            raise HomeSemanticError(
                "AMBIGUOUS_REPLACE",
                self._ambiguous_message(match_count, old),
                details={
                    "matchStrategy": match.strategy,
                    "matchCandidateCount": match_count,
                    "casRetried": cas_retried,
                },
            )
        normalized_new = edit_matcher.normalize_replacement_for_match(
            match.strategy, requested_new
        )
        actual_new = edit_matcher.preserve_quote_style(old, actual_old, normalized_new)
        new_content = self._apply_edit(content, actual_old, actual_new, replace_all)
        return self._perform_edit(
            owner_id, resolved,
            original=content, actual_old=actual_old, actual_new=actual_new,
            new_content=new_content, decoded=decoded,
            replace_all=replace_all, strategy=match.strategy,
            candidate_count=match.candidate_count,
            snapshot=snapshot, session_id=session_id, cas_retried=cas_retried,
        )

    def _perform_edit(
        self,
        owner_id: str,
        resolved: ResolvedPath,
        *,
        original: str,
        actual_old: str,
        actual_new: str,
        new_content: str,
        decoded: Optional[DecodedText],
        replace_all: bool,
        strategy: Optional[str],
        candidate_count: Optional[int],
        snapshot: tuple[bool, Optional[str]],
        session_id: Optional[str],
        cas_retried: bool,
    ) -> dict[str, Any]:
        encoding = decoded.encoding if decoded else None
        line_endings = (
            decoded.line_endings
            if decoded
            else text_codec.detect_line_endings(original)
        )
        try:
            data = text_codec.encode(
                new_content, encoding, line_endings,
                has_bom=decoded.has_bom if decoded else False,
            )
        except Exception as error:
            raise HomeSemanticError(
                "FILE_UNSUPPORTED_ENCODING",
                f"{error}: {resolved.logical_path}",
            ) from error
        if not self._unchanged(resolved.absolute_path, snapshot):
            return {"kind": "raced", "data": data}
        text_codec.atomic_write(resolved.absolute_path, data)
        result: dict[str, Any] = {
            "filePath": resolved.logical_path,
            "path": resolved.logical_path,
            "oldString": actual_old,
            "newString": actual_new,
            "originalFile": original,
            "structuredPatch": structured_patch.create(original, new_content),
            "userModified": False,
            "replaceAll": replace_all,
            "encoding": (encoding or Encoding.UTF8).wire_name,
            "lineEndings": line_endings.value,
            "hasBom": decoded.has_bom if decoded else False,
        }
        if strategy is not None:
            result["matchStrategy"] = strategy
        if candidate_count is not None:
            result["matchCandidateCount"] = candidate_count
        result.update(self._finish_write(owner_id, resolved, data, session_id))
        return {"kind": "done", "result": result, "cas_retried": cas_retried}

    def _write_conflict_copy(
        self,
        owner_id: str,
        resolved: ResolvedPath,
        data: bytes,
        session_id: Optional[str],
    ) -> str:
        copy_logical = next_conflict_rel(
            resolved.logical_path,
            lambda candidate: os.path.lexists(
                resolved.home_dir.joinpath(*candidate.split("/"))
            ),
        )
        copy_absolute = resolved.home_dir.joinpath(*copy_logical.split("/"))
        text_codec.atomic_write(copy_absolute, data)
        stat_result = copy_absolute.stat()
        self.store.record_upsert(
            owner_id, copy_logical,
            size=len(data), mtime_ns=stat_result.st_mtime_ns,
            file_hash=hashlib.sha256(data).hexdigest(),
            source_session_id=session_id,
        )
        return copy_logical

    @staticmethod
    def _apply_edit(content: str, old: str, new: str, replace_all: bool) -> str:
        if new:
            return HomeToolOpsMixin._replace_literal(content, old, new, replace_all)
        # 删除连尾随换行一起删（Java applyEdit）。
        search = old + "\n" if not old.endswith("\n") and (old + "\n") in content else old
        return HomeToolOpsMixin._replace_literal(content, search, "", replace_all)

    @staticmethod
    def _replace_literal(content: str, search: str, replacement: str, replace_all: bool) -> str:
        if not search:
            return content
        if replace_all:
            return content.replace(search, replacement)
        index = content.find(search)
        if index < 0:
            return content
        return content[:index] + replacement + content[index + len(search):]

    @staticmethod
    def _ambiguous_message(match_count: int, old: str) -> str:
        if match_count > 0:
            return (
                f"Found {match_count} matches of the string to replace, but replace_all is false. "
                "To replace all occurrences, set replace_all to true. To replace only one occurrence, "
                f"please provide more context to uniquely identify the instance.\nString: {old}"
            )
        return "old_string is not unique in the file. Provide more surrounding context or set replace_all to true."

    # ---- glob ----------------------------------------------------
    def glob(
        self,
        owner_id: str,
        pattern: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        max_results: int = MAX_GLOB_RESULTS,
    ) -> dict[str, Any]:
        started = time.monotonic()
        trimmed = (pattern or "").strip()
        if not trimmed:
            raise HomeSemanticError(
                "glob_invalid_pattern", "Glob pattern must not be empty"
            )
        if max_results < 1:
            raise HomeSemanticError(
                "glob_invalid_pattern", "maxResults must be >= 1"
            )
        resolved = self.resolver.resolve(owner_id, path, cwd)
        if not resolved.absolute_path.is_dir():
            raise HomeSemanticError(
                "glob_invalid_path",
                f"Glob search path must be a directory: {resolved.logical_path or '.'}",
            )
        result = glob_support.search(
            resolved.absolute_path,
            trimmed,
            min(max_results, 1000),
            logical_prefix=resolved.logical_path,
        )
        prefix = resolved.logical_path
        filenames = [
            f"{prefix}/{rel}" if prefix else rel for rel in result.relative_paths
        ]
        return {
            "durationMs": max(0, int((time.monotonic() - started) * 1000)),
            "numFiles": len(filenames),
            "filenames": filenames,
            "truncated": result.truncated,
            "pattern": trimmed,
            "path": prefix,
            "homeVersion": self.store.home_version(owner_id),
        }

    # ---- grep ----------------------------------------------------
    def grep(
        self,
        owner_id: str,
        pattern: str,
        path: str = "",
        cwd: Optional[str] = None,
        *,
        glob: Optional[str] = None,
        output_mode: str = "files_with_matches",
        before_context: Optional[int] = None,
        after_context: Optional[int] = None,
        context: Optional[int] = None,
        show_line_numbers: bool = True,
        only_matching: bool = False,
        ignore_case: bool = False,
        type: Optional[str] = None,
        head_limit: Optional[int] = None,
        offset: Optional[int] = None,
        multiline: bool = False,
        timeout_ms: int = text_search.DEFAULT_TIMEOUT_MS,
    ) -> dict[str, Any]:
        # pattern 不 trim（毛病修法）：带首尾空格按字面搜。
        if pattern is None or pattern == "":
            raise HomeSemanticError(
                "grep_invalid_pattern", "Grep pattern must not be empty"
            )
        mode = (output_mode or "files_with_matches").strip()
        if mode not in ("content", "files_with_matches", "count"):
            raise HomeSemanticError(
                "grep_invalid_pattern",
                "output_mode must be one of: content, files_with_matches, count",
            )
        if head_limit is not None and head_limit < 0:
            raise HomeSemanticError("grep_invalid_pattern", "head_limit must be >= 0")
        if offset is not None and offset < 0:
            raise HomeSemanticError("grep_invalid_pattern", "offset must be >= 0")
        resolved = self.resolver.resolve(owner_id, path, cwd)
        request = text_search.GrepRequest(
            path=resolved.absolute_path,
            pattern=pattern,
            glob=glob,
            output_mode=mode,
            before_context=before_context,
            after_context=after_context,
            context=context,
            show_line_numbers=show_line_numbers,
            only_matching=only_matching,
            ignore_case=ignore_case,
            type=type.strip() if type else None,
            head_limit=head_limit,
            offset=offset,
            multiline=multiline,
            timeout_ms=timeout_ms,
            logical_prefix=resolved.logical_path,
        )
        try:
            result = text_search.search(request)
        except text_search.SearchError as error:
            # 错误消息不得漏宿主机绝对路径，换回逻辑路径。
            message = error.message.replace(
                str(resolved.absolute_path), resolved.logical_path or "."
            )
            raise HomeSemanticError(
                error.error_code, message, status_code=error.status_code
            ) from error

        root_is_file = resolved.absolute_path.is_file()

        def to_logical(file: Path) -> str:
            if root_is_file:
                return resolved.logical_path
            try:
                rel = Path(os.path.relpath(file, resolved.absolute_path)).as_posix()
            except ValueError:
                rel = file.name
            return f"{resolved.logical_path}/{rel}" if resolved.logical_path else rel

        filenames = [to_logical(file) for file in result.files]
        entries = [
            {
                "path": to_logical(entry.path),
                "lineNumber": entry.line_number,
                "text": entry.text,
                "matched": entry.matched,
                "count": entry.count,
            }
            for entry in result.entries
        ]
        data: dict[str, Any] = {
            "mode": result.mode,
            "durationMs": result.duration_ms,
            "numFiles": len(filenames),
            "filenames": filenames if mode == "files_with_matches" else [],
            "entries": entries,
            "engine": result.engine,
            "truncated": result.truncated,
            "homeVersion": self.store.home_version(owner_id),
        }
        if mode == "content":
            lines_out = []
            for entry in entries:
                if show_line_numbers and entry["lineNumber"] is not None:
                    lines_out.append(
                        f"{entry['path']}:{entry['lineNumber']}:{entry['text'] or ''}"
                    )
                else:
                    lines_out.append(f"{entry['path']}:{entry['text'] or ''}")
            data["content"] = "\n".join(lines_out)
            data["numLines"] = len(entries)
            data["numMatches"] = result.num_matches
        elif mode == "count":
            data["content"] = "\n".join(
                f"{entry['path']}:{entry['count'] or 0}" for entry in entries
            )
            data["numMatches"] = result.num_matches
        else:
            data["numMatches"] = result.num_matches
        if result.applied_limit is not None:
            data["appliedLimit"] = result.applied_limit
        if result.applied_offset is not None:
            data["appliedOffset"] = result.applied_offset
        return data
