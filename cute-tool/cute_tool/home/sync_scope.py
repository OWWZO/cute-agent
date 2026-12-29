# -*- coding: utf-8 -*-
"""全 Home 同步范围谓词（共享根目录迁移计划第 4 节，阶段 4 步骤 1）。

整个 Home 都同步到 E2B，只排除黑名单。黑名单是四类并集：

- 密钥类：``denylist.py`` 的同一套规则（不另造一份）；
- 依赖目录：``node_modules`` / ``.venv`` / ``venv``（任意层级）；
- 编译/构建产物目录：``target`` / ``__pycache__`` / ``.git`` /
  ``.cache`` / ``.pytest_cache`` / ``.mypy_cache`` / ``dist`` /
  ``build``（任意层级，沿用既有会话同步的跳过集）；
- Home 根下的内部临时区：``.cute/tmp`` / ``.cute/trash`` /
  ``.cute/worktrees``（根锚定，嵌套项目自己的 ``.cute`` 不受影响），
  以及代码执行瞬态源文件 ``__last_source__.py`` /
  ``__code_execution__.py``（任意层级）。

明确放行：``.cute/artifacts``（CLI 产物，王 2026-12-29 定）与一般
隐藏文件/目录（``.hidden``、``.config/...``）——这与既有会话同步
「任一段以点开头即跳过」的旧语义不同，新 Home 镜像才用本谓词，
旧 ``SessionWorkspaceMirror`` 路径不切换。

匹配语义与 denylist 一致：逐段、大小写不敏感（Windows），段名先
剥 NTFS ADS（``name:stream``）与尾随点/空格再匹配，防
``node_modules.`` / ``.env:ads`` 这类绕过。入参是 Home 相对 POSIX
逻辑路径；``.`` 与空段折叠，``..`` 段直接判不可同步（调用方应先
归一，谓词不替它猜）。

远端脚本注入：沙箱里没有 cute_tool 包，谓词必须能序列化进
``python -c`` 脚本。``sync_scope_constants()`` 给 JSON 可序列化的
常量表，``remote_predicate_source()`` 给自包含的 Python 源码
（定义 ``is_syncable_rel`` / ``is_syncable_dir_rel``），两者都由
本模块同一组常量生成；本地与远端语义一致性由
``tests/test_home_sync_scope.py`` 对同一语料双跑保证。
"""
from __future__ import annotations

from typing import Any, Optional

from .denylist import (
    DENIED_DIR_NAMES,
    DENIED_NAME_PATTERNS,
    _normalize_segment,
    is_denied_segment,
)

#: 依赖目录（任意层级命中即整棵子树不同步）。
DEPENDENCY_DIR_NAMES = ("node_modules", ".venv", "venv")

#: 编译/构建产物目录（任意层级；dist/build 沿用旧同步集继续跳）。
BUILD_DIR_NAMES = (
    "target",
    "__pycache__",
    ".git",
    ".cache",
    ".pytest_cache",
    ".mypy_cache",
    "dist",
    "build",
)

#: 任意层级跳过的目录名并集（小写，匹配前段名已 casefold）。
SYNC_SKIP_DIR_NAMES = frozenset(DEPENDENCY_DIR_NAMES + BUILD_DIR_NAMES)

#: Home 根锚定的内部临时区前缀（段元组形式）。
CUTE_SKIP_PREFIXES = (
    (".cute", "tmp"),
    (".cute", "trash"),
    (".cute", "worktrees"),
)

#: 代码执行瞬态源文件（任意层级同名即跳过，含其子树）。
TRANSIENT_FILE_NAMES = frozenset(
    {"__last_source__.py", "__code_execution__.py"}
)


def _split_rel(rel: Any) -> Optional[list[str]]:
    """拆 Home 相对路径为段；根（空/``.``）返回 ``[]``，非法返回 None。"""
    if rel is None:
        return None
    text = str(rel).replace("\\", "/")
    if "\x00" in text:
        return None
    parts: list[str] = []
    for segment in text.split("/"):
        if segment in ("", "."):
            continue
        if segment == "..":
            return None
        parts.append(segment)
    return parts


def _is_blocked_parts(parts: list[str]) -> bool:
    normalized = [_normalize_segment(part) for part in parts]
    for segment in normalized:
        if segment in SYNC_SKIP_DIR_NAMES or segment in TRANSIENT_FILE_NAMES:
            return True
    for prefix in CUTE_SKIP_PREFIXES:
        if tuple(normalized[: len(prefix)]) == prefix:
            return True
    return any(is_denied_segment(part) for part in parts)


