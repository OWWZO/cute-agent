# -*- coding: utf-8 -*-
"""Shell session state machine tests with a fake E2B sandbox."""

from __future__ import annotations

import queue
import re
import threading
import time
from types import SimpleNamespace

import pytest

from cute_tool.model.protocal import (
    ShellInputRequest,
    ShellStartRequest,
    ShellTerminateRequest,
)
from cute_tool.tool import shell_session as module
from cute_tool.tool.shell_session_ledger import ShellSessionLedger
from cute_tool.api import shell_proxy, shell_routes


class _FakeWorkspace:
    remote_root = "/home/user/workspace/home"
    is_home = True

    def __init__(self, *args, **kwargs):
        self.settled = 0
        self.final = 0

    def begin_command(self, command=""):
        return None

    def settle_command(self):
        self.settled += 1
        return None

    def settle_final(self):
        self.final += 1
        return None


class _FakePipeHandle:
    def __init__(self, chunks, exit_code=0, block=False):
        self.pid = 100
        self._chunks = list(chunks)
        self._exit_code = exit_code
        self._block = block
        self._released = threading.Event()
        self.stdin = []
        self._result = None

    def __iter__(self):
        for chunk in self._chunks:
            yield chunk, None, None
        if self._block:
            self._released.wait(5)
            yield "late\n", None, None
        self._result = SimpleNamespace(exit_code=self._exit_code)

    def send_stdin(self, data):
        self.stdin.append(data)
        if self._block:
            self._released.set()

    def kill(self):
        self._released.set()


class _FakePtyHandle:
    def __init__(self):
        self.pid = 200
        self._queue = queue.Queue()
        self._closed = False
        self._sentinel = None
        self._reader_generation = 0

    def __iter__(self):
        generation = self._reader_generation
        while not self._closed:
            if generation != self._reader_generation:
                return
            item = self._queue.get(timeout=5)
            if item is None:
                break
            if generation != self._reader_generation:
                self._queue.put(item)
                return
            yield None, None, item

    def kill(self):
        self._closed = True
        self._queue.put(None)

    def feed(self, text: str):
        self._queue.put(text.encode("utf-8"))

    def reconnect_reader(self):
        self._reader_generation += 1
        return self


class _FakePty:
    def __init__(self):
        self.handle = _FakePtyHandle()
        self.connect_calls = []

    def create(self, size, cwd=None, envs=None, timeout=0):
        return self.handle

    def connect(self, pid, timeout=0):
        self.connect_calls.append((pid, timeout))
        return self.handle.reconnect_reader()

    def send_stdin(self, pid, data):
        text = data.decode("utf-8")
        match = re.search(r"__CUTE_CMD_DONE__([0-9a-f]+):%s", text)
        command = ""
        if "{ \n" in text and "\n};" in text:
            body = text.split("{ \n", 1)[1].split("\n};", 1)[0]
            lines = body.splitlines()
            if lines and lines[0].strip() == module._PTY_STARTUP_COMMAND:
                lines = lines[1:]
            command = "\n".join(lines).strip()
        output = f"ran:{command}\n"
        if command.strip() == "false":
            code = 1
        elif command.strip().startswith("echo "):
            output += command.strip()[5:] + "\n"
            code = 0
        else:
            code = 0
        if match:
            output += f"\x1e__CUTE_CMD_DONE__{match.group(1)}:{code}\x1e\n"
        self.handle.feed(output)

    def kill(self, pid):
        self.handle.kill()
        return True


class _FakeCommands:
    def __init__(self, handle):
        self.handle = handle
        self.calls = []

    def run(self, *args, **kwargs):
        self.calls.append(kwargs)
        return self.handle


class _FakeSandbox:
    def __init__(self, handle, pty=None):
        self.commands = _FakeCommands(handle)
        self.pty = pty or _FakePty()


class _FakeLease:
    def __init__(self, sandbox):
        self.sandbox = sandbox
        self.sandbox_id = "sbx-1"
        self.generation = 1
        self.owner_key = "visitor:test"


class _FakeManager:
    def __init__(self, sandbox):
        self.sandbox = sandbox
        self.released = 0

    def acquire(self, owner_key, timeout_sec=120, ensure_desktop=False, **kwargs):
        return _FakeLease(self.sandbox)

    def release(self, owner_key):
        self.released += 1


def _request(**overrides):
    values = dict(
        clientRequestId="client-1",
        ownerKey="visitor:test",
        scopeId="scope-1",
        command="echo hi",
        cwd=".",
        workspaceRoot="C:/tmp/home-data/test/home",
        tty=False,
        yieldTimeMs=1000,
        maxOutputTokens=1000,
        timeoutSec=30,
    )
    values.update(overrides)
    return ShellStartRequest(**values)


