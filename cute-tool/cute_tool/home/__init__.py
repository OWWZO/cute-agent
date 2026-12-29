# -*- coding: utf-8 -*-
"""用户 Home 文件服务（共享根目录迁移阶段 1，Python 侧）。

Home 磁盘真相只在 Python 节点：路径解析/守卫、索引与变更日志、
stat/list/tree/read（阶段 1）与 write/edit/glob/grep 工具语义
（阶段 2 子段 A）都在本包，共用同一套解析、denylist 与记账。
"""
from .config import HomeConfig
from .denylist import is_denied_logical
from .models import (
    HomeConflictError,
    HomeError,
    HomeForbiddenError,
    HomeIsDirError,
    HomeNotDirError,
    HomeNotFoundError,
    HomePathError,
    HomeSemanticError,
    HomeTooLargeError,
    ResolvedPath,
)
from .paths import HomeResolver, validate_owner_id
from .service import HomeService
from .store import HomeStore
from .sync_scope import is_syncable, is_syncable_dir

__all__ = [
    "HomeConfig",
    "HomeConflictError",
    "HomeError",
    "HomeForbiddenError",
    "HomeIsDirError",
    "HomeNotDirError",
    "HomeNotFoundError",
    "HomePathError",
    "HomeResolver",
    "HomeSemanticError",
    "HomeService",
    "HomeStore",
    "HomeTooLargeError",
    "ResolvedPath",
    "is_denied_logical",
    "is_syncable",
    "is_syncable_dir",
    "validate_owner_id",
]
