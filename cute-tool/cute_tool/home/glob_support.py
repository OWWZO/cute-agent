# -*- coding: utf-8 -*-
"""Glob 匹配与遍历（阶段 2 子段 A，手写移植 Java WorkspaceGlobSupport）。

不用标准库 glob/pathlib/fnmatch：语义与自研版对不齐。翻译规则
与 Java compileGlob 逐字对应：``**/`` 匹配零层目录、``**`` 跨
目录、``*``/``?`` 不跨 ``/``、``{a,b}`` 字面 alternation（内部
不再展开通配）、无 ``/`` 的 pattern 按文件名全深度匹配。
**不支持字符类** ``[abc]`` 与 extglob/否定——方括号按字面匹配
（毛病清单：不修，工具描述写明）。遍历跳 VCS 六目录与 symlink，
不读 .gitignore、不跳隐藏/node_modules；全量收集后 mtime 倒序、
同时间路径序，截断报 truncated。Home denylist 命中的文件/目录
在此隐藏（Java 本地版无 denylist，Python 侧统一守卫）。
"""
from __future__ import annotations

import os
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Optional

from .denylist import is_denied_logical
from .models import HomeError

VCS_DIRECTORIES = frozenset({".git", ".svn", ".hg", ".bzr", ".jj", ".sl"})
_REGEX_SPECIALS = "\\^$.*+?()[]{}|"


@dataclass(frozen=True)
class GlobSearchResult:
    files: list[Path]
    relative_paths: list[str]  # 相对搜索根，POSIX
    truncated: bool


def normalize_pattern(pattern: str) -> str:
    normalized = pattern.replace("\\", "/")
    if normalized.startswith("./"):
        normalized = normalized[2:]
    return normalized


def _escape_regex_char(char: str) -> str:
    return "\\" + char if char in _REGEX_SPECIALS else char


def _escape_regex_chars(value: str) -> str:
    return "".join(_escape_regex_char(char) for char in value)


def compile_glob(pattern: str) -> re.Pattern:
    normalized = normalize_pattern(pattern)
    regex = ["^"]
    index = 0
    while index < len(normalized):
        current = normalized[index]
        nxt = normalized[index + 1] if index + 1 < len(normalized) else "\0"
        if current == "*":
            if nxt == "*":
                after = normalized[index + 2] if index + 2 < len(normalized) else "\0"
                if after == "/":
                    regex.append("(?:.*/)?")
                    index += 3
                else:
                    regex.append(".*")
                    index += 2
            else:
                regex.append("[^/]*")
                index += 1
            continue
        if current == "?":
            regex.append("[^/]")
            index += 1
            continue
        if current == "{":
            end = normalized.find("}", index + 1)
            if end > index:
                parts = normalized[index + 1 : end].split(",")
                regex.append(
                    "(?:" + "|".join(_escape_regex_chars(part) for part in parts) + ")"
                )
                index = end + 1
                continue
        regex.append(_escape_regex_char(current))
        index += 1
    regex.append("$")
    try:
        return re.compile("".join(regex))
    except re.error as error:
        raise HomeError(f"Invalid glob pattern: {pattern}") from error


def matches(
    compiled: re.Pattern, normalized_pattern: str, relative_path: str, file_name: str
) -> bool:
    if compiled.match(relative_path):
        return True
    return "/" not in normalized_pattern and compiled.match(file_name) is not None


def _path_sort_key(path: Path) -> tuple[str, str]:
    # Java 用 Collator(Locale.ROOT) 后再原始串定序；Python 无等价
    # Collator，用 casefold 近似（已知差异：仅同 mtime 时排序）。
    normalized = str(path).replace("\\", "/")
    return (normalized.casefold(), normalized)


def search(
    search_root: Path,
    pattern: str,
    max_results: int,
    *,
    logical_prefix: str = "",
    denied: Callable[[str], bool] = is_denied_logical,
) -> GlobSearchResult:
    """在 search_root 下全量收集匹配文件。

    ``logical_prefix`` 是搜索根的 Home 逻辑路径，denylist 按完整
    逻辑路径判（搜索根在子目录时祖先段命中也隐藏）。
    """
    normalized_pattern = normalize_pattern(pattern)
    compiled = compile_glob(pattern)
    root = Path(search_root)
    found: list[tuple[Path, str, int]] = []  # abs, rel posix, mtime_ms

    def visit(directory: Path, rel_prefix: str) -> None:
        try:
            with os.scandir(directory) as iterator:
                entries = list(iterator)
        except OSError:
            return
        for entry in entries:
            rel = f"{rel_prefix}/{entry.name}" if rel_prefix else entry.name
            logical = f"{logical_prefix}/{rel}" if logical_prefix else rel
            try:
                if entry.is_symlink():
                    continue
                if entry.is_dir(follow_symlinks=False):
                    if entry.name in VCS_DIRECTORIES:
                        continue
                    if denied(logical):
                        continue
                    visit(Path(entry.path), rel)
                elif entry.is_file(follow_symlinks=False):
                    if denied(logical):
                        continue
                    if matches(compiled, normalized_pattern, rel, entry.name):
                        mtime_ms = entry.stat(follow_symlinks=False).st_mtime_ns // 1_000_000
                        found.append((Path(entry.path), rel, mtime_ms))
            except OSError:
                continue

    visit(root, "")
    found.sort(key=lambda item: (-item[2], _path_sort_key(item[0])))
    truncated = len(found) > max_results
    page = found[:max_results]
    return GlobSearchResult(
        files=[item[0] for item in page],
        relative_paths=[item[1] for item in page],
        truncated=truncated,
    )