def _service(monkeypatch, handle, pty=None, ledger=None):
    monkeypatch.setattr(module, "_SessionWorkspace", _FakeWorkspace)
    monkeypatch.setattr(
        module,
        "get_shell_completion_outbox",
        lambda: SimpleNamespace(bind=lambda ledger: None, notify=lambda seq=None: None),
    )
    registry = module.ShellSessionRegistry(
        ledger or ShellSessionLedger(":memory:")
    )
    service = module.ShellSessionService(registry)
    service.manager = _FakeManager(_FakeSandbox(handle, pty))
    return service


def _wait_for_completions(service, expected=1, timeout=2.0):
    deadline = time.monotonic() + timeout
    rows = []
    while time.monotonic() < deadline:
        rows = service.registry.completions(0)
        if len(rows) >= expected:
            return rows
        time.sleep(0.01)
    return rows


def test_fast_pipe_command_returns_exit_code(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    result = service.start(_request())

    assert result.status == "exited"
    assert result.exit_code == 0
    assert "hi" in result.output
    assert service.manager.released >= 1
    assert service.registry.completions(0) == []


def test_pipe_cwd_is_resolved_under_remote_root(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))

    result = service.start(_request(cwd="src"))

    assert service.manager.sandbox.commands.calls[0]["cwd"] == "/home/user/workspace/home/src"
    assert result.cwd == "/home/user/workspace/home/src"


def test_pipe_cwd_cannot_escape_remote_root(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))

    with pytest.raises(module.ShellSessionError) as raised:
        service.start(_request(cwd="../../etc"))

    assert raised.value.error_code == "SHELL_CWD_INVALID"


def test_missing_exit_code_is_reported_as_unknown(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"], exit_code=None))

    result = service.start(_request())

    assert result.exit_code is None
    assert result.command_status == "unknown"


def test_buffer_is_bounded_and_keeps_head_and_tail():
    session = module.ShellSession(
        session_id="s-1",
        client_request_id="c-1",
        owner_key="o",
        scope_id="scope",
        backend="e2b",
        sandbox_id="sbx",
        generation=1,
        remote_pid=1,
        tty=False,
        cwd=".",
        workspace_root=module.Path("."),
        skill_library_root=None,
        disabled_skill_names=set(),
        timeout_sec=30,
        created_at=time.time(),
        last_used_at=time.time(),
    )

    session.append_output(b"HEAD\n" + b"x" * (5 * 1024 * 1024) + b"\nTAIL")

    assert len(session.buffer) <= module._MAX_BUFFER_BYTES
    assert session.buffer.startswith(b"HEAD")
    assert session.buffer.endswith(b"TAIL")
    assert b"output truncated" in session.buffer
    assert session.buffer_truncated is True


def test_background_pipe_command_writes_completion_when_finished(monkeypatch):
    handle = _FakePipeHandle(["started\n"], block=True)
    service = _service(monkeypatch, handle)
    started = service.start(_request(command="sleep 10", yieldTimeMs=250))

    assert started.session_id
    assert started.status == "running_command"
    assert service.registry.completions(0) == []

    handle.send_stdin("continue\n")
    finished = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1", chars="", yieldTimeMs=2000,
    ))

    assert finished.status == "exited"
    rows = _wait_for_completions(service)
    assert len(rows) == 1
    assert rows[0]["sessionId"] == started.session_id
    assert rows[0]["status"] == "exited"
    assert rows[0]["background"] is True


def test_long_pipe_command_returns_session_and_polls(monkeypatch):
    handle = _FakePipeHandle(["started\n"], block=True)
    service = _service(monkeypatch, handle)
    started = service.start(_request(command="sleep 10", yieldTimeMs=300))

    assert started.status in {"running_command", "exiting"}
    assert started.session_id
    assert "started" in started.output

    polled = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1", chars="", yieldTimeMs=500,
    ))
    assert polled.status in {"running_command", "exiting"}

    handle.send_stdin("y\n")
    finished = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1", chars="", yieldTimeMs=1000,
    ))
    assert finished.status in {"exited", "running_command", "exiting"}


