# -*- coding: utf-8 -*-
"""Home 文件服务领域模型与错误类型。

错误码是 Java ``HomeFileClient`` 的契约面：HTTP 状态与 ``errorCode``
成对固定，message 只给人看、不参与程序判断。
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path


class HomeError(Exception):
    """Home API 可预期错误基类。"""

    status_code: int = 400
    error_code: str = "HOME_PATH_INVALID"

    def __init__(self, message: str):
        super().__init__(message)
        self.message = message


class HomePathError(HomeError):
    status_code = 400
    error_code = "HOME_PATH_INVALID"


class HomeForbiddenError(HomePathError):
    """密钥类 denylist 命中（见 denylist.py）。

    线契约与路径非法同码（400 / ``HOME_PATH_INVALID``）：Java
    ``HomeFileClient`` 已把该码转成 ``WorkspaceAccessException``
    给 Agent，新增错误码只会让它落进通用失败分支；类型上单列
    供后续阶段区分。
    """


class HomeNotFoundError(HomeError):
    status_code = 404
    error_code = "HOME_NOT_FOUND"


class HomeNotDirError(HomeError):
    status_code = 400
    error_code = "HOME_NOT_DIR"


class HomeIsDirError(HomeError):
    status_code = 400
    error_code = "HOME_IS_DIR"


class HomeTooLargeError(HomeError):
    status_code = 413
    error_code = "HOME_TOO_LARGE"


@dataclass(frozen=True)
class ResolvedPath:
    """逻辑路径解析结果。

    ``logical_path`` 是 Home 相对 POSIX 路径（系统技能回退时仍是
    ``skills/<name>/...`` 形式），``absolute_path`` 只在 Python 节点
    内部使用、永不回给调用方。``readonly`` 为 True 表示命中系统
    技能根，写路径（后续阶段）必须拒绝。
    """

    owner_id: str
    logical_path: str
    absolute_path: Path
    home_dir: Path
    readonly: bool = False
    source: str = "home"  # home | system_skill
    # absolute_path 所属的根（Home 或系统技能根），denylist 查
    # symlink 真实目标相对段时用；None 表示未知、跳过该查。
    root_dir: Path | None = None


@dataclass(frozen=True)
class ReadableRoot:
    """一个可读根：用户 Home 或系统技能根。"""

    path: Path
    readonly: bool
    kind: str  # home | system_skill
