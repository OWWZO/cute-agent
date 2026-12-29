# -*- coding: utf-8 -*-
"""Home 索引与变更日志（原生 sqlite3，迁移计划 5.1）。

三张表：
- ``home_file``：当前状态索引，建新沙箱/对账与 stat 的 hash/version 来源。
- ``home_change``：append-only 变更日志，``seq`` 全局单调递增；
  某 owner 的最新 seq 即其 ``home_version``（前端拉取 ETag）。
- ``home_replica``：每个 E2B 沙箱一行，水位线即已同步到哪。

文件 ``version`` 取写入它的 change ``seq``：全局单调、天然可做
后续 if-match CAS 比对。写入走 ``BEGIN IMMEDIATE`` 事务，
append 日志与更新索引原子完成。连接懒建：纯读且 DB 文件不存在时
不落盘建库（home_version=0 / 无索引），第一次 record 才建表。
"""
from __future__ import annotations

import json
import sqlite3
import threading
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Optional

_SCHEMA = """
CREATE TABLE IF NOT EXISTS home_file (
    owner_id TEXT NOT NULL,
    path TEXT NOT NULL,
    size INTEGER,
    mtime_ns INTEGER,
    hash TEXT,
    version INTEGER,
    deleted INTEGER NOT NULL DEFAULT 0,
    updated_seq INTEGER,
    PRIMARY KEY (owner_id, path)
);
CREATE TABLE IF NOT EXISTS home_change (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    owner_id TEXT NOT NULL,
    path TEXT NOT NULL,
    op TEXT NOT NULL,
    size INTEGER,
    hash TEXT,
    source_session_id TEXT,
    created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_home_change_owner_seq
    ON home_change (owner_id, seq);
CREATE TABLE IF NOT EXISTS home_idempotency (
    owner_id TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    op TEXT NOT NULL,
    path TEXT NOT NULL,
    result_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (owner_id, idempotency_key)
);
CREATE TABLE IF NOT EXISTS home_replica (
    owner_id TEXT NOT NULL,
    replica_id TEXT NOT NULL,
    sandbox_id TEXT,
    generation INTEGER,
    last_pushed_seq INTEGER NOT NULL DEFAULT 0,
    last_pulled_seq INTEGER NOT NULL DEFAULT 0,
    scope_json TEXT,
    state TEXT,
    PRIMARY KEY (owner_id, replica_id)
);
"""


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def _normalize_path(path: str) -> str:
    text = str(path).replace("\\", "/").strip("/")
    while text.startswith("./"):
        text = text[2:]
    if not text:
        raise ValueError("path must not be empty")
    return text