def test_owner_mismatch_is_rejected(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"], block=True))
    started = service.start(_request(command="sleep 10", yieldTimeMs=250))

    with pytest.raises(module.ShellSessionError) as error:
        service.describe(started.session_id, "visitor:other", "scope-1")
    assert error.value.error_code == "SHELL_SESSION_NOT_OWNED"


def test_pty_command_and_continuation(monkeypatch):
    pty = _FakePty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(command="echo hi", tty=True, yieldTimeMs=2000))

    assert started.status == "idle"
    assert started.pty is True
    assert "hi" in started.output
    assert started.command_exit_code == 0
    assert service.registry.completions(0) == []

    second = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1", chars="echo next\n", yieldTimeMs=2000,
    ))
    assert second.status == "idle"
    assert "next" in second.output
    assert service.manager.released >= 1


class _SlowPty(_FakePty):
    """模拟命令跑得比 yield 窗口慢：sentinel 延迟到达，start 先返回 running。"""

    def __init__(self, delay: float = 0.5):
        super().__init__()
        self.delay = delay

    def send_stdin(self, pid, data):
        text = data.decode("utf-8")
        match = re.search(r"__CUTE_CMD_DONE__([0-9a-f]+):%s", text)
        if not match:
            return
        nonce = match.group(1)
        self.handle.feed(f"started:{nonce}\n")

        def finish():
            time.sleep(self.delay)
            self.handle.feed(f"\x1e__CUTE_CMD_DONE__{nonce}:0\x1e\n")

        threading.Thread(target=finish, daemon=True).start()


def test_background_pty_command_writes_command_completion(monkeypatch):
    pty = _SlowPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(
        command="sleep 1", tty=True, yieldTimeMs=250,
    ))

    assert started.status == "running_command"
    assert service.registry.completions(0) == []

    rows = _wait_for_completions(service)
    assert len(rows) == 1
    assert rows[0]["sessionId"] == started.session_id
    assert rows[0]["status"] == "idle"
    assert rows[0]["completionKind"] == "command"
    assert rows[0]["commandId"] == started.command_id
    assert rows[0]["background"] is True


def test_second_tty_command_completion_output_is_isolated(monkeypatch):
    pty = _SlowPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(command="sleep 1", tty=True, yieldTimeMs=250))
    first = _wait_for_completions(service)
    assert first[0]["completionKind"] == "command"
    assert "started:" in first[0]["output"]

    # 第二条同步完成被同步响应消费，不写 completion（按 command_id 门控）。
    service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1",
        chars="echo second\n", yieldTimeMs=2000,
    ))
    rows = service.registry.completions(0)
    assert len(rows) == 1
    assert "second" not in rows[0]["output"]


def test_terminal_output_filter_strips_ansi_prompt_and_wrapper_echo():
    cleaner = module._TerminalOutputFilter()
    cleaner.reset("read -p \"waiting \" x", "9cfe196f418db9a6")
    chunks = [
        "\x1b]0;user@e2b: ~/workspace/ses",
        "sions/sh_1\x07user@e2b:~/workspace/sessions/sh_1$ { \r\n\r\n",
        "> stty -echo 2>/dev/null || true\r\n\r\n",
        "> read -p \"waiting \" x\r\n\r\n",
        "> }; __cute_rc=$?; printf '\\036__CUTE_CMD_DONE__9cfe196f418db9a6:%s\\036\\n' \"$__cute_rc\"\r\n\r\n",
        "waiting ",
    ]

    output = "".join(cleaner.feed(chunk) for chunk in chunks)

    assert output == "waiting "


def test_pty_echoed_wrapper_is_not_exposed(monkeypatch):
    class EchoingPty(_FakePty):
        def send_stdin(self, pid, data):
            text = data.decode("utf-8")
            match = re.search(r"__CUTE_CMD_DONE__([0-9a-f]+):%s", text)
            self.handle.feed(
                "\x1b]0;user@e2b: ~/workspace/sessions/sh_test\x07"
                "user@e2b:~/workspace/sessions/sh_test$ "
                + text.replace("\n", "\r\n")
                + "\r\n"
            )
            command = ""
            if "{ \n" in text and "\n};" in text:
                body = text.split("{ \n", 1)[1].split("\n};", 1)[0]
                lines = body.splitlines()
                if lines and lines[0].strip().startswith("stty -echo"):
                    lines = lines[1:]
                command = "\n".join(lines).strip()
            output = command[5:] + "\n" if command.startswith("echo ") else ""
            if match:
                output += f"\x1e__CUTE_CMD_DONE__{match.group(1)}:0\x1e\n"
            self.handle.feed(output)

    pty = EchoingPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)

    started = service.start(_request(command="echo hi", tty=True, yieldTimeMs=2000))

    assert started.output.strip() == "hi"
    assert "user@e2b" not in started.output
    assert "__cute_rc" not in started.output
    assert "__CUTE_CMD_DONE__" not in started.output
    assert "]0;" not in started.output


