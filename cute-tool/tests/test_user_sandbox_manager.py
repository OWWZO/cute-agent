# -*- coding: utf-8 -*-
import sqlite3
import threading
import time
from pathlib import Path
from types import SimpleNamespace

import pytest
from e2b.exceptions import SandboxNotFoundException, SandboxNotRunningException

from cute_tool.tool.user_sandbox_manager import (
    SandboxBindingLostError,
    SandboxBindingUnavailableError,
    SessionBusyError,
    UserSandboxManager,
    _sync_disk,
)


class _RunTracker:
    def __init__(self):
        self.lock = threading.Lock()
        self.started = threading.Event()
        self.calls = 0
        self.active = 0
        self.max_active = 0

    def run(self, command, cwd=None, timeout=None, user=None):
        if command == "work":
            with self.lock:
                self.calls += 1
                self.active += 1
                self.max_active = max(self.max_active, self.active)
                self.started.set()
            time.sleep(0.08)
            with self.lock:
                self.active -= 1
        return SimpleNamespace(exit_code=0, stdout="", stderr="")


class _FakeSandbox:
    def __init__(self, sandbox_id="sandbox-1", tracker=None):
        self.sandbox_id = sandbox_id
        self.tracker = tracker or _RunTracker()
        self.commands = self
        self.run_calls: list[tuple[str, str | None, int | None]] = []
        self.pause_calls: list[bool] = []
        self.kill_calls = 0
        self.timeout_calls: list[int] = []

    def run(self, command, cwd=None, timeout=None, user=None):
        self.run_calls.append((command, cwd, timeout))
        return self.tracker.run(command, cwd=cwd, timeout=timeout)

    def pause(self, keep_memory=True):
        self.pause_calls.append(bool(keep_memory))
        return True

    def kill(self):
        self.kill_calls += 1

    def set_timeout(self, timeout):
        self.timeout_calls.append(timeout)


class _BrowserAwareSandbox(_FakeSandbox):
    def __init__(self, sandbox_id="sandbox-1"):
        super().__init__(sandbox_id)
        self.browser_running = False
        self.browser_start_count = 0

    def run(self, command, cwd=None, timeout=None, user=None):
        self.run_calls.append((command, cwd, timeout))
        if command == "/usr/local/bin/ensure_desktop_chromium.sh":
            if not self.browser_running:
                self.browser_start_count += 1
                self.browser_running = True
            return SimpleNamespace(exit_code=0, stdout="", stderr="")
        return self.tracker.run(command, cwd=cwd, timeout=timeout)

    def pause(self, keep_memory=True):
        result = super().pause(keep_memory)
        if not keep_memory:
            self.browser_running = False
        return result


def _make_manager(
    db_path: Path,
    sandbox: _FakeSandbox,
    clock: list[float],
    *,
    debounce_sec=3,
    idle_sec=1200,
    connect_calls=None,
    create_calls=None,
    info_fn=None,
):
    connect_calls = connect_calls if connect_calls is not None else []
    create_calls = create_calls if create_calls is not None else []

    def create(*args, **kwargs):
        create_calls.append(kwargs)
        return sandbox

    def connect(sandbox_id, **kwargs):
        connect_calls.append(sandbox_id)
        return sandbox

    return UserSandboxManager(
        db_path=str(db_path),
        create_fn=create,
        connect_fn=connect,
        info_fn=info_fn,
        pause_fn=lambda value, keep_memory: value.pause(keep_memory),
        debounce_sec=debounce_sec,
        idle_sec=idle_sec,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )


def _hold_row(db_path, owner="user:one"):
    with sqlite3.connect(db_path) as connection:
        return connection.execute(
            """
            SELECT hold_mode, hold_until, state, in_flight
            FROM e2b_user_sandbox WHERE owner_key = ?
            """,
            (owner,),
        ).fetchone()


