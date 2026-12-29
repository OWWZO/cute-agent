# -*- coding: utf-8 -*-
"""Home 索引与变更日志（原生 sqlite3，迁移计划 5.1）。

三张表：
- ``home_file``：当前状态索引，建新沙箱/对账与 stat 的 hash/version 来源。
- ``home_change``：append-only 变更日志，``seq`` 全局单调递增；
  某 owner 的最新 seq 即其 ``home_version``（前端拉取 ETag）。
- ``home_replica``：每个 E2B 沙箱一行，水位线即已同步到哪。
- ``home_sync_pending``：副本待同步/待重试的路径集合（阶段 4），
  与水位线配合：水位线只推进到已确认同步的 seq，失败项留在这里
  下一轮重试，不靠全量扫描找回。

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
from typing import Any, Iterable, Mapping, Optional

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
    remote_cursor INTEGER NOT NULL DEFAULT 0,
    baseline_state TEXT,
    PRIMARY KEY (owner_id, replica_id)
);
CREATE TABLE IF NOT EXISTS home_sync_pending (
    owner_id TEXT NOT NULL,
    replica_id TEXT NOT NULL,
    path TEXT NOT NULL,
    op TEXT NOT NULL,
    seq INTEGER,
    attempts INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (owner_id, replica_id, path)
);
CREATE INDEX IF NOT EXISTS idx_home_sync_pending_replica
    ON home_sync_pending (owner_id, replica_id);
CREATE TABLE IF NOT EXISTS home_ticket_consumption (
    owner_id TEXT NOT NULL,
    file_id TEXT NOT NULL,
    purpose TEXT,
    home_path TEXT,
    size INTEGER,
    exp INTEGER,
    consumed_at TEXT NOT NULL,
    PRIMARY KEY (owner_id, file_id)
);
"""

