# -*- coding: utf-8 -*-
"""Home owner 级进程内写锁（共享根目录迁移阶段 4 提升为公共位置）。

HomeService 按请求新建、E2B Home 镜像按次构造，锁必须进程级
共享才有互斥意义：同一 (store db 路径, owner) 的工具写入
（tool_ops）与 E2B push/pull 共用同一把 RLock，串行化
「落盘 + 记账」与「读本地推远端 / 下载回拉记账」，避免同步
读到写一半的文件、或回拉覆盖刚落盘的工具写入。

RLock 可重入：push/pull 内部再走记账路径不会自锁。跨进程
互斥不在此层（cute-tool 单进程文件服务为前提，计划 3.1），
SQLite 事务守记账原子性。
"""
from __future__ import annotations

import threading
from pathlib import Path

_LOCKS: dict[tuple[str, str], threading.RLock] = {}
_LOCKS_GUARD = threading.Lock()


def owner_lock(store_db_path: Path, owner_id: str) -> threading.RLock:
    """取 (store, owner) 的进程级 RLock，不存在则建。"""
    key = (str(store_db_path), owner_id)
    with _LOCKS_GUARD:
        lock = _LOCKS.get(key)
        if lock is None:
            lock = threading.RLock()
            _LOCKS[key] = lock
        return lock


__all__ = ["owner_lock"]
