# -*- coding: utf-8 -*-
"""Home 路径解析与守卫：owner + Home 相对逻辑路径 -> 本机绝对路径。

规则（迁移计划 3.2/3.3，阶段 1）：
- owner 只允许 ``[A-Za-z0-9_-]+``，Home = ``<root>/<owner>/home``。
- path 相对 cwd 解析（cwd 本身相对 Home）；path/cwd 都必须是相对
  逻辑路径：拒绝绝对路径、盘符、UNC、``~``、NUL 与 ``..`` 逃逸。
  段名原样保留（不改名、不清洗大小写/空格/中文）。
- ``skills/<name>/...`` 是虚拟路径：先查 Home ``skills/``，未命中
  回退系统技能根且标记 readonly。path 以 ``skills/`` 开头时按
  Home 根相对解释（不拼 cwd）；cwd 在 ``skills/<name>`` 内时
  相对路径同样走虚拟语义。
- symlink 逃逸由 ``util.path_safety.resolve_within_root`` 兜底：
  解析后的真实路径必须仍在对应根（Home 或系统技能根）之内，
  借 symlink 跳到别的 owner 同样拒绝。
- 密钥类 denylist（``denylist.py``）：归一后的逻辑路径任一段命中
  即拒绝（不查存在性、无存在性 oracle）；symlink 别名再按真实
  目标相对根的段查一遍。stat/list/tree/read 共用此守卫。
"""
from __future__ import annotations

import os
import re
from pathlib import Path

from cute_tool.util.path_safety import resolve_within_root

from .config import HomeConfig
from .denylist import ensure_not_denied, ensure_real_not_denied
from .models import HomePathError, ReadableRoot, ResolvedPath

_OWNER_RE = re.compile(r"^[A-Za-z0-9_-]+$")
_DRIVE_RE = re.compile(r"^[A-Za-z]:")


def validate_owner_id(owner_id: object) -> str:
    text = owner_id if isinstance(owner_id, str) else ""
    if not _OWNER_RE.fullmatch(text):
        raise HomePathError(f"invalid ownerId: {owner_id!r}")
    return text


def _split_logical(value: object, *, label: str) -> list[str]:
    """把相对逻辑路径拆成段；非法形态直接抛 HomePathError。

    ``.`` 与空段折叠，``..`` 保留给调用方做栈式归一（是否逃逸
    取决于与 cwd 拼接后的整体，而不是单段）。
    """
    if value is None:
        return []
    if not isinstance(value, str):
        raise HomePathError(f"{label} must be a string")
    if "\x00" in value:
        raise HomePathError(f"{label} must not contain NUL")
    # 段名原样保留：不 strip、不改名，空格/大小写/中文都照单全收。
    text = value
    if not text or text == ".":
        return []
    if (
        text in ("~",)
        or text.startswith(("~/", "~\\", "/", "\\"))
        or _DRIVE_RE.match(text)
    ):
        raise HomePathError(f"{label} must be a relative logical path: {value!r}")
    parts: list[str] = []
    for segment in text.replace("\\", "/").split("/"):
        if segment in ("", "."):
            continue
        if _DRIVE_RE.match(segment):
            raise HomePathError(f"{label} must not contain a drive segment: {value!r}")
        parts.append(segment)
    return parts


def _normalize(base: list[str], parts: list[str], *, label: str) -> list[str]:
    stack = list(base)
    for segment in parts:
        if segment == "..":
            if not stack:
                raise HomePathError(f"{label} escapes Home root")
            stack.pop()
        else:
            stack.append(segment)
    return stack


class HomeResolver:
    def __init__(self, root: Path, system_skill_root: Path):
        self.root = Path(root).expanduser().resolve()
        self.system_skill_root = Path(system_skill_root).expanduser().resolve()

    @classmethod
    def from_config(cls, config: HomeConfig) -> "HomeResolver":
        return cls(config.root, config.system_skill_root)

    def home_dir(self, owner_id: str) -> Path:
        owner = validate_owner_id(owner_id)
        try:
            return resolve_within_root(self.root, owner, "home", label="home")
        except ValueError as error:
            raise HomePathError(str(error)) from error

    def readable_roots(self, owner_id: str) -> list[ReadableRoot]:
        """多可读根：用户 Home（可写）+ 系统技能根（只读）。"""
        return [
            ReadableRoot(self.home_dir(owner_id), readonly=False, kind="home"),
            ReadableRoot(self.system_skill_root, readonly=True, kind="system_skill"),
        ]

    def resolve(
        self,
        owner_id: str,
        path: str | None = "",
        cwd: str | None = None,
    ) -> ResolvedPath:
        owner = validate_owner_id(owner_id)
        home_dir = self.home_dir(owner)
        cwd_parts = _normalize([], _split_logical(cwd, label="cwd"), label="cwd")
        path_parts = _split_logical(path, label="path")
        # Home-root relative heads (workspace/memory/skills/.cute and the
        # root MEMORY.md) resolve from the Home root, never cwd-joined:
        # the model naturally writes workspace/xxx while cwd=workspace,
        # and cwd-joining produced workspace/workspace/xxx. Same rule as
        # the frontend homePreviewUrl extraction. An explicit ./ prefix
        # is the escape hatch for a real same-named subdir under cwd.
        explicit_cwd_relative = isinstance(path, str) and path.replace(
            "\\", "/"
        ).startswith("./")
        root_relative = not explicit_cwd_relative and bool(path_parts) and (
            path_parts[0] in ("workspace", "memory", "skills", ".cute")
            or path_parts == ["MEMORY.md"]
        )
        # skills/<name>/... 虚拟路径按 Home 根相对解释，不拼 cwd。
        if root_relative:
            logical = _normalize([], path_parts, label="path")
        else:
            logical = _normalize(cwd_parts, path_parts, label="path")
        logical_path = "/".join(logical)
        ensure_not_denied(logical_path)

        if len(logical) >= 2 and logical[0] == "skills":
            home_candidate = self._within(home_dir, logical)
            if os.path.lexists(home_candidate):
                ensure_real_not_denied(home_candidate, home_dir, logical_path)
                return ResolvedPath(
                    owner, logical_path, home_candidate, home_dir,
                    readonly=False, source="home", root_dir=home_dir,
                )
            system_candidate = self._within(
                self.system_skill_root, logical[1:]
            )
            if os.path.lexists(system_candidate):
                ensure_real_not_denied(
                    system_candidate, self.system_skill_root, logical_path
                )
                return ResolvedPath(
                    owner, logical_path, system_candidate, home_dir,
                    readonly=True, source="system_skill",
                    root_dir=self.system_skill_root,
                )
            # 两边都没有：按 Home 路径返回，stat 给 exists:false、
            # read/list 给 HOME_NOT_FOUND，不假装系统技能存在。
            ensure_real_not_denied(home_candidate, home_dir, logical_path)
            return ResolvedPath(
                owner, logical_path, home_candidate, home_dir,
                readonly=False, source="home", root_dir=home_dir,
            )

        candidate = self._within(home_dir, logical)
        ensure_real_not_denied(candidate, home_dir, logical_path)
        return ResolvedPath(
            owner, logical_path, candidate, home_dir,
            readonly=False, source="home", root_dir=home_dir,
        )

    @staticmethod
    def _within(root: Path, parts: list[str]) -> Path:
        try:
            return resolve_within_root(root, *parts, label="path")
        except ValueError as error:
            raise HomePathError(str(error)) from error
