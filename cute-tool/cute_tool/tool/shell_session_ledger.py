# -*- coding: utf-8 -*-
"""Shell 会话账本：只持久化跨进程恢复与孤儿对账所需的薄元数据。"""

from __future__ import annotations

import json
import sqlite3
import threading
import time
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List, Optional

from cute_tool.tool.sandbox_backend_config import get_e2b_sandbox_db_path


@dataclass
class ShellSessionRecord:
    session_id: str
    client_request_id: str
    owner_key: str
    scope_id: str
    backend: str
    sandbox_id: str
    generation: int
    remote_pid: int
    tty: bool
    cwd: str
    remote_root: str
    workspace_root: str
    skill_library_root: Optional[str]
    disabled_skill_names: List[str]
    timeout_sec: int
    status: str
    active_command_id: Optional[str]
    command_status: Optional[str]
    command_text: str
    command_exit_code: Optional[int]
    exit_code: Optional[int]
    cursor: int
    truncated: bool
    timed_out: bool
    sync_warning: Optional[str]
    sentinel_nonce: str
    created_at: float
    last_used_at: float
    background: bool = False
    completion_written: bool = False
    orphan_state: str = ""
    orphan_evidence: str = ""


class ShellSessionLedger:
    def __init__(self, db_path: Optional[str] = None):
        self._db_path = db_path or get_e2b_sandbox_db_path()
        self._lock = threading.RLock()
        self._conn: Optional[sqlite3.Connection] = None

    def _connection(self) -> sqlite3.Connection:
        with self._lock:
            if self._conn is not None:
                return self._conn
            if self._db_path != ":memory:":
                parent = Path(self._db_path).expanduser().resolve().parent
                parent.mkdir(parents=True, exist_ok=True)
            conn = sqlite3.connect(self._db_path, check_same_thread=False)
            conn.row_factory = sqlite3.Row
            try:
                conn.execute("PRAGMA journal_mode=WAL")
            except sqlite3.Error:
                pass
            self._init_schema(conn)
            self._conn = conn
            return conn

    @staticmethod
    def _init_schema(conn: sqlite3.Connection) -> None:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS e2b_shell_session (
                session_id TEXT PRIMARY KEY,
                client_request_id TEXT NOT NULL,
                owner_key TEXT NOT NULL,
                scope_id TEXT NOT NULL,
                backend TEXT NOT NULL,
                sandbox_id TEXT NOT NULL,
                generation INTEGER NOT NULL,
                remote_pid INTEGER NOT NULL,
                tty INTEGER NOT NULL,
                cwd TEXT NOT NULL,
                remote_root TEXT NOT NULL,
                workspace_root TEXT NOT NULL,
                skill_library_root TEXT,
                disabled_skill_names TEXT NOT NULL,
                timeout_sec INTEGER NOT NULL,
                status TEXT NOT NULL,
                active_command_id TEXT,
                command_status TEXT,
                command_text TEXT NOT NULL,
                command_exit_code INTEGER,
                exit_code INTEGER,
                cursor INTEGER NOT NULL,
                truncated INTEGER NOT NULL,
                timed_out INTEGER NOT NULL,
                sync_warning TEXT,
                sentinel_nonce TEXT NOT NULL,
                created_at REAL NOT NULL,
                last_used_at REAL NOT NULL,
                background INTEGER NOT NULL DEFAULT 0,
                completion_written INTEGER NOT NULL DEFAULT 0,
                orphan_state TEXT,
                orphan_evidence TEXT,
                updated_at REAL NOT NULL
            )
            """
        )
        existing_session_columns = {
            str(row["name"])
            for row in conn.execute("PRAGMA table_info(e2b_shell_session)").fetchall()
        }
        if "background" not in existing_session_columns:
            conn.execute(
                "ALTER TABLE e2b_shell_session ADD COLUMN background INTEGER NOT NULL DEFAULT 0"
            )
        if "completion_written" not in existing_session_columns:
            conn.execute(
                "ALTER TABLE e2b_shell_session ADD COLUMN completion_written INTEGER NOT NULL DEFAULT 0"
            )
        conn.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_e2b_shell_session_owner
                ON e2b_shell_session (owner_key, scope_id)
            """
        )
        conn.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_e2b_shell_session_request
                ON e2b_shell_session (owner_key, scope_id, client_request_id)
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS e2b_shell_completion (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                event_id TEXT,
                idempotency_key TEXT,
                session_id TEXT NOT NULL,
                command_id TEXT,
                owner_key TEXT,
                scope_id TEXT,
                status TEXT,
                exit_code INTEGER,
                output TEXT NOT NULL,
                sync_warning TEXT,
                completed_at REAL NOT NULL,
                background INTEGER NOT NULL DEFAULT 0,
                completion_kind TEXT NOT NULL DEFAULT 'session',
                sync_pending INTEGER NOT NULL DEFAULT 0,
                delivery_state TEXT NOT NULL DEFAULT 'pending',
                attempts INTEGER NOT NULL DEFAULT 0,
                last_error TEXT,
                next_retry_at REAL,
                delivered_at REAL
            )
            """
        )
        existing = {
            str(row["name"])
            for row in conn.execute("PRAGMA table_info(e2b_shell_completion)").fetchall()
        }
        additions = (
            ("event_id", "TEXT"),
            ("idempotency_key", "TEXT"),
            ("background", "INTEGER NOT NULL DEFAULT 0"),
            ("completion_kind", "TEXT NOT NULL DEFAULT 'session'"),
            ("sync_pending", "INTEGER NOT NULL DEFAULT 0"),
            # 历史行在迁移时视为已投递，避免升级后把过期 completion 回灌给 Java。
            ("delivery_state", "TEXT NOT NULL DEFAULT 'delivered'"),
            ("attempts", "INTEGER NOT NULL DEFAULT 0"),
            ("last_error", "TEXT"),
            ("next_retry_at", "REAL"),
            ("delivered_at", "REAL"),
        )
        for column, ddl in additions:
            if column not in existing:
                conn.execute(
                    f"ALTER TABLE e2b_shell_completion ADD COLUMN {column} {ddl}"
                )
        conn.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_e2b_shell_completion_delivery
                ON e2b_shell_completion (delivery_state, next_retry_at, seq)
            """
        )
        conn.commit()

    def save(self, record: ShellSessionRecord) -> None:
        with self._lock:
            conn = self._connection()
            conn.execute(
                """
                INSERT INTO e2b_shell_session (
                    session_id, client_request_id, owner_key, scope_id,
                    backend, sandbox_id, generation, remote_pid, tty, cwd,
                    remote_root, workspace_root, skill_library_root,
                    disabled_skill_names, timeout_sec, status,
                    active_command_id, command_status, command_text,
                    command_exit_code, exit_code, cursor, truncated,
                    timed_out, sync_warning, sentinel_nonce, created_at,
                    last_used_at, background, completion_written,
                    orphan_state, orphan_evidence, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(session_id) DO UPDATE SET
                    client_request_id = excluded.client_request_id,
                    owner_key = excluded.owner_key,
                    scope_id = excluded.scope_id,
                    backend = excluded.backend,
                    sandbox_id = excluded.sandbox_id,
                    generation = excluded.generation,
                    remote_pid = excluded.remote_pid,
                    tty = excluded.tty,
                    cwd = excluded.cwd,
                    remote_root = excluded.remote_root,
                    workspace_root = excluded.workspace_root,
                    skill_library_root = excluded.skill_library_root,
                    disabled_skill_names = excluded.disabled_skill_names,
                    timeout_sec = excluded.timeout_sec,
                    status = excluded.status,
                    active_command_id = excluded.active_command_id,
                    command_status = excluded.command_status,
                    command_text = excluded.command_text,
                    command_exit_code = excluded.command_exit_code,
                    exit_code = excluded.exit_code,
                    cursor = excluded.cursor,
                    truncated = excluded.truncated,
                    timed_out = excluded.timed_out,
                    sync_warning = excluded.sync_warning,
                    sentinel_nonce = excluded.sentinel_nonce,
                    created_at = excluded.created_at,
                    last_used_at = excluded.last_used_at,
                    background = excluded.background,
                    completion_written = excluded.completion_written,
                    orphan_state = COALESCE(excluded.orphan_state, e2b_shell_session.orphan_state),
                    orphan_evidence = COALESCE(excluded.orphan_evidence, e2b_shell_session.orphan_evidence),
                    updated_at = excluded.updated_at
                """,
                (
                    record.session_id,
                    record.client_request_id,
                    record.owner_key,
                    record.scope_id,
                    record.backend,
                    record.sandbox_id,
                    int(record.generation),
                    int(record.remote_pid),
                    int(bool(record.tty)),
                    record.cwd,
                    record.remote_root,
                    record.workspace_root,
                    record.skill_library_root,
                    json.dumps(record.disabled_skill_names or [], ensure_ascii=True),
                    int(record.timeout_sec),
                    record.status,
                    record.active_command_id,
                    record.command_status,
                    record.command_text or "",
                    record.command_exit_code,
                    record.exit_code,
                    int(record.cursor or 0),
                    int(bool(record.truncated)),
                    int(bool(record.timed_out)),
                    record.sync_warning,
                    record.sentinel_nonce or "",
                    float(record.created_at),
                    float(record.last_used_at),
                    int(bool(record.background)),
                    int(bool(record.completion_written)),
                    record.orphan_state or None,
                    record.orphan_evidence or None,
                    time.time(),
                ),
            )
            conn.commit()

    def get(self, session_id: str) -> Optional[ShellSessionRecord]:
        with self._lock:
            row = self._connection().execute(
                "SELECT * FROM e2b_shell_session WHERE session_id = ?",
                (session_id,),
            ).fetchone()
        return self._to_record(row) if row is not None else None

    def find_by_client_request(
        self, owner_key: str, scope_id: str, client_request_id: str
    ) -> Optional[ShellSessionRecord]:
        with self._lock:
            row = self._connection().execute(
                """
                SELECT * FROM e2b_shell_session
                WHERE owner_key = ? AND scope_id = ? AND client_request_id = ?
                ORDER BY updated_at DESC LIMIT 1
                """,
                (owner_key, scope_id, client_request_id),
            ).fetchone()
        return self._to_record(row) if row is not None else None

    def list_for_owner(
        self, owner_key: str, scope_id: Optional[str] = None
    ) -> List[ShellSessionRecord]:
        with self._lock:
            if scope_id is None:
                rows = self._connection().execute(
                    """
                    SELECT * FROM e2b_shell_session
                    WHERE owner_key = ? ORDER BY updated_at DESC
                    """,
                    (owner_key,),
                ).fetchall()
            else:
                rows = self._connection().execute(
                    """
                    SELECT * FROM e2b_shell_session
                    WHERE owner_key = ? AND scope_id = ?
                    ORDER BY updated_at DESC
                    """,
                    (owner_key, scope_id),
                ).fetchall()
        return [self._to_record(row) for row in rows]

    def list_terminal_for_sandbox(
        self, owner_key: str, sandbox_id: str
    ) -> List[ShellSessionRecord]:
        with self._lock:
            rows = self._connection().execute(
                """
                SELECT * FROM e2b_shell_session
                WHERE owner_key = ? AND sandbox_id = ?
                  AND status IN ('exited', 'terminated', 'lost')
                ORDER BY updated_at ASC
                """,
                (owner_key, sandbox_id),
            ).fetchall()
        return [self._to_record(row) for row in rows]

    def count_active(self, owner_key: str) -> int:
        with self._lock:
            row = self._connection().execute(
                """
                SELECT COUNT(*) AS count FROM e2b_shell_session
                WHERE owner_key = ? AND status NOT IN ('exited', 'terminated', 'lost')
                """,
                (owner_key,),
            ).fetchone()
        return int(row["count"] or 0) if row is not None else 0

    def mark_orphan_unconfirmed(
        self, session_id: str, evidence: List[Dict[str, Any]]
    ) -> None:
        with self._lock:
            conn = self._connection()
            conn.execute(
                """
                UPDATE e2b_shell_session
                SET orphan_state = ?, orphan_evidence = ?, updated_at = ?
                WHERE session_id = ?
                """,
                (
                    "orphan_unconfirmed",
                    json.dumps(evidence, ensure_ascii=True),
                    time.time(),
                    session_id,
                ),
            )
            conn.commit()

    def append_completion(
        self,
        *,
        session_id: str,
        command_id: Optional[str],
        owner_key: str,
        scope_id: str,
        status: str,
        exit_code: Optional[int],
        output: str,
        sync_warning: Optional[str],
        completed_at: float,
        background: bool = False,
        completion_kind: str = "session",
        sync_pending: bool = False,
    ) -> int:
        with self._lock:
            conn = self._connection()
            event_id = uuid.uuid4().hex
            cursor = conn.execute(
                """
                INSERT INTO e2b_shell_completion (
                    event_id,
                    session_id, command_id, owner_key, scope_id,
                    status, exit_code, output, sync_warning, completed_at,
                    background, completion_kind, sync_pending,
                    delivery_state, attempts, next_retry_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending', 0, ?)
                """,
                (
                    event_id,
                    session_id,
                    command_id,
                    owner_key,
                    scope_id,
                    status,
                    exit_code,
                    output,
                    sync_warning,
                    completed_at,
                    int(bool(background)),
                    completion_kind,
                    int(bool(sync_pending)),
                    completed_at,
                ),
            )
            seq = int(cursor.lastrowid)
            idempotency_key = f"shell:{session_id}:{command_id or '-'}:{seq}"
            conn.execute(
                """
                UPDATE e2b_shell_completion
                SET idempotency_key = ?
                WHERE seq = ?
                """,
                (idempotency_key, seq),
            )
            conn.commit()
            return seq

    def completions(self, since: int = 0) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._connection().execute(
                """
                SELECT * FROM e2b_shell_completion
                WHERE seq > ? ORDER BY seq ASC LIMIT 1000
                """,
                (int(since or 0),),
            ).fetchall()
        return [self._completion_to_dict(row) for row in rows]

    def get_completion(self, seq: int) -> Optional[Dict[str, Any]]:
        with self._lock:
            row = self._connection().execute(
                "SELECT * FROM e2b_shell_completion WHERE seq = ?",
                (int(seq),),
            ).fetchone()
        return self._completion_to_dict(row) if row is not None else None

    def pending_completions(
        self, limit: int = 100, now: Optional[float] = None
    ) -> List[Dict[str, Any]]:
        current = time.time() if now is None else now
        bounded = max(1, min(int(limit or 100), 500))
        with self._lock:
            rows = self._connection().execute(
                """
                SELECT * FROM e2b_shell_completion
                WHERE (
                    delivery_state = 'pending'
                    AND (next_retry_at IS NULL OR next_retry_at <= ?)
                ) OR (
                    delivery_state = 'delivering'
                    AND (next_retry_at IS NULL OR next_retry_at <= ?)
                )
                ORDER BY seq ASC
                LIMIT ?
                """,
                (current, current, bounded),
            ).fetchall()
        return [self._completion_to_dict(row) for row in rows]

    def claim_completion(
        self, seq: int, now: Optional[float] = None, lease_seconds: float = 30.0
    ) -> bool:
        current = time.time() if now is None else now
        with self._lock:
            conn = self._connection()
            cursor = conn.execute(
                """
                UPDATE e2b_shell_completion
                SET delivery_state = 'delivering',
                    attempts = attempts + 1,
                    next_retry_at = ?
                WHERE seq = ?
                  AND delivery_state != 'delivered'
                  AND delivery_state != 'dead'
                  AND (
                    (delivery_state = 'pending'
                     AND (next_retry_at IS NULL OR next_retry_at <= ?))
                    OR (delivery_state = 'delivering'
                        AND (next_retry_at IS NULL OR next_retry_at <= ?))
                  )
                """,
                (current + lease_seconds, int(seq), current, current),
            )
            conn.commit()
            return cursor.rowcount > 0

    def mark_completion_delivered(
        self, seq: int, now: Optional[float] = None
    ) -> None:
        current = time.time() if now is None else now
        with self._lock:
            conn = self._connection()
            conn.execute(
                """
                UPDATE e2b_shell_completion
                SET delivery_state = 'delivered',
                    delivered_at = ?,
                    next_retry_at = NULL,
                    last_error = NULL
                WHERE seq = ?
                """,
                (current, int(seq)),
            )
            conn.commit()

    def mark_completion_retry(
        self, seq: int, error: str, next_retry_at: float
    ) -> None:
        with self._lock:
            conn = self._connection()
            conn.execute(
                """
                UPDATE e2b_shell_completion
                SET delivery_state = 'pending',
                    last_error = ?,
                    next_retry_at = ?
                WHERE seq = ? AND delivery_state != 'delivered'
                """,
                (str(error)[:1000], next_retry_at, int(seq)),
            )
            conn.commit()

    def mark_completion_dead(self, seq: int, error: str) -> None:
        with self._lock:
            conn = self._connection()
            conn.execute(
                """
                UPDATE e2b_shell_completion
                SET delivery_state = 'dead',
                    last_error = ?,
                    next_retry_at = NULL
                WHERE seq = ? AND delivery_state != 'delivered'
                """,
                (str(error)[:1000], int(seq)),
            )
            conn.commit()

    def requeue_completion(
        self, seq: int, now: Optional[float] = None
    ) -> bool:
        current = time.time() if now is None else now
        with self._lock:
            conn = self._connection()
            cursor = conn.execute(
                """
                UPDATE e2b_shell_completion
                SET delivery_state = 'pending',
                    attempts = 0,
                    last_error = NULL,
                    next_retry_at = ?
                WHERE seq = ? AND delivery_state != 'delivered'
                """,
                (current, int(seq)),
            )
            conn.commit()
            return cursor.rowcount > 0

    def completion_stats(self, now: Optional[float] = None) -> Dict[str, Any]:
        current = time.time() if now is None else now
        with self._lock:
            rows = self._connection().execute(
                """
                SELECT delivery_state, COUNT(*) AS total,
                       MIN(completed_at) AS oldest
                FROM e2b_shell_completion
                GROUP BY delivery_state
                """
            ).fetchall()
            oldest_pending = self._connection().execute(
                """
                SELECT MIN(completed_at) AS oldest
                FROM e2b_shell_completion
                WHERE delivery_state IN ('pending', 'delivering')
                """
            ).fetchone()
        stats: Dict[str, Any] = {
            "pending": 0,
            "delivering": 0,
            "delivered": 0,
            "dead": 0,
            "oldestPendingAgeSeconds": None,
        }
        for row in rows:
            state = str(row["delivery_state"] or "")
            if state in stats:
                stats[state] = int(row["total"] or 0)
        oldest = oldest_pending["oldest"] if oldest_pending is not None else None
        if oldest is not None:
            stats["oldestPendingAgeSeconds"] = round(
                max(0.0, current - float(oldest)), 3
            )
        return stats

    @staticmethod
    def _completion_to_dict(row: sqlite3.Row) -> Dict[str, Any]:
        keys = set(row.keys())
        return {
            "seq": int(row["seq"]),
            "eventId": row["event_id"] if "event_id" in keys else None,
            "idempotencyKey": row["idempotency_key"] if "idempotency_key" in keys else None,
            "sessionId": row["session_id"],
            "commandId": row["command_id"],
            "ownerKey": row["owner_key"],
            "scopeId": row["scope_id"],
            "status": row["status"],
            "exitCode": row["exit_code"],
            "output": row["output"],
            "syncWarning": row["sync_warning"],
            "completedAt": row["completed_at"],
            "background": bool(row["background"]) if "background" in keys else False,
            "completionKind": (
                row["completion_kind"] if "completion_kind" in keys else "session"
            ),
            "syncPending": bool(row["sync_pending"]) if "sync_pending" in keys else False,
            "deliveryState": row["delivery_state"] if "delivery_state" in keys else "delivered",
            "attempts": int(row["attempts"] or 0) if "attempts" in keys else 0,
            "lastError": row["last_error"] if "last_error" in keys else None,
            "nextRetryAt": row["next_retry_at"] if "next_retry_at" in keys else None,
            "deliveredAt": row["delivered_at"] if "delivered_at" in keys else None,
        }

    @staticmethod
    def _to_record(row: sqlite3.Row) -> ShellSessionRecord:
        try:
            disabled = json.loads(row["disabled_skill_names"] or "[]")
        except Exception:
            disabled = []
        return ShellSessionRecord(
            session_id=str(row["session_id"]),
            client_request_id=str(row["client_request_id"]),
            owner_key=str(row["owner_key"]),
            scope_id=str(row["scope_id"]),
            backend=str(row["backend"]),
            sandbox_id=str(row["sandbox_id"]),
            generation=int(row["generation"] or 1),
            remote_pid=int(row["remote_pid"] or 0),
            tty=bool(row["tty"]),
            cwd=str(row["cwd"] or "."),
            remote_root=str(row["remote_root"] or ""),
            workspace_root=str(row["workspace_root"] or ""),
            skill_library_root=row["skill_library_root"],
            disabled_skill_names=[str(item) for item in disabled],
            timeout_sec=int(row["timeout_sec"] or 600),
            status=str(row["status"] or ""),
            active_command_id=row["active_command_id"],
            command_status=row["command_status"],
            command_text=str(row["command_text"] or ""),
            command_exit_code=row["command_exit_code"],
            exit_code=row["exit_code"],
            cursor=int(row["cursor"] or 0),
            truncated=bool(row["truncated"]),
            timed_out=bool(row["timed_out"]),
            sync_warning=row["sync_warning"],
            sentinel_nonce=str(row["sentinel_nonce"] or ""),
            created_at=float(row["created_at"] or 0),
            last_used_at=float(row["last_used_at"] or 0),
            background=bool(row["background"]) if "background" in row.keys() else False,
            completion_written=(
                bool(row["completion_written"])
                if "completion_written" in row.keys() else False
            ),
            orphan_state=str(row["orphan_state"] or ""),
            orphan_evidence=str(row["orphan_evidence"] or ""),
        )

    def close(self) -> None:
        with self._lock:
            if self._conn is not None:
                self._conn.close()
                self._conn = None