class HomeStore:
    def __init__(self, db_path: Path | str):
        self.db_path = Path(db_path).expanduser()
        self._conn: Optional[sqlite3.Connection] = None
        self._lock = threading.RLock()

    # ---- 连接 ----------------------------------------------------
    def _connect(self, *, create: bool) -> Optional[sqlite3.Connection]:
        if self._conn is not None:
            return self._conn
        is_memory = str(self.db_path) == ":memory:"
        if not create and not is_memory and not self.db_path.exists():
            return None
        if not is_memory:
            self.db_path.parent.mkdir(parents=True, exist_ok=True)
        conn = sqlite3.connect(
            str(self.db_path),
            timeout=5.0,
            check_same_thread=False,
            isolation_level=None,  # 手动事务：record 用 BEGIN IMMEDIATE
        )
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA busy_timeout=5000")
        conn.executescript(_SCHEMA)
        self._conn = conn
        return conn

    def close(self) -> None:
        with self._lock:
            if self._conn is not None:
                self._conn.close()
                self._conn = None

    # ---- 读 ------------------------------------------------------
    def home_version(self, owner_id: str) -> int:
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return 0
            row = conn.execute(
                "SELECT COALESCE(MAX(seq), 0) AS v FROM home_change "
                "WHERE owner_id = ?",
                (owner_id,),
            ).fetchone()
            return int(row["v"])

    def get_file(self, owner_id: str, path: str) -> Optional[dict[str, Any]]:
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return None
            row = conn.execute(
                "SELECT * FROM home_file WHERE owner_id = ? AND path = ?",
                (owner_id, _normalize_path(path)),
            ).fetchone()
            return dict(row) if row is not None else None

    def get_files(
        self, owner_id: str, paths: list[str]
    ) -> dict[str, dict[str, Any]]:
        """批量查索引（list/tree 一页条目一次查询，不逐条打 DB）。"""
        logical_paths = [_normalize_path(path) for path in paths if path]
        if not logical_paths:
            return {}
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return {}
            result: dict[str, dict[str, Any]] = {}
            for start in range(0, len(logical_paths), 500):
                chunk = logical_paths[start : start + 500]
                placeholders = ",".join("?" for _ in chunk)
                rows = conn.execute(
                    "SELECT * FROM home_file WHERE owner_id = ? "
                    f"AND path IN ({placeholders})",
                    (owner_id, *chunk),
                ).fetchall()
                for row in rows:
                    result[row["path"]] = dict(row)
            return result

    def changes_since(
        self, owner_id: str, since_seq: int, limit: int = 1000
    ) -> list[dict[str, Any]]:
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return []
            rows = conn.execute(
                "SELECT * FROM home_change WHERE owner_id = ? AND seq > ? "
                "ORDER BY seq ASC LIMIT ?",
                (owner_id, int(since_seq), max(1, int(limit))),
            ).fetchall()
            return [dict(row) for row in rows]

    def get_replica(
        self, owner_id: str, replica_id: str
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return None
            row = conn.execute(
                "SELECT * FROM home_replica "
                "WHERE owner_id = ? AND replica_id = ?",
                (owner_id, replica_id),
            ).fetchone()
            return dict(row) if row is not None else None

    def list_replicas(self, owner_id: str) -> list[dict[str, Any]]:
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return []
            rows = conn.execute(
                "SELECT * FROM home_replica WHERE owner_id = ? "
                "ORDER BY replica_id ASC",
                (owner_id,),
            ).fetchall()
            return [dict(row) for row in rows]

    # ---- 写 ------------------------------------------------------
    def record_upsert(
        self,
        owner_id: str,
        path: str,
        *,
        size: Optional[int] = None,
        mtime_ns: Optional[int] = None,
        file_hash: Optional[str] = None,
        source_session_id: Optional[str] = None,
    ) -> dict[str, Any]:
        logical = _normalize_path(path)
        with self._lock:
            conn = self._connect(create=True)
            assert conn is not None
            conn.execute("BEGIN IMMEDIATE")
            try:
                cursor = conn.execute(
                    "INSERT INTO home_change "
                    "(owner_id, path, op, size, hash, source_session_id, created_at) "
                    "VALUES (?, ?, 'upsert', ?, ?, ?, ?)",
                    (owner_id, logical, size, file_hash, source_session_id, _now_iso()),
                )
                seq = int(cursor.lastrowid)
                conn.execute(
                    "INSERT INTO home_file "
                    "(owner_id, path, size, mtime_ns, hash, version, deleted, updated_seq) "
                    "VALUES (?, ?, ?, ?, ?, ?, 0, ?) "
                    "ON CONFLICT(owner_id, path) DO UPDATE SET "
                    "size = excluded.size, mtime_ns = excluded.mtime_ns, "
                    "hash = excluded.hash, version = excluded.version, "
                    "deleted = 0, updated_seq = excluded.updated_seq",
                    (owner_id, logical, size, mtime_ns, file_hash, seq, seq),
                )
                conn.execute("COMMIT")
            except BaseException:
                conn.execute("ROLLBACK")
                raise
            return {"seq": seq, "version": seq, "path": logical, "op": "upsert"}

    def record_delete(
        self,
        owner_id: str,
        path: str,
        *,
        source_session_id: Optional[str] = None,
    ) -> dict[str, Any]:
        logical = _normalize_path(path)
        with self._lock:
            conn = self._connect(create=True)
            assert conn is not None
            conn.execute("BEGIN IMMEDIATE")
            try:
                cursor = conn.execute(
                    "INSERT INTO home_change "
                    "(owner_id, path, op, size, hash, source_session_id, created_at) "
                    "VALUES (?, ?, 'delete', NULL, NULL, ?, ?)",
                    (owner_id, logical, source_session_id, _now_iso()),
                )
                seq = int(cursor.lastrowid)
                # 墓碑行保留最后的 size/mtime/hash 供对账，只翻 deleted。
                conn.execute(
                    "INSERT INTO home_file "
                    "(owner_id, path, size, mtime_ns, hash, version, deleted, updated_seq) "
                    "VALUES (?, ?, NULL, NULL, NULL, ?, 1, ?) "
                    "ON CONFLICT(owner_id, path) DO UPDATE SET "
                    "version = excluded.version, deleted = 1, "
                    "updated_seq = excluded.updated_seq",
                    (owner_id, logical, seq, seq),
                )
                conn.execute("COMMIT")
            except BaseException:
                conn.execute("ROLLBACK")
                raise
            return {"seq": seq, "version": seq, "path": logical, "op": "delete"}

    def get_idempotency(
        self, owner_id: str, idempotency_key: str
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return None
            row = conn.execute(
                "SELECT * FROM home_idempotency "
                "WHERE owner_id = ? AND idempotency_key = ?",
                (owner_id, idempotency_key),
            ).fetchone()
            if row is None:
                return None
            result = dict(row)
            result["result"] = json.loads(result.pop("result_json"))
            return result

    def record_idempotency(
        self,
        owner_id: str,
        idempotency_key: str,
        *,
        op: str,
        path: str,
        result: dict[str, Any],
    ) -> None:
        """写操作幂等记录：同 key 重放返回首次结果，不重复落盘/记账。

        调用方（HomeService 写路径）持 owner 锁串行化 check+record，
        这里只做单行 upsert 兜底。
        """
        with self._lock:
            conn = self._connect(create=True)
            assert conn is not None
            conn.execute(
                "INSERT INTO home_idempotency "
                "(owner_id, idempotency_key, op, path, result_json, created_at) "
                "VALUES (?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(owner_id, idempotency_key) DO NOTHING",
                (
                    owner_id,
                    idempotency_key,
                    op,
                    _normalize_path(path),
                    json.dumps(result, ensure_ascii=False),
                    _now_iso(),
                ),
            )

    def upsert_replica(
        self,
        owner_id: str,
        replica_id: str,
        *,
        sandbox_id: Optional[str] = None,
        generation: Optional[int] = None,
        last_pushed_seq: Optional[int] = None,
        last_pulled_seq: Optional[int] = None,
        scope_json: Optional[str] = None,
        state: Optional[str] = None,
    ) -> dict[str, Any]:
        """写副本行；传 None 的字段在更新时保留旧值（只推进水位线时用）。"""
        with self._lock:
            conn = self._connect(create=True)
            assert conn is not None
            conn.execute("BEGIN IMMEDIATE")
            try:
                conn.execute(
                    "INSERT INTO home_replica "
                    "(owner_id, replica_id, sandbox_id, generation, "
                    " last_pushed_seq, last_pulled_seq, scope_json, state) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                    "ON CONFLICT(owner_id, replica_id) DO UPDATE SET "
                    "sandbox_id = COALESCE(excluded.sandbox_id, home_replica.sandbox_id), "
                    "generation = COALESCE(excluded.generation, home_replica.generation), "
                    "last_pushed_seq = COALESCE(?, home_replica.last_pushed_seq), "
                    "last_pulled_seq = COALESCE(?, home_replica.last_pulled_seq), "
                    "scope_json = COALESCE(excluded.scope_json, home_replica.scope_json), "
                    "state = COALESCE(excluded.state, home_replica.state)",
                    (
                        owner_id,
                        replica_id,
                        sandbox_id,
                        generation,
                        last_pushed_seq or 0,
                        last_pulled_seq or 0,
                        scope_json,
                        state,
                        last_pushed_seq,
                        last_pulled_seq,
                    ),
                )
                conn.execute("COMMIT")
            except BaseException:
                conn.execute("ROLLBACK")
                raise
            row = self.get_replica(owner_id, replica_id)
            assert row is not None
            return row