def test_pty_input_echo_is_suppressed_after_startup(monkeypatch):
    class InteractivePty(_FakePty):
        def __init__(self):
            super().__init__()
            self._nonce = ""

        def _prompt(self):
            self.handle.feed(
                "\x1b]0;user@e2b: ~/workspace/sessions/sh_test\x07"
                "user@e2b:~/workspace/sessions/sh_test$ "
            )

        def send_stdin(self, pid, data):
            text = data.decode("utf-8")
            match = re.search(r"__CUTE_CMD_DONE__([0-9a-f]+):%s", text)
            if match:
                self._nonce = match.group(1)
                self._prompt()
                self.handle.feed(text.replace("\n", "\r\n") + "\r\n")
                if "read -p" in text:
                    self.handle.feed("waiting ")
                else:
                    self.handle.feed(
                        f"\x1e__CUTE_CMD_DONE__{self._nonce}:0\x1e\n"
                    )
                return
            self.handle.feed("WRITE_STDIN_OK\n")
            self.handle.feed(f"\x1e__CUTE_CMD_DONE__{self._nonce}:0\x1e\n")

    pty = InteractivePty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)

    started = service.start(_request(
        command="read -p \"waiting \" x; echo WRITE_STDIN_OK",
        tty=True,
        yieldTimeMs=250,
    ))
    assert started.status == "running_command"
    assert started.output == "waiting "

    finished = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test",
        scopeId="scope-1",
        chars="hello\n",
        yieldTimeMs=2000,
    ))
    assert finished.status == "idle"
    assert finished.output.strip() == "WRITE_STDIN_OK"
    assert "hello" not in finished.output
    assert "user@e2b" not in finished.output


def test_pty_failure_keeps_shell_alive(monkeypatch):
    pty = _FakePty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(command="false", tty=True, yieldTimeMs=2000))

    assert started.status == "idle"
    assert started.command_exit_code == 1


def test_terminate_is_idempotent(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle([], block=True))
    started = service.start(_request(command="sleep 10", yieldTimeMs=250))
    body = ShellTerminateRequest(ownerKey="visitor:test", scopeId="scope-1")

    first = service.terminate(started.session_id, body)
    second = service.terminate(started.session_id, body)
    assert first.status == "terminated"
    assert second.status == "terminated"
    rows = service.registry.completions(0)
    assert len(rows) == 1
    assert rows[0]["status"] == "terminated"
    assert rows[0]["background"] is True


def test_terminated_foreground_pty_session_does_not_write_completion(monkeypatch):
    pty = _FakePty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(command="echo hi", tty=True, yieldTimeMs=2000))

    service.terminate(started.session_id, ShellTerminateRequest(
        ownerKey="visitor:test", scopeId="scope-1",
    ))

    assert service.registry.completions(0) == []