def is_syncable(rel: Any) -> bool:
    """文件相对路径是否进同步范围。根路径本身不是文件，返回 False。"""
    parts = _split_rel(rel)
    if not parts:
        return False
    return not _is_blocked_parts(parts)


def is_syncable_dir(rel: Any) -> bool:
    """目录相对路径是否值得进入扫描（剪枝谓词）。

    根目录恒 True；``.cute`` 本身 True（artifacts 在里面），
    ``.cute/tmp`` 等 False。被剪掉的目录其子树全部不同步，
    与 ``is_syncable`` 对子树文件的判定一致。
    """
    parts = _split_rel(rel)
    if parts is None:
        return False
    if not parts:
        return True
    return not _is_blocked_parts(parts)


def sync_scope_constants() -> dict[str, Any]:
    """JSON 可序列化的常量表，供远端脚本/配置注入。"""
    return {
        "denied_dir_names": sorted(DENIED_DIR_NAMES),
        "denied_name_patterns": list(DENIED_NAME_PATTERNS),
        "skip_dir_names": sorted(SYNC_SKIP_DIR_NAMES),
        "cute_skip_prefixes": [list(prefix) for prefix in CUTE_SKIP_PREFIXES],
        "transient_file_names": sorted(TRANSIENT_FILE_NAMES),
    }


def remote_predicate_source() -> str:
    """生成自包含远端谓词源码，语义与本地 ``is_syncable*`` 一致。

    注入方式：把返回值拼进远端 ``python -c`` 脚本头部，之后直接
    调用 ``is_syncable_rel(rel)`` / ``is_syncable_dir_rel(rel)``。
    常量以 repr 嵌入，不依赖远端有 cute_tool 包。
    """
    constants = sync_scope_constants()
    return (
        "from fnmatch import fnmatchcase as _sync_fnmatch\n"
        f"_SYNC_DENIED_DIRS = frozenset({constants['denied_dir_names']!r})\n"
        f"_SYNC_DENIED_PATTERNS = tuple({constants['denied_name_patterns']!r})\n"
        f"_SYNC_SKIP_DIRS = frozenset({constants['skip_dir_names']!r})\n"
        f"_SYNC_CUTE_PREFIXES = tuple(tuple(p) for p in {constants['cute_skip_prefixes']!r})\n"
        f"_SYNC_TRANSIENT = frozenset({constants['transient_file_names']!r})\n"
        "def _sync_norm(segment):\n"
        "    return segment.split(':', 1)[0].rstrip(' .').casefold()\n"
        "def _sync_parts(rel):\n"
        "    if rel is None:\n"
        "        return None\n"
        "    text = str(rel).replace('\\\\', '/')\n"
        "    if '\\x00' in text:\n"
        "        return None\n"
        "    parts = []\n"
        "    for segment in text.split('/'):\n"
        "        if segment in ('', '.'):\n"
        "            continue\n"
        "        if segment == '..':\n"
        "            return None\n"
        "        parts.append(segment)\n"
        "    return parts\n"
        "def _sync_blocked(parts):\n"
        "    normalized = [_sync_norm(p) for p in parts]\n"
        "    for segment in normalized:\n"
        "        if segment in _SYNC_SKIP_DIRS or segment in _SYNC_TRANSIENT:\n"
        "            return True\n"
        "        if segment in _SYNC_DENIED_DIRS:\n"
        "            return True\n"
        "        if any(_sync_fnmatch(segment, pat) for pat in _SYNC_DENIED_PATTERNS):\n"
        "            return True\n"
        "    for prefix in _SYNC_CUTE_PREFIXES:\n"
        "        if tuple(normalized[:len(prefix)]) == prefix:\n"
        "            return True\n"
        "    return False\n"
        "def is_syncable_rel(rel):\n"
        "    parts = _sync_parts(rel)\n"
        "    if not parts:\n"
        "        return False\n"
        "    return not _sync_blocked(parts)\n"
        "def is_syncable_dir_rel(rel):\n"
        "    parts = _sync_parts(rel)\n"
        "    if parts is None:\n"
        "        return False\n"
        "    if not parts:\n"
        "        return True\n"
        "    return not _sync_blocked(parts)\n"
    )


__all__ = [
    "BUILD_DIR_NAMES",
    "CUTE_SKIP_PREFIXES",
    "DEPENDENCY_DIR_NAMES",
    "SYNC_SKIP_DIR_NAMES",
    "TRANSIENT_FILE_NAMES",
    "is_syncable",
    "is_syncable_dir",
    "remote_predicate_source",
    "sync_scope_constants",
]
