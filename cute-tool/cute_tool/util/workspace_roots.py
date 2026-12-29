# -*- coding: utf-8 -*-
"""Shared policy for allowed session workspace roots."""

from __future__ import annotations

import os
from pathlib import Path

from cute_tool.util.path_safety import is_path_within_root


_CUTE_TOOL_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_SKILL_OUTPUT = _CUTE_TOOL_ROOT / "skilloutput"


def allowed_workspace_roots() -> tuple[Path, ...]:
    """Return the configured workspace roots shared by remote file tools.

    Home 父目录（``CUTE_HOME_ROOT`` 或默认 ``<cute-tool>/home-data``）
    一并纳入：direct_code_execution 的 workspace_root 已是
    ``home-data/<userId>/home`` 形态（阶段 4）。
    """
    roots = [DEFAULT_SKILL_OUTPUT]
    home_root_env = (os.getenv("CUTE_HOME_ROOT") or "").strip()
    if home_root_env:
        roots.append(Path(home_root_env).expanduser().resolve())
    else:
        roots.append((_CUTE_TOOL_ROOT / "home-data").resolve())
    multi_root = (os.getenv("CODE_EXECUTION_WORKSPACE_ROOTS") or "").strip()
    if multi_root:
        roots.extend(
            Path(item).expanduser().resolve()
            for item in multi_root.split(os.pathsep)
            if item.strip()
        )
    for env_name in (
        "CODE_EXECUTION_WORKSPACE_ROOT",
        "SKILL_OUTPUT_ROOT",
        "CUTE_SKILL_OUTPUT_ROOT",
    ):
        value = (os.getenv(env_name) or "").strip()
        if value:
            roots.append(Path(value).expanduser().resolve())
    return tuple(dict.fromkeys(root.resolve() for root in roots))


def is_allowed_workspace_root(root: str | Path) -> bool:
    """Check a resolved workspace root against the shared allowlist."""
    return any(is_path_within_root(root, allowed) for allowed in allowed_workspace_roots())