def test_same_owner_acquire_creates_once_and_release_never_kills(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    creates = []
    manager = _make_manager(
        tmp_path / "sandbox.db", sandbox, clock, create_calls=creates
    )
    try:
        first = manager.acquire("user:one")
        second = manager.acquire("user:one")
        assert first.sandbox is sandbox
        assert second.sandbox is sandbox
        assert len(creates) == 1

        manager.release("user:one")
        manager.release("user:one")
        clock[0] += 3
        manager.process_due_pauses()
        manager.shutdown()
        assert sandbox.kill_calls == 0
    finally:
        manager.shutdown()


def test_acquire_keeps_browser_launcher_idempotent_across_pause_modes(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _BrowserAwareSandbox()
    manager = _make_manager(db_path, sandbox, clock, idle_sec=1)
    try:
        manager.acquire("user:one")
        manager.acquire("user:one")
        assert sandbox.browser_start_count == 1

        manager.release("user:one")
        manager.release("user:one")
        clock[0] += 3
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
        assert sandbox.browser_running

        manager.acquire("user:one")
        assert sandbox.browser_start_count == 1
        manager.release("user:one")

        clock[0] += 3
        manager.process_due_pauses()
        manager.reap_idle()
        assert sandbox.pause_calls == [True, True, False]
        assert not sandbox.browser_running

        manager.acquire("user:one")
        assert sandbox.browser_start_count == 2
    finally:
        manager.shutdown()


def test_new_manager_reconnects_persisted_sandbox(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox("persisted-id")
    first = _make_manager(db_path, sandbox, clock)
    first.acquire("user:one")
    first.release("user:one")
    first.shutdown()

    connect_calls = []
    creates = []
    second = _make_manager(
        db_path,
        sandbox,
        clock,
        connect_calls=connect_calls,
        create_calls=creates,
    )
    try:
        lease = second.acquire("user:one")
        assert lease.sandbox_id == "persisted-id"
        assert connect_calls == ["persisted-id"]
        assert creates == []
        second.release("user:one")
    finally:
        second.shutdown()


def test_acquire_keeps_binding_when_reconnect_has_transient_failure(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox("persisted-id")
    first = _make_manager(db_path, sandbox, clock)
    first.acquire("user:one")
    first.release("user:one")
    first.shutdown()

    creates = []

    def connect(_sandbox_id, **_kwargs):
        raise RuntimeError("temporary network error")

    second = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: creates.append(kwargs),
        connect_fn=connect,
        pause_fn=lambda value, keep_memory: value.pause(keep_memory),
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        with pytest.raises(SandboxBindingUnavailableError):
            second.acquire("user:one")
        assert creates == []
        with sqlite3.connect(db_path) as connection:
            row = connection.execute(
                "SELECT sandbox_id, state FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()
        assert row == ("persisted-id", "RUNNING")
    finally:
        second.shutdown()


def test_paused_binding_resumes_same_id_without_create(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    first_sandbox = _FakeSandbox("persisted-id")
    first = _make_manager(db_path, first_sandbox, clock)
    first.acquire("user:one")
    first.release("user:one")
    first.shutdown()

    created = []
    connect_calls = []
    probe_calls = []
    fresh = _FakeSandbox("persisted-id")

    def connect(sandbox_id, **kwargs):
        connect_calls.append((sandbox_id, kwargs.get("timeout")))
        if len(connect_calls) == 1:
            raise SandboxNotRunningException("sandbox was not found")
        return fresh

    def probe(sandbox_id):
        probe_calls.append(sandbox_id)
        return SimpleNamespace(state="paused")

    second = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: created.append(kwargs),
        connect_fn=connect,
        info_fn=probe,
        pause_fn=lambda value, keep_memory: value.pause(keep_memory),
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        lease = second.acquire(
            "user:one", timeout_sec=60, ensure_desktop=False
        )
        assert lease.sandbox_id == "persisted-id"
        assert lease.sandbox is fresh
        assert created == []
        assert connect_calls == [
            ("persisted-id", 300),
            ("persisted-id", 300),
        ]
        assert probe_calls == ["persisted-id"]
        row = second._load("user:one")
        assert row["sandbox_id"] == "persisted-id"
        assert row["state"] == "RUNNING"
        second.release("user:one")
    finally:
        second.shutdown()


def test_missing_binding_returns_410_without_create(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    first = _make_manager(db_path, _FakeSandbox("persisted-id"), clock)
    first.acquire("user:one")
    first.release("user:one")
    first.shutdown()

    created = []

    def connect(_sandbox_id, **_kwargs):
        raise SandboxNotRunningException("sandbox was not found")

    def probe(_sandbox_id):
        raise SandboxNotFoundException("gone")

    second = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: created.append(kwargs),
        connect_fn=connect,
        info_fn=probe,
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        with pytest.raises(SandboxBindingLostError):
            second.acquire("user:one", ensure_desktop=False)
        assert created == []
        row = second._load("user:one")
        assert row["sandbox_id"] == "persisted-id"
        assert row["state"] == "LOST"
    finally:
        second.shutdown()


def test_unavailable_probe_returns_503_and_preserves_binding(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    first = _make_manager(db_path, _FakeSandbox("persisted-id"), clock)
    first.acquire("user:one")
    first.release("user:one")
    first.shutdown()

    created = []

    def connect(_sandbox_id, **_kwargs):
        raise SandboxNotRunningException("sandbox was not found")

    def probe(_sandbox_id):
        raise RuntimeError("network down")

    second = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: created.append(kwargs),
        connect_fn=connect,
        info_fn=probe,
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        with pytest.raises(SandboxBindingUnavailableError):
            second.acquire("user:one", ensure_desktop=False)
        assert created == []
        row = second._load("user:one")
        assert row["sandbox_id"] == "persisted-id"
        assert row["state"] == "RUNNING"
    finally:
        second.shutdown()


def test_acquire_fails_closed_when_bound_sandbox_is_gone(
    tmp_path,
    monkeypatch,
):
    clock = [100.0]
    stale = _FakeSandbox("stale-id")
    creates = []

    def create(*args, **kwargs):
        creates.append(kwargs)
        return stale

    def ensure(sandbox):
        if sandbox is stale:
            raise SandboxNotFoundException("The sandbox was not found")

    monkeypatch.setattr(
        "cute_tool.tool.user_sandbox_manager.ensure_e2b_desktop_chromium_ready",
        ensure,
    )
    manager = UserSandboxManager(
        db_path=str(tmp_path / "sandbox.db"),
        create_fn=create,
        connect_fn=lambda sandbox_id, **kwargs: stale,
        pause_fn=lambda value, keep_memory: value.pause(keep_memory),
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        with pytest.raises(SandboxBindingLostError) as raised:
            manager.acquire("user:one")
        assert "stale-id" in str(raised.value)
        assert len(creates) == 1
        with sqlite3.connect(tmp_path / "sandbox.db") as connection:
            row = connection.execute(
                """
                SELECT sandbox_id, state, generation
                FROM e2b_user_sandbox WHERE owner_key = ?
                """,
                ("user:one",),
            ).fetchone()
        assert row == ("stale-id", "LOST", 2)
    finally:
        manager.shutdown()


def test_acquire_can_skip_desktop_chromium_for_code_execution(
    tmp_path,
    monkeypatch,
):
    clock = [100.0]
    sandbox = _FakeSandbox()
    calls = []

    def ensure(_sandbox):
        calls.append(_sandbox)

    monkeypatch.setattr(
        "cute_tool.tool.user_sandbox_manager.ensure_e2b_desktop_chromium_ready",
        ensure,
    )
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        lease = manager.acquire("user:one", ensure_desktop=False)
        assert lease.sandbox is sandbox
        assert calls == []
        manager.release("user:one")
    finally:
        manager.shutdown()


def test_debounce_pause_can_be_cancelled_then_runs_once(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        manager.release("user:missing")
        lease = manager.acquire("user:one")
        manager.release("user:one")

        clock[0] += 1
        manager.process_due_pauses()
        assert sandbox.pause_calls == []

        manager.acquire("user:one")
        manager.release("user:one")
        clock[0] += 2
        manager.process_due_pauses()
        assert sandbox.pause_calls == []

        clock[0] += 1
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
        assert sandbox.kill_calls == 0
    finally:
        manager.shutdown()


def test_full_paused_acquire_reconnects_without_compacting(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    connect_calls = []
    manager = _make_manager(
        tmp_path / "sandbox.db", sandbox, clock, connect_calls=connect_calls
    )
    try:
        manager.acquire("user:one")
        manager.release("user:one")
        clock[0] += 3
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]

        clock[0] += 600
        lease = manager.acquire("user:one")
        assert lease.sandbox_id == "sandbox-1"
        assert connect_calls == ["sandbox-1"]
        assert sandbox.pause_calls == [True]
        manager.release("user:one")
    finally:
        manager.shutdown()


def test_full_paused_idle_reaps_to_fs_only_pause(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.release("user:one")
        clock[0] += 3
        manager.process_due_pauses()
        clock[0] += 1260
        manager.reap_idle()

        assert sandbox.pause_calls == [True, False]
        assert ("sync", None, 30) in sandbox.run_calls
        with sqlite3.connect(tmp_path / "sandbox.db") as connection:
            state = connection.execute(
                "SELECT state FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()[0]
        assert state == "FS_ONLY_PAUSED"
    finally:
        manager.shutdown()


def test_compact_skips_sync_without_command_channel():
    class SandboxWithoutCommands:
        commands = None
        run_code_calls = 0

        def run_code(self, *_args, **_kwargs):
            self.run_code_calls += 1
            raise AssertionError("compact sync must not start Jupyter")

    sandbox = SandboxWithoutCommands()

    _sync_disk(sandbox)

    assert sandbox.run_code_calls == 0


def test_reap_does_not_pause_while_in_flight(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.acquire("user:one")
        manager.release("user:one")
        clock[0] += 10
        manager.reap_idle()
        assert sandbox.pause_calls == []
        manager.release("user:one")
    finally:
        manager.shutdown()


def test_context_gate_serializes_same_session_and_overlaps_different_sessions(tmp_path):
    clock = [100.0]
    tracker = _RunTracker()
    sandbox = _FakeSandbox(tracker=tracker)
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)

    def execute(session_id):
        lease = manager.acquire("user:one")
        try:
            with manager.context_gate("user:one", session_id):
                lease.sandbox.commands.run("work")
        finally:
            manager.release("user:one")

    try:
        first = threading.Thread(target=execute, args=("same",))
        second = threading.Thread(target=execute, args=("same",))
        first.start()
        assert tracker.started.wait(1)
        second.start()
        time.sleep(0.02)
        assert tracker.calls == 1
        first.join()
        second.join()
        assert tracker.max_active == 1

        tracker.started.clear()
        tracker.calls = 0
        tracker.max_active = 0
        first = threading.Thread(target=execute, args=("one",))
        second = threading.Thread(target=execute, args=("two",))
        first.start()
        second.start()
        first.join()
        second.join()
        assert tracker.max_active == 2
    finally:
        manager.shutdown()


def test_init_schema_alters_legacy_table(tmp_path):
    db_path = tmp_path / "sandbox.db"
    with sqlite3.connect(db_path) as connection:
        connection.execute(
            """
            CREATE TABLE e2b_user_sandbox (
                owner_key TEXT PRIMARY KEY,
                sandbox_id TEXT,
                state TEXT,
                keep_memory INTEGER,
                last_used_at REAL,
                in_flight INTEGER,
                generation INTEGER,
                updated_at REAL
            )
            """
        )
        connection.execute(
            "INSERT INTO e2b_user_sandbox VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            ("user:one", "sid", "RUNNING", 1, 100, 0, 1, 100),
        )
        connection.commit()
    clock = [100.0]
    manager = _make_manager(db_path, _FakeSandbox(), clock)
    try:
        manager.enter_user_operating("user:one", ttl_sec=600)
        row = _hold_row(db_path)
        assert row[0] == "user_operating"
        assert row[1] == 700.0
    finally:
        manager.shutdown()


def test_hold_suppresses_debounce_until_deadline(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")

        clock[0] += 3
        manager.process_due_pauses()
        assert sandbox.pause_calls == []
        row = _hold_row(db_path)
        assert row[0] == "user_operating"
        assert row[1] == 700.0

        clock[0] = 700.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
        row = _hold_row(db_path)
        assert not row[0]
        assert row[1] is None
        assert row[2] == "FULL_PAUSED"
    finally:
        manager.shutdown()


def test_context_gate_times_out_only_when_timeout_is_explicit(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        with manager.context_gate("user:one", "same"):
            with pytest.raises(SessionBusyError, match="同会话正在执行"):
                with manager.context_gate(
                    "user:one",
                    "same",
                    wait_timeout_sec=0.01,
                ):
                    pass
        with manager.context_gate(
            "user:one",
            "same",
            wait_timeout_sec=0.01,
        ):
            pass
    finally:
        manager.shutdown()


def test_hold_acquire_release_does_not_extend_deadline(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        original = _hold_row(db_path)[1]

        clock[0] = 250.0
        manager.acquire("user:one")
        manager.release("user:one")
        assert _hold_row(db_path)[1] == original
        assert sandbox.pause_calls == []

        clock[0] = 700.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
    finally:
        manager.shutdown()


def test_session_counter_reports_last_and_runs_settle_once(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    settled = []
    try:
        manager.enter_session("user:one", "s1")
        manager.enter_session("user:one", "s1")

        assert (
            manager.leave_session(
                "user:one", "s1", on_last=lambda: settled.append("first")
            )
            is False
        )
        assert settled == []

        assert (
            manager.leave_session(
                "user:one", "s1", on_last=lambda: settled.append("last")
            )
            is True
        )
        assert settled == ["last"]
        assert ("user:one", "s1") not in manager._session_inflight
    finally:
        manager.shutdown()


def test_leave_session_swallows_settle_failure(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)

    def boom():
        raise RuntimeError("settle failed")

    try:
        manager.enter_session("user:one", "s1")
        assert manager.leave_session("user:one", "s1", on_last=boom) is True
        assert ("user:one", "s1") not in manager._session_inflight
    finally:
        manager.shutdown()


def test_settle_lock_blocks_new_session_enters(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    started = threading.Event()
    release = threading.Event()
    entered = threading.Event()

    def settle():
        started.set()
        release.wait(2)

    try:
        manager.enter_session("user:one", "s1")
        settler = threading.Thread(
            target=lambda: manager.leave_session("user:one", "s1", on_last=settle)
        )
        settler.start()
        assert started.wait(1)

        entrant = threading.Thread(
            target=lambda: (manager.enter_session("user:one", "s1"), entered.set())
        )
        entrant.start()
        time.sleep(0.1)
        assert not entered.is_set()

        release.set()
        settler.join()
        entrant.join()
        assert entered.is_set()
    finally:
        manager.shutdown()


def test_acquire_renews_sandbox_timeout_without_shortening_it(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        manager.release(manager.acquire("user:one", timeout_sec=600).owner_key)

        manager.release(manager.acquire("user:one", timeout_sec=60).owner_key)
        # 短命令也必须续期，但不能把 720 秒的 floor 缩回 300 秒。
        assert sandbox.timeout_calls == [720, 720]

        manager.release(manager.acquire("user:one", timeout_sec=1200).owner_key)
        assert sandbox.timeout_calls == [720, 720, 1320]
    finally:
        manager.shutdown()


def test_connect_uses_effective_timeout_before_readiness(tmp_path, monkeypatch):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    first = _make_manager(db_path, _FakeSandbox("persisted-id"), clock)
    first.acquire("user:one", timeout_sec=600)
    first.release("user:one")
    first.shutdown()

    connect_calls = []
    fresh = _FakeSandbox("persisted-id")
    readiness = []

    def connect(sandbox_id, **kwargs):
        connect_calls.append((sandbox_id, kwargs.get("timeout")))
        return fresh

    def ensure(sandbox):
        readiness.append(list(sandbox.timeout_calls))

    monkeypatch.setattr(
        "cute_tool.tool.user_sandbox_manager.ensure_e2b_desktop_chromium_ready",
        ensure,
    )
    second = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: pytest.fail("must not create"),
        connect_fn=connect,
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        lease = second.acquire("user:one", timeout_sec=60)
        assert lease.sandbox is fresh
        assert connect_calls == [("persisted-id", 720)]
        # set_timeout 必须在 readiness 之前执行；60 秒请求不能缩短 720 秒 floor。
        assert readiness == [[720]]
        second.release("user:one")
    finally:
        second.shutdown()


def test_readiness_paused_reconnects_same_id_and_retries(
    tmp_path, monkeypatch
):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    first = _make_manager(db_path, _FakeSandbox("persisted-id"), clock)
    first.acquire("user:one")
    first.release("user:one")
    first.shutdown()

    sandbox_one = _FakeSandbox("persisted-id")
    sandbox_two = _FakeSandbox("persisted-id")
    connect_calls = []
    created = []
    attempted = []

    def connect(sandbox_id, **kwargs):
        connect_calls.append((sandbox_id, kwargs.get("timeout")))
        return sandbox_one if len(connect_calls) == 1 else sandbox_two

    def probe(sandbox_id):
        assert sandbox_id == "persisted-id"
        return SimpleNamespace(state="paused")

    def ensure(sandbox):
        attempted.append(sandbox)
        if sandbox is sandbox_one:
            raise SandboxNotRunningException("sandbox was not found")

    monkeypatch.setattr(
        "cute_tool.tool.user_sandbox_manager.ensure_e2b_desktop_chromium_ready",
        ensure,
    )
    second = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: created.append(kwargs),
        connect_fn=connect,
        info_fn=probe,
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        lease = second.acquire("user:one")
        assert lease.sandbox is sandbox_two
        assert attempted == [sandbox_one, sandbox_two]
        assert connect_calls == [
            ("persisted-id", 300),
            ("persisted-id", 300),
        ]
        assert created == []
        second.release("user:one")
    finally:
        second.shutdown()


def test_acquire_marks_binding_lost_when_timeout_renewal_reports_gone(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox("sandbox-1")

    def gone_timeout(_timeout):
        raise SandboxNotFoundException("sandbox not found")

    sandbox.set_timeout = gone_timeout
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        with pytest.raises(SandboxBindingLostError):
            manager.acquire("user:one")

        row = manager._load("user:one")
        assert row["sandbox_id"] == "sandbox-1"
        assert row["state"] == "LOST"
    finally:
        manager.shutdown()


def test_timeout_floor_survives_subsequent_upserts(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    try:
        manager.release(manager.acquire("user:one", timeout_sec=1200).owner_key)
        floor = manager._timeout_floor("user:one")
        assert floor > 0

        # 后续短命令会反复 upsert；已提升的 timeout floor 不能被 NULL/默认值覆盖。
        for _ in range(3):
            clock[0] += 1
            manager.release(manager.acquire("user:one", timeout_sec=60).owner_key)

        assert manager._timeout_floor("user:one") == floor
    finally:
        manager.shutdown()


def test_startup_scan_keeps_unexpired_foreign_lease(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        with sqlite3.connect(db_path) as connection:
            connection.execute(
                """
                UPDATE e2b_user_sandbox
                SET lease_owner = ?, lease_expires_at = ?, updated_at = ?
                WHERE owner_key = ?
                """,
                ("other-live-instance", clock[0] + 60, clock[0], "user:one"),
            )

        manager.recover_on_startup()

        with sqlite3.connect(db_path) as connection:
            row = connection.execute(
                "SELECT state, in_flight FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()
        assert row == ("RUNNING", 1)
        assert sandbox.pause_calls == []
    finally:
        manager.shutdown()


def test_startup_scan_reclaims_expired_foreign_lease(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        with sqlite3.connect(db_path) as connection:
            connection.execute(
                """
                UPDATE e2b_user_sandbox
                SET lease_owner = ?, lease_expires_at = ?
                WHERE owner_key = ?
                """,
                ("dead-instance", clock[0] - 1, "user:one"),
            )

        manager.recover_on_startup()

        with sqlite3.connect(db_path) as connection:
            row = connection.execute(
                "SELECT in_flight FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()
        assert row == (0,)
    finally:
        manager.shutdown()


def test_hold_expiry_waits_for_in_flight_then_pauses_immediately(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        manager.acquire("user:one")

        clock[0] = 700.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == []
        row = _hold_row(db_path)
        assert row[0] == "user_operating"
        assert row[1] == 700.0
        assert row[3] == 1

        manager.release("user:one")
        assert sandbox.pause_calls == [True]
        row = _hold_row(db_path)
        assert not row[0]
        assert row[2] == "FULL_PAUSED"
    finally:
        manager.shutdown()


def test_exit_user_operating_restores_debounce(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        manager.exit_user_operating("user:one")
        assert _hold_row(db_path)[0] == ""

        clock[0] += 3
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
    finally:
        manager.shutdown()


def test_second_enter_resets_hold_until(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        assert _hold_row(db_path)[1] == 700.0

        clock[0] = 200.0
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        assert _hold_row(db_path)[1] == 800.0

        clock[0] = 700.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == []

        clock[0] = 800.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
    finally:
        manager.shutdown()


def test_expired_hold_reconnects_when_live_missing(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox("persisted-id")
    first = _make_manager(db_path, sandbox, clock)
    first.acquire("user:one")
    first.enter_user_operating("user:one", ttl_sec=600)
    first.release("user:one")
    first.shutdown()

    clock[0] = 700.0
    connect_calls = []
    second = _make_manager(db_path, sandbox, clock, connect_calls=connect_calls)
    try:
        second.process_due_pauses()
        assert connect_calls == ["persisted-id"]
        assert sandbox.pause_calls == [True]
        row = _hold_row(db_path)
        assert not row[0]
        assert row[2] == "FULL_PAUSED"
    finally:
        second.shutdown()


def test_hold_full_pause_then_idle_still_compacts(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        clock[0] = 700.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]

        clock[0] += 1260
        manager.reap_idle()
        assert sandbox.pause_calls == [True, False]
        assert _hold_row(db_path)[2] == "FS_ONLY_PAUSED"
    finally:
        manager.shutdown()


def test_hold_busy_pause_keeps_deadline(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    attempts = {"n": 0}

    def pause_fn(value, keep_memory):
        attempts["n"] += 1
        if attempts["n"] == 1:
            raise RuntimeError("503 busy")
        return value.pause(keep_memory)

    manager = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: sandbox,
        connect_fn=lambda sandbox_id, **kwargs: sandbox,
        pause_fn=pause_fn,
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        manager.acquire("user:one")
        manager.enter_user_operating("user:one", ttl_sec=600)
        manager.release("user:one")
        clock[0] = 700.0
        manager.process_due_pauses()
        assert sandbox.pause_calls == []
        row = _hold_row(db_path)
        assert row[0] == "user_operating"
        assert row[1] == 700.0
        assert row[2] == "RUNNING"

        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
        row = _hold_row(db_path)
        assert not row[0]
        assert row[2] == "FULL_PAUSED"
    finally:
        manager.shutdown()


def test_session_context_roundtrip(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    manager = _make_manager(db_path, _FakeSandbox(), clock)
    try:
        manager.save_session_context("user:one", "s1", "sandbox-1", "ctx-1")
        row = manager.load_session_context("user:one", "s1")
        assert row["context_id"] == "ctx-1"
        assert row["sandbox_id"] == "sandbox-1"
        assert row["last_used_at"] == 100.0

        clock[0] += 5
        manager.save_session_context("user:one", "s1", "sandbox-1", "ctx-2")
        row = manager.load_session_context("user:one", "s1")
        assert row["context_id"] == "ctx-2"
        assert row["last_used_at"] == 105.0
        assert manager.oldest_session_contexts("user:one", 10)[0]["session_id"] == "s1"

        manager.delete_session_context("user:one", "s1")
        assert manager.load_session_context("user:one", "s1") is None
    finally:
        manager.shutdown()


def test_startup_scan_compacts_idle_running_sandbox(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.release("user:one")
        manager.save_session_context("user:one", "s1", "sandbox-1", "ctx-1")
        clock[0] += 3600
        manager.recover_on_startup()

        assert sandbox.pause_calls == [False]
        assert manager.load_session_context("user:one", "s1") is None
        with sqlite3.connect(db_path) as connection:
            state = connection.execute(
                "SELECT state FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()[0]
        assert state == "FS_ONLY_PAUSED"
    finally:
        manager.shutdown()


def test_startup_scan_defers_recent_running_sandbox(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.release("user:one")
        manager.save_session_context("user:one", "s1", "sandbox-1", "ctx-1")
        clock[0] += 60
        manager.recover_on_startup()

        assert sandbox.pause_calls == []
        assert "user:one" in manager._pending_pause_at
        assert manager.load_session_context("user:one", "s1") is not None

        clock[0] += 3
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
    finally:
        manager.shutdown()


def test_startup_scan_skips_in_flight_sandbox(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        clock[0] += 3600
        manager.recover_on_startup()

        assert sandbox.pause_calls == []
        assert "user:one" not in manager._pending_pause_at
    finally:
        manager.shutdown()


def test_startup_scan_marks_lost_sandbox(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox("persisted-id")
    first = _make_manager(db_path, sandbox, clock)
    try:
        first.acquire("user:one")
        first.release("user:one")
        first.save_session_context("user:one", "s1", "persisted-id", "ctx-1")
    finally:
        first.shutdown()

    def connect(sandbox_id, **kwargs):
        raise SandboxNotFoundException("sandbox was not found")

    manager = UserSandboxManager(
        db_path=str(db_path),
        create_fn=lambda *args, **kwargs: sandbox,
        connect_fn=connect,
        pause_fn=lambda value, keep_memory: value.pause(keep_memory),
        debounce_sec=3,
        idle_sec=1200,
        hold_sec=600,
        time_fn=lambda: clock[0],
        start_reaper=False,
    )
    try:
        clock[0] += 3600
        manager.recover_on_startup()

        assert sandbox.pause_calls == []
        assert manager.load_session_context("user:one", "s1") is None
        with sqlite3.connect(db_path) as connection:
            row = connection.execute(
                """
                SELECT sandbox_id, state, generation
                FROM e2b_user_sandbox WHERE owner_key = ?
                """,
                ("user:one",),
            ).fetchone()
        assert row == ("persisted-id", "LOST", 2)
    finally:
        manager.shutdown()


def test_compact_deletes_context_records(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.release("user:one")
        manager.save_session_context("user:one", "s1", "sandbox-1", "ctx-1")

        clock[0] += 3
        manager.process_due_pauses()
        clock[0] += 1260
        manager.reap_idle()

        assert sandbox.pause_calls == [True, False]
        assert manager.load_session_context("user:one", "s1") is None
    finally:
        manager.shutdown()


def test_startup_scan_clears_in_flight_left_by_killed_process(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    first = _make_manager(db_path, sandbox, clock)
    try:
        first.acquire("user:one")
        first.save_session_context("user:one", "s1", "sandbox-1", "ctx-1")
        # 进程被强杀：release() 从未执行，in_flight 停在 1。
    finally:
        first.shutdown()

    clock[0] = 4000.0
    second = _make_manager(db_path, sandbox, clock)
    try:
        second.recover_on_startup()

        assert sandbox.pause_calls == [False]
        assert second.load_session_context("user:one", "s1") is None
        with sqlite3.connect(db_path) as connection:
            row = connection.execute(
                "SELECT state, in_flight FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()
        assert row == ("FS_ONLY_PAUSED", 0)
    finally:
        second.shutdown()


def test_startup_scan_keeps_in_flight_started_by_current_process(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        clock[0] += 3600
        manager.recover_on_startup()

        assert sandbox.pause_calls == []
        with sqlite3.connect(db_path) as connection:
            row = connection.execute(
                "SELECT state, in_flight FROM e2b_user_sandbox WHERE owner_key = ?",
                ("user:one",),
            ).fetchone()
        assert row == ("RUNNING", 1)
    finally:
        manager.shutdown()


def test_startup_scan_retries_after_compact_failure(tmp_path):
    db_path = tmp_path / "sandbox.db"
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(db_path, sandbox, clock)
    try:
        manager.acquire("user:one")
        manager.release("user:one")
        manager.save_session_context("user:one", "s1", "sandbox-1", "ctx-1")

        def failing_pause(keep_memory=True):
            raise RuntimeError("network down")

        healthy_pause = sandbox.pause
        sandbox.pause = failing_pause
        clock[0] += 3600
        manager.recover_on_startup()

        # 压缩失败后不能停在 RUNNING 无人处理，必须交回 pending 队列重试。
        assert manager._pending_pause_at["user:one"] == clock[0] + 3
        assert manager.load_session_context("user:one", "s1") is not None

        sandbox.pause = healthy_pause
        clock[0] += 3
        manager.process_due_pauses()
        assert sandbox.pause_calls == [True]
    finally:
        manager.shutdown()


def test_acquire_owner_lock_wait_timeout(tmp_path):
    clock = [100.0]
    sandbox = _FakeSandbox()
    manager = _make_manager(tmp_path / "sandbox.db", sandbox, clock)
    lock = manager._owner_lock("user:one")
    held = threading.Event()
    release = threading.Event()

    def hold_lock():
        lock.acquire()
        held.set()
        release.wait(5)
        lock.release()

    holder = threading.Thread(target=hold_lock, daemon=True)
    holder.start()
    try:
        assert held.wait(2)
        started_at = time.monotonic()
        with pytest.raises(SessionBusyError):
            manager.acquire(
                "user:one", ensure_desktop=False, wait_timeout_sec=0.2
            )
        assert time.monotonic() - started_at < 2.0
    finally:
        release.set()
        holder.join(timeout=2)
        manager.shutdown()
