# -*- coding: utf-8 -*-
"""Home 文件服务配置：调用期读 env，不在 import 期冻结。

- ``CUTE_HOME_ROOT``：所有用户 Home 的父目录，默认 ``<cute-tool>/home-data``，
  单个用户 Home 为 ``<root>/<ownerId>/home``。
- ``CUTE_HOME_DB_PATH``：索引/变更日志 SQLite，默认 ``<root>/.cute/home.db``
  （与 Home 磁盘同机，见迁移计划 5.1）。
- 系统技能根复用既有口径：``SKILL_LIBRARY_ROOT`` / ``SKILL_DIR``，
  都没配时回退仓库 ``runtime/skills``
  （与 ``tool/e2b_skill_sync.resolve_configured_skill_root`` 一致）。
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

from cute_tool.util.env import env_str, env_str_any

# cute_tool/home/config.py -> parents[2] 是 cute-tool/，parents[3] 是仓库根。
_CUTE_TOOL_DIR = Path(__file__).resolve().parents[2]
_REPO_ROOT = Path(__file__).resolve().parents[3]


def home_root() -> Path:
    raw = env_str("CUTE_HOME_ROOT")
    if raw:
        return Path(raw).expanduser().resolve()
    return (_CUTE_TOOL_DIR / "home-data").resolve()


def home_db_path(root: Path | None = None) -> Path:
    raw = env_str("CUTE_HOME_DB_PATH")
    if raw:
        return Path(raw).expanduser().resolve()
    return ((root or home_root()) / ".cute" / "home.db").resolve()


def system_skill_root() -> Path:
    raw = env_str_any("SKILL_LIBRARY_ROOT", "SKILL_DIR")
    if raw:
        return Path(raw).expanduser().resolve()
    return (_REPO_ROOT / "runtime" / "skills").resolve()


@dataclass(frozen=True)
class HomeConfig:
    root: Path
    db_path: Path
    system_skill_root: Path

    @classmethod
    def from_env(cls) -> "HomeConfig":
        root = home_root()
        return cls(
            root=root,
            db_path=home_db_path(root),
            system_skill_root=system_skill_root(),
        )