def test_stale_command_id_is_rejected(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"], block=True))
    started = service.start(_request(command="sleep 10", yieldTimeMs=250))

    with pytest.raises(module.ShellSessionError) as error:
        service.input(started.session_id, ShellInputRequest(
            ownerKey="visitor:test",
            scopeId="scope-1",
            commandId="cmd_stale",
            chars="",
            yieldTimeMs=250,
        ))
    assert error.value.error_code == "SHELL_COMMAND_NOT_FOUND"


def test_shell_proxy_read_timeout_covers_sandbox_cold_start():
    assert shell_proxy._TIMEOUT.connect == 60.0
    # bootstrap 两次 attempt 40+30(等旧 worker 清理)+40=110s + yield
    # 上限 30s + settle 短等 2s = 142s；proxy read 160s 覆盖且留余量，
    # Java start 超时 yield+120s（最大 150s）同样晚于 Python 结构化
    # 错误。不再假活 11 分钟。
    assert module._START_BOOTSTRAP_DEADLINE_SEC == 40.0
    assert module._BOOTSTRAP_CLEANUP_WAIT_SEC == 30.0
    assert module._BOOTSTRAP_MAX_ATTEMPTS == 2
    worst_python = (
        module._START_BOOTSTRAP_DEADLINE_SEC * module._BOOTSTRAP_MAX_ATTEMPTS
        + module._BOOTSTRAP_CLEANUP_WAIT_SEC
        + 30.0
        + module._SETTLE_SYNC_WAIT_SEC
    )
    assert worst_python < shell_proxy._TIMEOUT.read == 160.0
    assert shell_proxy._TIMEOUT.write == 60.0
    assert shell_proxy._TIMEOUT.pool == 60.0


def test_shell_routes_offload_blocking_session_calls(monkeypatch):
    import asyncio

    called = []

    class _BlockingService:
        def start(self, body):
            called.append("start")
            return type("Response", (), {"model_dump": lambda self, **kwargs: {"ok": True}})()

    monkeypatch.setattr(shell_routes, "get_shell_session_service", lambda: _BlockingService())
    body = _request(command="echo hi", yieldTimeMs=250)
    result = asyncio.run(shell_routes.start_session(body))

    assert called == ["start"]
    assert result == {"ok": True}


def test_pipe_output_does_not_end_observation_window_early(monkeypatch):
    handle = _FakePipeHandle(["started\n"], block=True)
    service = _service(monkeypatch, handle)
    started_at = time.monotonic()

    started = service.start(_request(command="sleep 10", yieldTimeMs=300))
    elapsed = time.monotonic() - started_at

    assert started.status == "running_command"
    assert "started" in started.output
    assert started.session_id
    assert elapsed >= 0.2
    handle.kill()


def test_pty_output_before_sentinel_is_not_treated_as_finished(monkeypatch):
    class DelayedSentinelPty(_FakePty):
        def send_stdin(self, pid, data):
            text = data.decode("utf-8")
            match = re.search(r"__CUTE_CMD_DONE__([0-9a-f]+):%s", text)
            self.handle.feed("partial\n")
            if not match:
                return
            nonce = match.group(1)

            def finish():
                time.sleep(0.45)
                self.handle.feed(
                    f"\x1e__CUTE_CMD_DONE__{nonce}:0\x1e\n"
                )

            threading.Thread(target=finish, daemon=True).start()

    pty = DelayedSentinelPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)

    started = service.start(_request(command="sleep 1", tty=True, yieldTimeMs=250))

    assert started.status == "running_command"
    assert "partial" in started.output

    finished = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test",
        scopeId="scope-1",
        chars="",
        yieldTimeMs=1500,
    ))
    assert finished.status == "idle"
    assert finished.command_exit_code == 0


def test_output_truncation_advances_cursor_only_for_returned_bytes(monkeypatch):
    payload = "x" * 5000
    service = _service(monkeypatch, _FakePipeHandle([payload], exit_code=0))

    first = service.start(_request(
        command="emit-large",
        yieldTimeMs=1000,
        maxOutputTokens=256,
    ))

    assert first.status == "exited"
    assert first.truncated is True
    assert first.cursor == len(first.output.encode("utf-8"))
    assert first.cursor < len(payload)

    second = service.input(first.session_id, ShellInputRequest(
        ownerKey="visitor:test",
        scopeId="scope-1",
        chars="",
        yieldTimeMs=250,
        maxOutputTokens=256,
        cursor=first.cursor,
    ))
    assert second.output
    assert second.cursor == first.cursor + len(second.output.encode("utf-8"))


def test_pipe_session_recovers_across_process_restart(tmp_path, monkeypatch):
    class ConnectCommands:
        def __init__(self, first_handle, second_handle):
            self.first_handle = first_handle
            self.second_handle = second_handle
            self.connect_calls = []

        def run(self, *args, **kwargs):
            return self.first_handle

        def connect(self, pid, timeout=0, retain_output=True):
            self.connect_calls.append((pid, timeout, retain_output))
            return self.second_handle

    first_handle = _FakePipeHandle(["started\n"], block=True)
    second_handle = _FakePipeHandle(["reconnected\n"], exit_code=0)
    sandbox = _FakeSandbox(first_handle)
    sandbox.commands = ConnectCommands(first_handle, second_handle)
    ledger = ShellSessionLedger(str(tmp_path / "shell.db"))
    monkeypatch.setattr(module, "_SessionWorkspace", _FakeWorkspace)

    service1 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service1.manager = _FakeManager(sandbox)
    started = service1.start(_request(command="sleep 10", yieldTimeMs=250))
    assert started.status == "running_command"

    service2 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service2.manager = _FakeManager(sandbox)
    restored = service2.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test",
        scopeId="scope-1",
        chars="",
        yieldTimeMs=1000,
    ))

    assert restored.status == "exited"
    assert "reconnected" in restored.output
    assert sandbox.commands.connect_calls == [(100, 0, False)]
    rows = _wait_for_completions(service2)
    assert len(rows) == 1
    assert rows[0]["background"] is True
    first_handle.kill()


