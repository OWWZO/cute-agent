# -*- coding: utf-8 -*-
"""冲突副本命名（共享根目录迁移阶段 4 从 tool_ops 抽取公共位置）。

工具 CAS 冲突（tool_ops）与 E2B pull 冲突（e2b_home_sync）
共用同一命名：``<name>.conflict-<UTC 时间戳>``，同秒多份
追加 ``-<n>`` 后缀。命名只管形态，落盘与记账归调用方。
"""
from __future__ import annotations

from datetime import datetime, timezone
from typing import Callable, Optional


def conflict_stamp(now: Optional[datetime] = None) -> str:
    moment = now or datetime.now(timezone.utc)
    return moment.strftime("%Y%m%d%H%M%S")


def next_conflict_rel(
    rel: str,
    exists: Callable[[str], bool],
    *,
    stamp: Optional[str] = None,
) -> str:
    """给 Home 相对路径找下一个未占用的冲突副本相对路径。"""
    parent, _, name = rel.rpartition("/")
    suffix_stamp = stamp or conflict_stamp()
    for suffix in range(0, 1000):
        copy_name = f"{name}.conflict-{suffix_stamp}" + (
            f"-{suffix}" if suffix else ""
        )
        candidate = f"{parent}/{copy_name}" if parent else copy_name
        if not exists(candidate):
            return candidate
    raise RuntimeError(f"too many conflict copies for {rel}")


__all__ = ["conflict_stamp", "next_conflict_rel"]
