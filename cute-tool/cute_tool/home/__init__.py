# -*- coding: utf-8 -*-
"""用户 Home 文件服务（共享根目录迁移阶段 1，Python 侧）。

Home 磁盘真相只在 Python 节点：路径解析/守卫、索引与变更日志、
stat/list/tree/read 只读 API 骨架都在本包；写路径与工具语义
在后续阶段接入同一套解析与记账。
"""
from .config import HomeConfig
from .denylist import is_denied_logical
from .models import (
    HomeError,
    HomeForbiddenError,
    HomeIsDirError,
    HomeNotDirError,
    HomeNotFoundError,
    HomePathError,
    HomeTooLargeError,
    ResolvedPath,
)
from .paths import HomeResolver, validate_owner_id
from .service import HomeService
from .store import HomeStore

__all__ = [
    "HomeConfig",
    "HomeError",
    "HomeForbiddenError",
    "HomeIsDirError",
    "HomeNotDirError",
    "HomeNotFoundError",
    "HomePathError",
    "HomeResolver",
    "HomeService",
    "HomeStore",
    "HomeTooLargeError",
    "ResolvedPath",
    "is_denied_logical",
    "validate_owner_id",
]