def test_idle_pty_session_recovers_and_accepts_new_command(tmp_path, monkeypatch):
    pty = _FakePty()
    sandbox = _FakeSandbox(_FakePipeHandle([]), pty)
    ledger = ShellSessionLedger(str(tmp_path / "shell.db"))
    monkeypatch.setattr(module, "_SessionWorkspace", _FakeWorkspace)

    service1 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service1.manager = _FakeManager(sandbox)
    started = service1.start(_request(command="echo hi", tty=True, yieldTimeMs=2000))
    assert started.status == "idle"

    service2 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service2.manager = _FakeManager(sandbox)
    second = service2.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test",
        scopeId="scope-1",
        chars="echo next\n",
        yieldTimeMs=2000,
    ))

    assert second.status == "idle"
    assert "next" in second.output
    assert pty.connect_calls == [(200, 0)]


def test_restore_failure_marks_session_lost(tmp_path, monkeypatch):
    class FailingConnectCommands:
        def __init__(self, handle):
            self.handle = handle

        def run(self, *args, **kwargs):
            return self.handle

        def connect(self, *args, **kwargs):
            raise RuntimeError("process is gone")

    first_handle = _FakePipeHandle(["started\n"], block=True)
    sandbox = _FakeSandbox(first_handle)
    sandbox.commands = FailingConnectCommands(first_handle)
    ledger = ShellSessionLedger(str(tmp_path / "shell.db"))
    monkeypatch.setattr(module, "_SessionWorkspace", _FakeWorkspace)

    service1 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service1.manager = _FakeManager(sandbox)
    started = service1.start(_request(command="sleep 10", yieldTimeMs=250))

    service2 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service2.manager = _FakeManager(sandbox)
    with pytest.raises(module.ShellSessionError) as error:
        service2.describe(started.session_id, "visitor:test", "scope-1")

    assert error.value.error_code == "SHELL_SESSION_LOST"
    assert ledger.get(started.session_id).status == "lost"
    first_handle.kill()


def test_persisted_session_owner_mismatch_is_rejected(tmp_path, monkeypatch):
    ledger = ShellSessionLedger(str(tmp_path / "shell.db"))
    sandbox = _FakeSandbox(_FakePipeHandle(["started\n"], block=True))
    monkeypatch.setattr(module, "_SessionWorkspace", _FakeWorkspace)
    service1 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service1.manager = _FakeManager(sandbox)
    started = service1.start(_request(command="sleep 10", yieldTimeMs=250))

    service2 = module.ShellSessionService(module.ShellSessionRegistry(ledger))
    service2.manager = _FakeManager(sandbox)
    with pytest.raises(module.ShellSessionError) as error:
        service2.describe(started.session_id, "visitor:other", "scope-1")

    assert error.value.error_code == "SHELL_SESSION_NOT_OWNED"
    sandbox.commands.handle.kill()


def test_start_bootstrap_deadline_returns_structured_timeout(monkeypatch):
    # 旧 worker 还卡在 acquire（owner 锁未释放）时不许重试双跑：
    # 清理等待超时后返回带阶段名的结构化 504，acquire 只调一次。
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    entered = threading.Event()
    release_acquire = threading.Event()
    acquire_calls = []

    class _BlockingManager(_FakeManager):
        def acquire(self, owner_key, timeout_sec=120, ensure_desktop=False, **kwargs):
            acquire_calls.append(owner_key)
            entered.set()
            release_acquire.wait(5)
            return _FakeLease(self.sandbox)

    service.manager = _BlockingManager(service.manager.sandbox)
    monkeypatch.setattr(module, "_START_BOOTSTRAP_DEADLINE_SEC", 0.2)
    monkeypatch.setattr(module, "_BOOTSTRAP_CLEANUP_WAIT_SEC", 0.3)
    started_at = time.monotonic()
    with pytest.raises(module.ShellSessionError) as error:
        service.start(_request())
    elapsed = time.monotonic() - started_at
    assert error.value.error_code == "SHELL_START_TIMEOUT"
    assert error.value.status_code == 504
    assert error.value.stage == "acquire"
    assert error.value.attempt == 1
    assert "stage=acquire" in str(error.value)
    assert "retry skipped" in str(error.value)
    assert elapsed < 2.0
    assert entered.is_set()
    assert len(acquire_calls) == 1
    # worker 随后在阶段边界自清理并 release lease，不留孤儿会话。
    release_acquire.set()
    deadline = time.monotonic() + 2.0
    while time.monotonic() < deadline and service.manager.released < 1:
        time.sleep(0.01)
    assert service.manager.released >= 1
    assert service.registry.list("visitor:test", "scope-1") == []


