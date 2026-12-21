# -*- coding: utf-8 -*-
from __future__ import annotations

import json
import sqlite3
import urllib.error

from cute_tool.tool import shell_completion_outbox as outbox
from cute_tool.tool.shell_session_ledger import ShellSessionLedger


def _append(ledger: ShellSessionLedger, *, command_id: str = "cmd-1", output: str = "done\n") -> int:
    return ledger.append_completion(
        session_id="sh_session_1",
        command_id=command_id,
        owner_key="visitor:test",
        scope_id="scope-1",
        status="exited",
        exit_code=0,
        output=output,
        sync_warning=None,
        completed_at=1000.0,
    )


def test_legacy_ledger_migrates_history_as_delivered(tmp_path):
    db_path = tmp_path / "legacy.db"
    conn = sqlite3.connect(str(db_path))
    conn.execute(
        """
        CREATE TABLE e2b_shell_completion (
            seq INTEGER PRIMARY KEY AUTOINCREMENT,
            session_id TEXT NOT NULL,
            command_id TEXT,
            owner_key TEXT,
            scope_id TEXT,
            status TEXT,
            exit_code INTEGER,
            output TEXT NOT NULL,
            sync_warning TEXT,
            completed_at REAL NOT NULL
        )
        """
    )
    conn.execute(
        """
        INSERT INTO e2b_shell_completion (
            session_id, command_id, owner_key, scope_id, status, exit_code,
            output, sync_warning, completed_at
        ) VALUES ('old-session', 'old-cmd', 'u', 's', 'exited', 0, 'old', NULL, 1.0)
        """
    )
    conn.commit()
    conn.close()

    ledger = ShellSessionLedger(str(db_path))
    old = ledger.completions(0)
    assert len(old) == 1
    assert old[0]["deliveryState"] == "delivered"
    assert ledger.pending_completions(now=1000.0) == []

    seq = _append(ledger)
    pending = ledger.pending_completions(now=1000.0)
    assert [row["seq"] for row in pending] == [seq]
    assert pending[0]["deliveryState"] == "pending"
    assert pending[0]["eventId"]
    assert pending[0]["idempotencyKey"] == f"shell:sh_session_1:cmd-1:{seq}"


def test_build_envelope_contains_contract_fields():
    envelope = outbox.build_envelope(
        {
            "seq": 7,
            "eventId": "evt-7",
            "idempotencyKey": "shell:sh_1:cmd-1:7",
            "sessionId": "sh_1",
            "commandId": "cmd-1",
            "ownerKey": "u",
            "scopeId": "s",
            "status": "exited",
            "exitCode": 0,
            "output": "hello",
            "syncWarning": None,
            "completedAt": 1000.5,
            "background": True,
        }
    )
    assert envelope["source"] == "shell"
    assert envelope["type"] == "shell.completed"
    assert envelope["trustLevel"] == "INTERNAL"
    assert envelope["deliveryMode"] == "WAKE_NOW"
    assert envelope["occurredAt"] == 1000500
    assert envelope["subject"] == {"taskId": "sh_1"}
    assert envelope["payload"]["output"] == "hello"
    assert envelope["payload"]["background"] is True


