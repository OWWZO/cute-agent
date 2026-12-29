# -*- coding: utf-8 -*-
"""Home 密钥类文件 denylist（共享根目录迁移计划第 4 节黑名单的密钥类）。

规则来源：计划第 4 节只点了 ``.env`` / ``*.key`` / ``*secret*`` 等；
Java 侧 ``WorkspacePathGuard`` 并无文件 denylist（只有根目录与
symlink 逃逸守卫），Java 唯一既有敏感路径枚举是
``SkillThreatScanner`` 的凭据文件规则（``.ssh/id_rsa``、
``.aws/credentials``、``.netrc``、``.git-credentials``、
``id_ed25519``）。本清单是两者并集，不另造一套。

匹配语义（将来 E2B 同步黑名单共用同一函数）：
- 按逻辑路径逐段匹配，任一段命中即整条路径拒绝（gitignore 式：
  命中目录名则其子树全部拒绝）。
- 大小写不敏感（Windows 文件系统）：段名 casefold 后匹配。
- Windows 尾随点/空格与 NTFS ADS（``name:stream``）先剥掉再匹配，
  防 ``.netrc.`` / ``cert.pem:ads`` 这类绕过；symlink 别名由
  调用方对解析后的真实相对路径再查一遍（见 paths.HomeResolver）。
"""
from __future__ import annotations

from fnmatch import fnmatchcase
from pathlib import Path
from typing import Iterable

from .models import HomeForbiddenError

#: 命中即整棵子树拒绝的目录名。
DENIED_DIR_NAMES = frozenset({".ssh", ".aws", ".gnupg"})

#: 文件名 glob（小写；匹配前段名已 casefold）。
DENIED_NAME_PATTERNS = (
    ".env*",
    "*.pem",
    "*.key",
    "credentials*",
    "*secret*",
    "id_rsa*",
    "id_ed25519*",
    "id_ecdsa*",
    "id_dsa*",
    ".netrc",
    "_netrc",
    ".git-credentials",
)


def _normalize_segment(segment: str) -> str:
    # ADS 只取冒号前的主文件名；Win32 打开文件时剥尾随点/空格。
    return segment.split(":", 1)[0].rstrip(" .").casefold()


def is_denied_segment(segment: str) -> bool:
    normalized = _normalize_segment(segment)
    if not normalized:
        return False
    if normalized in DENIED_DIR_NAMES:
        return True
    return any(
        fnmatchcase(normalized, pattern) for pattern in DENIED_NAME_PATTERNS
    )


def is_denied_parts(parts: Iterable[str]) -> bool:
    return any(is_denied_segment(part) for part in parts)


def is_denied_logical(logical_path: str) -> bool:
    if not logical_path:
        return False
    return is_denied_parts(logical_path.split("/"))


def ensure_not_denied(logical_path: str) -> None:
    if is_denied_logical(logical_path):
        raise HomeForbiddenError(
            f"path is denied by Home denylist: {logical_path}"
        )


def ensure_real_not_denied(absolute: Path, root: Path, logical_path: str) -> None:
    """symlink 别名防线：真实目标相对根的任一段命中同样拒绝。

    真实目标不在根内时不在这里处理（逃逸由路径守卫先行拒绝）；
    这里只补「逻辑名无害、真实名命中」一格。
    """
    try:
        relative = Path(absolute).relative_to(Path(root))
    except ValueError:
        return
    if is_denied_parts(relative.parts):
        raise HomeForbiddenError(
            f"path is denied by Home denylist: {logical_path}"
        )