def test_start_bootstrap_timeout_retries_once_after_old_worker_releases(monkeypatch):
    # 冷恢复模拟：第一次 acquire 慢过 deadline，旧 worker 在阶段边界
    # 自清理 release 后，同 session_id/client_request_id 重试吃热沙箱成功。
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    events = []

    class _ColdThenHotManager(_FakeManager):
        def acquire(self, owner_key, timeout_sec=120, ensure_desktop=False, **kwargs):
            events.append("acquire")
            if len([e for e in events if e == "acquire"]) == 1:
                time.sleep(0.5)
            return _FakeLease(self.sandbox)

        def release(self, owner_key):
            events.append("release")
            super().release(owner_key)

    service.manager = _ColdThenHotManager(service.manager.sandbox)
    monkeypatch.setattr(module, "_START_BOOTSTRAP_DEADLINE_SEC", 0.2)
    monkeypatch.setattr(module, "_BOOTSTRAP_CLEANUP_WAIT_SEC", 2.0)
    result = service.start(_request(sessionId="sh_cold_retry_1"))

    assert result.session_id == "sh_cold_retry_1"
    assert result.status == "exited"
    assert "hi" in result.output
    # 两次 acquire，且旧 worker 的 release 严格先于第二次 acquire。
    assert events.count("acquire") == 2
    assert events.index("release") < len(events) - 1 - events[::-1].index("acquire")
    existing = service.registry.find_by_client_request(
        "visitor:test", "scope-1", "client-1"
    )
    assert existing is not None
    assert existing.session_id == "sh_cold_retry_1"


def test_start_bootstrap_second_attempt_timeout_reports_stage(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    acquire_calls = []

    class _AlwaysSlowManager(_FakeManager):
        def acquire(self, owner_key, timeout_sec=120, ensure_desktop=False, **kwargs):
            acquire_calls.append(owner_key)
            time.sleep(0.5)
            return _FakeLease(self.sandbox)

    service.manager = _AlwaysSlowManager(service.manager.sandbox)
    monkeypatch.setattr(module, "_START_BOOTSTRAP_DEADLINE_SEC", 0.2)
    monkeypatch.setattr(module, "_BOOTSTRAP_CLEANUP_WAIT_SEC", 2.0)
    started_at = time.monotonic()
    with pytest.raises(module.ShellSessionError) as error:
        service.start(_request())
    elapsed = time.monotonic() - started_at
    assert error.value.error_code == "SHELL_START_TIMEOUT"
    assert error.value.stage == "acquire"
    assert error.value.attempt == 2
    assert "attempt=2/2" in str(error.value)
    assert len(acquire_calls) == 2
    assert elapsed < 2.0
    # 第二个 worker 随后自清理，两个 lease 都 release，不留孤儿。
    deadline = time.monotonic() + 2.0
    while time.monotonic() < deadline and service.manager.released < 2:
        time.sleep(0.01)
    assert service.manager.released >= 2
    assert service.registry.list("visitor:test", "scope-1") == []


def test_start_bootstrap_sync_stage_timeout_is_named(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    release_sync = threading.Event()

    class _BlockingWorkspace(_FakeWorkspace):
        def __init__(self, *args, **kwargs):
            release_sync.wait(5)
            super().__init__(*args, **kwargs)

    monkeypatch.setattr(module, "_SessionWorkspace", _BlockingWorkspace)
    monkeypatch.setattr(module, "_START_BOOTSTRAP_DEADLINE_SEC", 0.2)
    monkeypatch.setattr(module, "_BOOTSTRAP_CLEANUP_WAIT_SEC", 0.3)
    with pytest.raises(module.ShellSessionError) as error:
        service.start(_request())
    assert error.value.error_code == "SHELL_START_TIMEOUT"
    assert error.value.stage == "sync"
    assert "stage=sync" in str(error.value)
    assert "acquire=" in str(error.value)
    release_sync.set()
    deadline = time.monotonic() + 2.0
    while time.monotonic() < deadline and service.manager.released < 1:
        time.sleep(0.01)
    assert service.manager.released >= 1


def test_bootstrap_stage_timing_is_logged(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    lines = []
    handler_id = module.logger.add(
        lambda message: lines.append(str(message)), level="INFO"
    )
    try:
        result = service.start(_request())
    finally:
        module.logger.remove(handler_id)
    assert result.status == "exited"
    joined = "\n".join(lines)
    for stage in ("settle", "acquire", "sync", "start"):
        assert "bootstrap stage done" in joined
        assert f"stage={stage}" in joined
    assert "bootstrap done" in joined
    assert "elapsed_ms=" in joined


def test_shell_routes_error_carries_bootstrap_stage():
    import json

    exc = module.ShellSessionError(
        "shell session bootstrap timed out after 40s at stage=sync",
        error_code="SHELL_START_TIMEOUT",
        status_code=504,
        stage="sync",
        attempt=2,
    )
    response = shell_routes._error(exc)
    body = json.loads(response.body.decode("utf-8"))
    assert response.status_code == 504
    assert body["errorCode"] == "SHELL_START_TIMEOUT"
    assert body["stage"] == "sync"
    assert body["attempt"] == 2


def test_start_uses_caller_provided_session_id(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    result = service.start(_request(sessionId="sh_caller_provided_1"))
    assert result.session_id == "sh_caller_provided_1"


def test_terminate_before_start_tombstones_session(monkeypatch):
    service = _service(monkeypatch, _FakePipeHandle(["hi\n"]))
    stopped = service.terminate("sh_not_created_yet", ShellTerminateRequest(
        ownerKey="visitor:test", scopeId="scope-1", reason="user_stop_abort",
    ))
    assert stopped.status == "terminated"
    with pytest.raises(module.ShellSessionError) as error:
        service.start(_request(sessionId="sh_not_created_yet"))
    assert error.value.error_code == "SHELL_SESSION_TERMINATED"
    # 普通 TaskStop 的 not-found 语义不变。
    with pytest.raises(module.ShellSessionError) as error:
        service.terminate("sh_unknown_task_stop", ShellTerminateRequest(
            ownerKey="visitor:test", scopeId="scope-1", reason="task_stop",
        ))
    assert error.value.error_code == "SHELL_SESSION_NOT_FOUND"


def test_tty_short_first_then_long_second_writes_completion(monkeypatch):
    pty = _SlowPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(command="echo first", tty=True, yieldTimeMs=2000))
    assert started.status == "idle"
    assert service.registry.completions(0) == []

    second = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1",
        chars="sleep 1\n", yieldTimeMs=250,
    ))
    assert second.status == "running_command"
    assert second.command_id != started.command_id
    rows = _wait_for_completions(service)
    assert len(rows) == 1
    assert rows[0]["commandId"] == second.command_id
    assert rows[0]["completionKind"] == "command"
    assert rows[0]["background"] is True


def test_tty_two_background_commands_each_write_completion(monkeypatch):
    pty = _SlowPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    started = service.start(_request(command="sleep 1", tty=True, yieldTimeMs=250))
    first = _wait_for_completions(service, expected=1)
    assert first[0]["commandId"] == started.command_id

    second = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1",
        chars="sleep 2\n", yieldTimeMs=250,
    ))
    assert second.status == "running_command"
    rows = _wait_for_completions(service, expected=2)
    assert len(rows) == 2
    assert rows[1]["commandId"] == second.command_id
    assert rows[1]["commandId"] != rows[0]["commandId"]