def test_callback_success_marks_delivered(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq = _append(ledger)
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    calls = []

    def fake_post(url, body, headers):
        calls.append((url, body, headers))
        return 200, ""

    assert outbox.deliver_completion(seq, ledger=ledger, now=1001.0, post_fn=fake_post) == "delivered"
    row = ledger.get_completion(seq)
    assert row["deliveryState"] == "delivered"
    assert row["deliveredAt"] == 1001.0
    assert row["attempts"] == 1
    assert calls[0][0] == "http://127.0.0.1:8100/internal/events/ingest"
    assert calls[0][2]["X-Cute-Signature"]
    assert ledger.pending_completions(now=2000.0) == []


def test_callback_failure_retries_with_backoff(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq = _append(ledger)
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")

    def fail_post(url, body, headers):
        raise urllib.error.URLError("connection refused")

    assert outbox.deliver_completion(seq, ledger=ledger, now=1001.0, post_fn=fail_post) == "retry"
    row = ledger.get_completion(seq)
    assert row["deliveryState"] == "pending"
    assert row["attempts"] == 1
    assert row["nextRetryAt"] == 1001.0 + outbox.retry_delay_seconds(1)
    assert ledger.pending_completions(now=1002.0) == []
    assert [r["seq"] for r in ledger.pending_completions(now=row["nextRetryAt"])] == [seq]

    assert outbox.deliver_completion(
        seq, ledger=ledger, now=row["nextRetryAt"], post_fn=lambda *_: (200, "")
    ) == "delivered"
    assert ledger.get_completion(seq)["deliveryState"] == "delivered"


def test_invalid_event_goes_dead(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq = _append(ledger)
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")

    assert outbox.deliver_completion(
        seq,
        ledger=ledger,
        now=1001.0,
        post_fn=lambda *_: (400, '{"errorCode":"INVALID_EVENT"}'),
    ) == "dead"
    row = ledger.get_completion(seq)
    assert row["deliveryState"] == "dead"
    assert "HTTP 400" in row["lastError"]


def test_auth_error_is_recoverable_and_does_not_burn_attempts(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq = _append(ledger)
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    monkeypatch.setenv("CUTE_COMPLETION_MAX_ATTEMPTS", "1")

    assert outbox.deliver_completion(
        seq,
        ledger=ledger,
        now=1001.0,
        post_fn=lambda *_: (401, '{"errorCode":"INTERNAL_AUTH_FAILED"}'),
    ) == "retry"
    row = ledger.get_completion(seq)
    assert row["deliveryState"] == "pending"
    assert outbox.deliver_completion(
        seq,
        ledger=ledger,
        now=row["nextRetryAt"],
        post_fn=lambda *_: (200, ""),
    ) == "delivered"


def test_task_not_registered_409_is_retried(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq = _append(ledger)
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")

    assert outbox.deliver_completion(
        seq,
        ledger=ledger,
        now=1001.0,
        post_fn=lambda *_: (409, '{"errorCode":"TASK_NOT_REGISTERED"}'),
    ) == "retry"
    row = ledger.get_completion(seq)
    assert row["deliveryState"] == "pending"
    assert outbox.deliver_completion(
        seq,
        ledger=ledger,
        now=row["nextRetryAt"],
        post_fn=lambda *_: (200, ""),
    ) == "delivered"


def test_max_attempts_marks_dead(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq = _append(ledger)
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    monkeypatch.setenv("CUTE_COMPLETION_MAX_ATTEMPTS", "2")

    def fail_post(url, body, headers):
        return 503, ""

    assert outbox.deliver_completion(seq, ledger=ledger, now=1001.0, post_fn=fail_post) == "retry"
    next_at = ledger.get_completion(seq)["nextRetryAt"]
    assert outbox.deliver_completion(seq, ledger=ledger, now=next_at, post_fn=fail_post) == "dead"
    assert ledger.get_completion(seq)["deliveryState"] == "dead"


def test_deliver_due_and_requeue(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    seq1 = _append(ledger, command_id="cmd-1")
    seq2 = _append(ledger, command_id="cmd-2")
    monkeypatch.setenv("CUTE_JAVA_INGEST_URL", "http://127.0.0.1:8100")
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    attempts = {"count": 0}

    def flaky_post(url, body, headers):
        attempts["count"] += 1
        if attempts["count"] == 1:
            raise urllib.error.URLError("down")
        return 200, ""

    worker = outbox.ShellCompletionOutbox()
    worker.bind(ledger)
    worker.deliver_due(ledger=ledger, now=1001.0, post_fn=flaky_post)
    states = {
        ledger.get_completion(seq1)["deliveryState"],
        ledger.get_completion(seq2)["deliveryState"],
    }
    assert states == {"pending", "delivered"}

    pending = ledger.pending_completions(now=2000.0)
    worker.deliver_due(ledger=ledger, now=2000.0, post_fn=lambda *_: (200, ""))
    assert pending and ledger.get_completion(pending[0]["seq"])["deliveryState"] == "delivered"

    monkeypatch.setenv("CUTE_COMPLETION_MAX_ATTEMPTS", "1")
    seq3 = _append(ledger, command_id="cmd-3")
    outbox.deliver_completion(
        seq3, ledger=ledger, now=2001.0, post_fn=lambda *_: (_ for _ in ()).throw(urllib.error.URLError("x"))
    )
    assert ledger.get_completion(seq3)["deliveryState"] == "dead"
    assert ledger.requeue_completion(seq3, now=3000.0) is True
    row = ledger.get_completion(seq3)
    assert row["deliveryState"] == "pending"
    assert row["attempts"] == 0


def test_pending_payload_is_valid_json_envelope(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "outbox.db"))
    _append(ledger)
    monkeypatch.delenv("CUTE_JAVA_INGEST_URL", raising=False)
    monkeypatch.delenv("CUTE_INTERNAL_EVENT_SECRET", raising=False)
    assert outbox.deliver_completion(1, ledger=ledger) == "disabled"
    pending = ledger.pending_completions(now=2000.0)
    envelope = outbox.build_envelope(pending[0])
    assert json.loads(json.dumps(envelope))["type"] == "shell.completed"