# 旧库 home_replica 缺列时 ALTER 补齐（阶段 4 新增两列）。
_REPLICA_ADDED_COLUMNS = {
    "remote_cursor": "INTEGER NOT NULL DEFAULT 0",
    "baseline_state": "TEXT",
}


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
        self._migrate_replica_columns(conn)
        self._conn = conn
        return conn

    @staticmethod
    def _migrate_replica_columns(conn: sqlite3.Connection) -> None:
        existing = {
            row[1] for row in conn.execute("PRAGMA table_info(home_replica)")
        }
        for column, ddl in _REPLICA_ADDED_COLUMNS.items():
            if column in existing:
                continue
            try:
                conn.execute(
                    f"ALTER TABLE home_replica ADD COLUMN {column} {ddl}"
                )
            except sqlite3.OperationalError as error:
                # 多进程同时首连旧库时另一进程可能已补列，不算失败。
                if "duplicate column" not in str(error).lower():
                    raise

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
        self,
        owner_id: str,
        since_seq: int,
        limit: int = 1000,
        *,
        upto_seq: Optional[int] = None,
    ) -> list[dict[str, Any]]:
        """``since_seq < seq <= upto_seq`` 的变更（upto 缺省无上界）。

        同步一轮先钉住目标水位线 ``upto_seq = home_version`` 再分页
        拉取，期间新写入的变更留到下一轮，不会推一半水位线越过
        还没传的文件。
        """
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return []
            if upto_seq is None:
                rows = conn.execute(
                    "SELECT * FROM home_change WHERE owner_id = ? AND seq > ? "
                    "ORDER BY seq ASC LIMIT ?",
                    (owner_id, int(since_seq), max(1, int(limit))),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM home_change WHERE owner_id = ? "
                    "AND seq > ? AND seq <= ? ORDER BY seq ASC LIMIT ?",
                    (
                        owner_id,
                        int(since_seq),
                        int(upto_seq),
                        max(1, int(limit)),
                    ),
                ).fetchall()
            return [dict(row) for row in rows]

    def changes_between(
        self,
        owner_id: str,
        since_seq: int,
        upto_seq: int,
        limit: int = 1000,
    ) -> list[dict[str, Any]]:
        """``changes_since`` 的显式上界别名，调用点读起来是闭区间。"""
        return self.changes_since(
            owner_id, since_seq, limit, upto_seq=upto_seq
        )

    def min_change_seq(self, owner_id: str) -> Optional[int]:
        """日志现存最小 seq；无日志返回 None。

        副本水位线 ``< min_change_seq - 1`` 说明中间日志已被裁剪，
        增量不可达，必须走对账重建基线（计划 5.5）。
        """
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return None
            row = conn.execute(
                "SELECT MIN(seq) AS v FROM home_change WHERE owner_id = ?",
                (owner_id,),
            ).fetchone()
            return int(row["v"]) if row["v"] is not None else None

    def list_files(
        self,
        owner_id: str,
        *,
        prefix: Optional[str] = None,
        include_deleted: bool = False,
        after_path: Optional[str] = None,
        limit: Optional[int] = None,
    ) -> list[dict[str, Any]]:
        """按 path 升序列索引（建新沙箱基线/对账用）。

        ``prefix`` 是目录前缀：命中该路径本身与其子树，不误伤同名
        前缀的兄弟（如 ``workspace`` 不命中 ``workspace2/a``）。
        ``after_path`` 是上一页最后一条 path 的游标，配合 ``limit``
        分页扫大 Home，不一次把全表装进内存。
        """
        clauses = ["owner_id = ?"]
        params: list[Any] = [owner_id]
        if not include_deleted:
            clauses.append("deleted = 0")
        if prefix:
            logical_prefix = _normalize_path(prefix)
            escaped = (
                logical_prefix.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
            )
            clauses.append("(path = ? OR path LIKE ? ESCAPE '\\')")
            params.extend([logical_prefix, escaped + "/%"])
        if after_path:
            clauses.append("path > ?")
            params.append(_normalize_path(after_path))
        sql = (
            "SELECT * FROM home_file WHERE "
            + " AND ".join(clauses)
            + " ORDER BY path ASC"
        )
        if limit is not None:
            sql += " LIMIT ?"
            params.append(max(1, int(limit)))
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return []
            rows = conn.execute(sql, params).fetchall()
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
    @staticmethod
    def _record_upsert_conn(
        conn: sqlite3.Connection,
        owner_id: str,
        logical: str,
        *,
        size: Optional[int],
        mtime_ns: Optional[int],
        file_hash: Optional[str],
        source_session_id: Optional[str],
    ) -> dict[str, Any]:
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
        return {"seq": seq, "version": seq, "path": logical, "op": "upsert"}

    @staticmethod
    def _record_delete_conn(
        conn: sqlite3.Connection,
        owner_id: str,
        logical: str,
        *,
        source_session_id: Optional[str],
    ) -> dict[str, Any]:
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
        return {"seq": seq, "version": seq, "path": logical, "op": "delete"}

    def _write_txn(self, work):
        """单事务执行 ``work(conn)``；异常整批回滚。"""
        with self._lock:
            conn = self._connect(create=True)
            assert conn is not None
            conn.execute("BEGIN IMMEDIATE")
            try:
                result = work(conn)
                conn.execute("COMMIT")
            except BaseException:
                conn.execute("ROLLBACK")
                raise
            return result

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
        return self._write_txn(
            lambda conn: self._record_upsert_conn(
                conn,
                owner_id,
                logical,
                size=size,
                mtime_ns=mtime_ns,
                file_hash=file_hash,
                source_session_id=source_session_id,
            )
        )

    def record_delete(
        self,
        owner_id: str,
        path: str,
        *,
        source_session_id: Optional[str] = None,
    ) -> dict[str, Any]:
        logical = _normalize_path(path)
        return self._write_txn(
            lambda conn: self._record_delete_conn(
                conn,
                owner_id,
                logical,
                source_session_id=source_session_id,
            )
        )

    def record_upserts(
        self,
        owner_id: str,
        entries: Iterable[Mapping[str, Any]],
        *,
        source_session_id: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        """批量 upsert 记账：单事务，任一条非法整批回滚。

        entry 键：``path`` 必填，``size``/``mtime_ns``/``hash``
        （或 ``file_hash``）/``source_session_id`` 可选，单条
        ``source_session_id`` 覆盖批级默认值。回拉一轮下载的多个
        文件走这里，避免逐条事务与半批落账。
        """
        prepared = []
        for entry in entries:
            prepared.append(
                (
                    _normalize_path(str(entry["path"])),
                    entry.get("size"),
                    entry.get("mtime_ns"),
                    entry.get("hash", entry.get("file_hash")),
                    entry.get("source_session_id", source_session_id),
                )
            )
        if not prepared:
            return []

        def work(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            return [
                self._record_upsert_conn(
                    conn,
                    owner_id,
                    logical,
                    size=size,
                    mtime_ns=mtime_ns,
                    file_hash=file_hash,
                    source_session_id=entry_source,
                )
                for logical, size, mtime_ns, file_hash, entry_source in prepared
            ]

        return self._write_txn(work)

    def record_deletes(
        self,
        owner_id: str,
        paths: Iterable[str | Mapping[str, Any]],
        *,
        source_session_id: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        """批量 delete 记账：单事务，任一条非法整批回滚。

        元素可以是路径字符串，或带 ``path``/``source_session_id``
        的 mapping。
        """
        prepared = []
        for item in paths:
            if isinstance(item, Mapping):
                prepared.append(
                    (
                        _normalize_path(str(item["path"])),
                        item.get("source_session_id", source_session_id),
                    )
                )
            else:
                prepared.append((_normalize_path(str(item)), source_session_id))
        if not prepared:
            return []

        def work(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            return [
                self._record_delete_conn(
                    conn,
                    owner_id,
                    logical,
                    source_session_id=entry_source,
                )
                for logical, entry_source in prepared
            ]

        return self._write_txn(work)

    def bulk_index(
        self,
        owner_id: str,
        entries: Iterable[Mapping[str, Any]],
    ) -> int:
        """只更新 ``home_file`` 索引，不写 ``home_change``。

        对账/建基线时把扫描到的现状灌进索引：不涨 ``home_version``、
        不伪造变更日志。entry 键同 ``record_upserts``，另可带
        ``deleted``/``version``/``updated_seq``；未带 version 时
        新行记 0、已有行保留原 version/updated_seq，未带的
        size/mtime/hash 也保留旧值（索引刷新不冒充一次写入）。返回处理条数，单事务。
        """
        prepared = []
        for entry in entries:
            prepared.append(
                (
                    _normalize_path(str(entry["path"])),
                    entry.get("size"),
                    entry.get("mtime_ns"),
                    entry.get("hash", entry.get("file_hash")),
                    1 if entry.get("deleted") else 0,
                    entry.get("version"),
                    entry.get("updated_seq"),
                )
            )
        if not prepared:
            return 0

        def work(conn: sqlite3.Connection) -> int:
            for logical, size, mtime_ns, file_hash, deleted, version, updated in prepared:
                conn.execute(
                    "INSERT INTO home_file "
                    "(owner_id, path, size, mtime_ns, hash, version, deleted, updated_seq) "
                    "VALUES (?, ?, ?, ?, ?, COALESCE(?, 0), ?, COALESCE(?, 0)) "
                    "ON CONFLICT(owner_id, path) DO UPDATE SET "
                    "size = COALESCE(excluded.size, home_file.size), "
                    "mtime_ns = COALESCE(excluded.mtime_ns, home_file.mtime_ns), "
                    "hash = COALESCE(excluded.hash, home_file.hash), "
                    "version = COALESCE(?, home_file.version), "
                    "deleted = excluded.deleted, "
                    "updated_seq = COALESCE(?, home_file.updated_seq)",
                    (
                        owner_id,
                        logical,
                        size,
                        mtime_ns,
                        file_hash,
                        version,
                        deleted,
                        updated,
                        version,
                        updated,
                    ),
                )
            return len(prepared)

        return self._write_txn(work)

    def prune_changes(
        self,
        owner_id: str,
        *,
        upto_seq: int,
        before_iso: Optional[str] = None,
    ) -> int:
        """裁剪 ``seq <= upto_seq`` 的日志，返回删除条数。

        永不删该 owner 的最新一条：``home_version`` 取日志 MAX(seq)，
        删空会让版本回退、ETag 与水位线全部对不上。调用方按
        「所有活跃副本水位线都越过 + 保留期」算 ``upto_seq`` 与
        ``before_iso``（计划 5.5：只删 created_at 早于保留期的），
        本方法只执行并守住不回退这条底线。
        """
        def work(conn: sqlite3.Connection) -> int:
            if before_iso:
                cursor = conn.execute(
                    "DELETE FROM home_change WHERE owner_id = ? "
                    "AND seq <= ? AND created_at < ? "
                    "AND seq < (SELECT COALESCE(MAX(seq), 0) "
                    "FROM home_change WHERE owner_id = ?)",
                    (owner_id, int(upto_seq), str(before_iso), owner_id),
                )
            else:
                cursor = conn.execute(
                    "DELETE FROM home_change WHERE owner_id = ? AND seq <= ? "
                    "AND seq < (SELECT COALESCE(MAX(seq), 0) FROM home_change "
                    "WHERE owner_id = ?)",
                    (owner_id, int(upto_seq), owner_id),
                )
            return int(cursor.rowcount)

        return self._write_txn(work)

    # ---- 同步 pending --------------------------------------------
    @staticmethod
    def _validate_pending_op(op: str) -> str:
        if op not in ("upsert", "delete"):
            raise ValueError(f"pending op must be upsert/delete: {op!r}")
        return op

    def record_pending(
        self,
        owner_id: str,
        replica_id: str,
        path: str,
        *,
        op: str = "upsert",
        seq: Optional[int] = None,
    ) -> dict[str, Any]:
        """登记/刷新一条待同步路径；重复登记 attempts +1。

        ``attempts`` 是「首次登记之后又被登记的次数」，供退避与
        隔离判断；成功同步后用 ``clear_pending`` 清掉。
        """
        logical = _normalize_path(path)
        self._validate_pending_op(op)
        now = _now_iso()

        def work(conn: sqlite3.Connection) -> None:
            conn.execute(
                "INSERT INTO home_sync_pending "
                "(owner_id, replica_id, path, op, seq, attempts, created_at, updated_at) "
                "VALUES (?, ?, ?, ?, ?, 0, ?, ?) "
                "ON CONFLICT(owner_id, replica_id, path) DO UPDATE SET "
                "op = excluded.op, "
                "seq = COALESCE(excluded.seq, home_sync_pending.seq), "
                "attempts = home_sync_pending.attempts + 1, "
                "updated_at = excluded.updated_at",
                (owner_id, replica_id, logical, op, seq, now, now),
            )

        self._write_txn(work)
        with self._lock:
            conn = self._connect(create=False)
            assert conn is not None
            row = conn.execute(
                "SELECT * FROM home_sync_pending WHERE owner_id = ? "
                "AND replica_id = ? AND path = ?",
                (owner_id, replica_id, logical),
            ).fetchone()
            assert row is not None
            return dict(row)

    def record_pendings(
        self,
        owner_id: str,
        replica_id: str,
        entries: Iterable[Mapping[str, Any]],
    ) -> int:
        """批量登记 pending（单事务）；entry 键 path/op/seq。"""
        prepared = []
        for entry in entries:
            prepared.append(
                (
                    _normalize_path(str(entry["path"])),
                    self._validate_pending_op(str(entry.get("op", "upsert"))),
                    entry.get("seq"),
                )
            )
        if not prepared:
            return 0
        now = _now_iso()

        def work(conn: sqlite3.Connection) -> int:
            for logical, op, seq in prepared:
                conn.execute(
                    "INSERT INTO home_sync_pending "
                    "(owner_id, replica_id, path, op, seq, attempts, created_at, updated_at) "
                    "VALUES (?, ?, ?, ?, ?, 0, ?, ?) "
                    "ON CONFLICT(owner_id, replica_id, path) DO UPDATE SET "
                    "op = excluded.op, "
                    "seq = COALESCE(excluded.seq, home_sync_pending.seq), "
                    "attempts = home_sync_pending.attempts + 1, "
                    "updated_at = excluded.updated_at",
                    (owner_id, replica_id, logical, op, seq, now, now),
                )
            return len(prepared)

        return self._write_txn(work)

    def list_pending(
        self,
        owner_id: str,
        replica_id: Optional[str] = None,
        *,
        limit: Optional[int] = None,
    ) -> list[dict[str, Any]]:
        clauses = ["owner_id = ?"]
        params: list[Any] = [owner_id]
        if replica_id is not None:
            clauses.append("replica_id = ?")
            params.append(replica_id)
        sql = (
            "SELECT * FROM home_sync_pending WHERE "
            + " AND ".join(clauses)
            + " ORDER BY replica_id ASC, path ASC"
        )
        if limit is not None:
            sql += " LIMIT ?"
            params.append(max(1, int(limit)))
        with self._lock:
            conn = self._connect(create=False)
            if conn is None:
                return []
            rows = conn.execute(sql, params).fetchall()
            return [dict(row) for row in rows]

    def clear_pending(
        self,
        owner_id: str,
        replica_id: str,
        paths: Optional[Iterable[str]] = None,
    ) -> int:
        """清除 pending：传 ``paths`` 只清这些，不传清该副本全部。

        返回实际删除条数。空 ``paths`` 列表不清任何行（与不传区分，
        防调用方把空结果误当全清）。
        """
        if paths is not None:
            logical_paths = [_normalize_path(path) for path in paths]
            if not logical_paths:
                return 0
        else:
            logical_paths = None

        def work(conn: sqlite3.Connection) -> int:
            if logical_paths is None:
                cursor = conn.execute(
                    "DELETE FROM home_sync_pending "
                    "WHERE owner_id = ? AND replica_id = ?",
                    (owner_id, replica_id),
                )
                return int(cursor.rowcount)
            deleted = 0
            for start in range(0, len(logical_paths), 500):
                chunk = logical_paths[start : start + 500]
                placeholders = ",".join("?" for _ in chunk)
                cursor = conn.execute(
                    "DELETE FROM home_sync_pending "
                    "WHERE owner_id = ? AND replica_id = ? "
                    f"AND path IN ({placeholders})",
                    (owner_id, replica_id, *chunk),
                )
                deleted += int(cursor.rowcount)
            return deleted

        return self._write_txn(work)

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
        remote_cursor: Optional[int] = None,
        baseline_state: Optional[str] = None,
    ) -> dict[str, Any]:
        """写副本行；传 None 的字段在更新时保留旧值。

        水位线（pushed/pulled/remote_cursor）只进不退：传更小的值
        被 MAX 守卫吞掉，防止并发/重放把已同步进度写回去、下一轮
        重复推送或漏拉。沙箱重建需要清零时先 ``delete_replica``
        再新建，不靠把水位线写小。
        """
        def work(conn: sqlite3.Connection) -> None:
            conn.execute(
                "INSERT INTO home_replica "
                "(owner_id, replica_id, sandbox_id, generation, "
                " last_pushed_seq, last_pulled_seq, scope_json, state, "
                " remote_cursor, baseline_state) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(owner_id, replica_id) DO UPDATE SET "
                "sandbox_id = COALESCE(excluded.sandbox_id, home_replica.sandbox_id), "
                "generation = COALESCE(excluded.generation, home_replica.generation), "
                "last_pushed_seq = MAX(home_replica.last_pushed_seq, "
                "COALESCE(?, home_replica.last_pushed_seq)), "
                "last_pulled_seq = MAX(home_replica.last_pulled_seq, "
                "COALESCE(?, home_replica.last_pulled_seq)), "
                "scope_json = COALESCE(excluded.scope_json, home_replica.scope_json), "
                "state = COALESCE(excluded.state, home_replica.state), "
                "remote_cursor = MAX(home_replica.remote_cursor, "
                "COALESCE(?, home_replica.remote_cursor)), "
                "baseline_state = COALESCE(excluded.baseline_state, "
                "home_replica.baseline_state)",
                (
                    owner_id,
                    replica_id,
                    sandbox_id,
                    generation,
                    last_pushed_seq or 0,
                    last_pulled_seq or 0,
                    scope_json,
                    state,
                    remote_cursor or 0,
                    baseline_state,
                    last_pushed_seq,
                    last_pulled_seq,
                    remote_cursor,
                ),
            )

        self._write_txn(work)
        row = self.get_replica(owner_id, replica_id)
        assert row is not None
        return row

    def delete_replica(self, owner_id: str, replica_id: str) -> bool:
        """删副本行及其 pending（沙箱销毁/重建清零水位线的入口）。"""
        def work(conn: sqlite3.Connection) -> bool:
            # pending 按 <replica_id>:push/:pull 命名空间存（HomeMirror），
            # 裸 replica_id 一并清，避免重建后旧 pending 复活。
            conn.execute(
                "DELETE FROM home_sync_pending "
                "WHERE owner_id = ? AND replica_id IN (?, ?, ?)",
                (
                    owner_id,
                    replica_id,
                    f"{replica_id}:push",
                    f"{replica_id}:pull",
                ),
            )
            cursor = conn.execute(
                "DELETE FROM home_replica "
                "WHERE owner_id = ? AND replica_id = ?",
                (owner_id, replica_id),
            )
            return int(cursor.rowcount) > 0

        return self._write_txn(work)

    def claim_upload_ticket(
        self,
        owner_id: str,
        file_id: str,
        *,
        purpose: Optional[str] = None,
        home_path: Optional[str] = None,
        size: Optional[int] = None,
        exp: Optional[int] = None,
    ) -> bool:
        """原子消费上传票：(owner, fileId) 首次插入成功才放行。

        消费状态落 SQLite，进程重启/多 worker 都防重放；同一
        fileId 重新签票（更晚 exp）也命中主键被拒。过期一天以上
        的旧消费行顺手清掉（票本身早已过期，不再有防重放价值），
        表不会无限涨。
        """
        import time as _time

        def work(conn: sqlite3.Connection) -> bool:
            conn.execute(
                "DELETE FROM home_ticket_consumption "
                "WHERE exp IS NOT NULL AND exp < ?",
                (int(_time.time()) - 86400,),
            )
            cursor = conn.execute(
                "INSERT INTO home_ticket_consumption "
                "(owner_id, file_id, purpose, home_path, size, exp, "
                " consumed_at) VALUES (?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(owner_id, file_id) DO NOTHING",
                (owner_id, file_id, purpose, home_path, size, exp,
                 _now_iso()),
            )
            return int(cursor.rowcount) > 0

        return self._write_txn(work)