def test_completion_arrives_before_blocked_settle(monkeypatch):
    settle_entered = threading.Event()
    settle_release = threading.Event()

    class _BlockingSettleWorkspace(_FakeWorkspace):
        def settle_command(self):
            settle_entered.set()
            settle_release.wait(5)
            return None

    pty = _SlowPty()
    service = _service(monkeypatch, _FakePipeHandle([]), pty=pty)
    monkeypatch.setattr(module, "_SessionWorkspace", _BlockingSettleWorkspace)
    started = service.start(_request(command="sleep 1", tty=True, yieldTimeMs=250))
    assert started.status == "running_command"
    rows = _wait_for_completions(service, timeout=3.0)
    # settle 还堵着，completion 已先到且标 syncPending。
    assert len(rows) == 1
    assert rows[0]["syncPending"] is True
    assert settle_entered.is_set()
    settle_release.set()
    finished = service.input(started.session_id, ShellInputRequest(
        ownerKey="visitor:test", scopeId="scope-1", chars="", yieldTimeMs=2000,
    ))
    assert finished.status == "idle"
    assert finished.sync_pending is False


def test_final_completion_arrives_before_blocked_settle(monkeypatch):
    settle_release = threading.Event()

    class _BlockingFinalWorkspace(_FakeWorkspace):
        def settle_final(self):
            settle_release.wait(5)
            return None

    handle = _FakePipeHandle(["started\n"], block=True)
    service = _service(monkeypatch, handle)
    monkeypatch.setattr(module, "_SessionWorkspace", _BlockingFinalWorkspace)
    started = service.start(_request(command="sleep 10", yieldTimeMs=250))
    handle.send_stdin("continue\n")
    rows = _wait_for_completions(service, timeout=3.0)
    assert len(rows) == 1
    assert rows[0]["status"] == "exited"
    assert rows[0]["syncPending"] is True
    # completion_written 已按当前命令持久化，重启恢复不会重写。
    record = service.registry.record(started.session_id)
    assert record.completion_written is True
    assert record.background is True
    settle_release.set()
