# -*- coding: utf-8 -*-
"""Shell 进程树核对与保守清理测试。"""

from __future__ import annotations

import json
from types import SimpleNamespace

from cute_tool.tool.shell_process_cleanup import (
    ENV_OWNER_KEY,
    ENV_SCOPE_ID,
    ENV_SESSION_ID,
    ENV_STARTED_AT,
    RemoteProcessInfo,
    classify_session_processes,
    cleanup_confirmed_processes,
    deepest_first,
    inspect_remote_processes,
    reconcile_orphan_sessions,
)


def _record(
    *,
    session_id="sh_session",
    owner_key="visitor:test",
    scope_id="scope-1",
    remote_pid=100,
    remote_root="/workspace/session",
):
    return SimpleNamespace(
        session_id=session_id,
        owner_key=owner_key,
        scope_id=scope_id,
        remote_pid=remote_pid,
        remote_root=remote_root,
    )


def _env(
    *,
    session_id="sh_session",
    owner_key="visitor:test",
    scope_id="scope-1",
    started_at="1.0",
):
    return {
        ENV_SESSION_ID: session_id,
        ENV_OWNER_KEY: owner_key,
        ENV_SCOPE_ID: scope_id,
        ENV_STARTED_AT: started_at,
    }


def _proc(
    pid,
    ppid=1,
    *,
    pgid=None,
    sid=None,
    starttime="100",
    cmd="bash",
    cwd="/workspace/session",
    envs=None,
):
    return RemoteProcessInfo(
        pid=pid,
        ppid=ppid,
        pgid=pgid if pgid is not None else pid,
        sid=sid if sid is not None else pid,
        starttime=starttime,
        cmd=cmd,
        cwd=cwd,
        envs=dict(envs) if envs is not None else _env(),
    )


def test_classify_requires_marker_owner_scope_cwd_and_tree():
    processes = [
        _proc(100),
        _proc(101, 100, cwd="/workspace/session/sub", cmd="python"),
        _proc(102, 100, envs={}, cmd="node"),
        _proc(103, 1, cmd="other-session"),
        _proc(
            104,
            100,
            envs=_env(owner_key="visitor:other"),
            cmd="wrong-owner",
        ),
        _proc(
            105,
            100,
            envs=_env(scope_id="scope-other"),
            cmd="wrong-scope",
        ),
        _proc(106, 100, cwd="/tmp/elsewhere", cmd="outside-cwd"),
        _proc(107, 1, cmd="unrelated", cwd="/tmp/elsewhere", envs={}),
    ]

    confirmed, unconfirmed = classify_session_processes(
        _record(), processes, listed_pids=[100, 101, 102, 104]
    )

    assert [item["pid"] for item in confirmed] == [100, 101]
    by_pid = {item["pid"]: item for item in unconfirmed}
    assert set(by_pid) == {102, 103, 104, 105, 106}
    assert "session_marker_missing_or_conflict" in by_pid[102]["reasons"]
    assert "pid_not_in_session_tree" in by_pid[103]["reasons"]
    assert "owner_marker_mismatch" in by_pid[104]["reasons"]
    assert "scope_marker_mismatch" in by_pid[105]["reasons"]
    assert "cwd_outside_session_workspace" in by_pid[106]["reasons"]
    assert confirmed[0]["listed_by_envd"] is True
    assert confirmed[1]["listed_by_envd"] is True
    assert all(item["pid"] != 107 for item in confirmed + unconfirmed)


def test_classify_marks_pid_reuse_and_orphan_marker_as_unconfirmed():
    processes = [
        _proc(100, envs={}, cmd="reused-pid"),
        _proc(201, 1, cmd="same-marker-outside-tree"),
    ]

    confirmed, unconfirmed = classify_session_processes(
        _record(remote_pid=100), processes
    )

    assert confirmed == []
    by_pid = {item["pid"]: item for item in unconfirmed}
    assert set(by_pid) == {100, 201}
    assert "session_marker_missing_or_conflict" in by_pid[100]["reasons"]
    assert "pid_not_in_session_tree" in by_pid[201]["reasons"]


def test_deepest_first_orders_children_before_parents():
    items = [
        {"pid": 100, "ppid": 1},
        {"pid": 101, "ppid": 100},
        {"pid": 102, "ppid": 101},
        {"pid": 103, "ppid": 100},
    ]

    assert [item["pid"] for item in deepest_first(items)] == [102, 103, 101, 100]


def test_cleanup_confirmed_processes_runs_deepest_first_and_skips_empty():
    calls = []

    def runner(sandbox, targets, **kwargs):
        calls.append((sandbox, targets, kwargs))
        return {"term": [item["pid"] for item in targets], "kill": []}

    sandbox = object()
    confirmed = [
        {"pid": 100, "ppid": 1, "starttime": "10"},
        {"pid": 102, "ppid": 101, "starttime": "30"},
        {"pid": 101, "ppid": 100, "starttime": "20"},
    ]
    cleanup_confirmed_processes(
        sandbox,
        confirmed,
        remote_root="/workspace/session",
        session_id="sh_session",
        owner_key="visitor:test",
        scope_id="scope-1",
        runner=runner,
    )

    assert len(calls) == 1
    assert [item["pid"] for item in calls[0][1]] == [102, 101, 100]
    assert calls[0][1][0]["starttime"] == "30"
    assert calls[0][2]["session_id"] == "sh_session"
    assert (
        cleanup_confirmed_processes(
            sandbox,
            [],
            remote_root="/workspace/session",
            session_id="sh_session",
            owner_key="visitor:test",
            scope_id="scope-1",
            runner=runner,
        )
        == {"term": [], "kill": [], "remaining": [], "skipped": []}
    )
    assert len(calls) == 1


def test_reconcile_cleans_only_confirmed_processes():
    processes = [
        _proc(100),
        _proc(101, 100, envs={}, cmd="unconfirmed-child"),
    ]
    cleaned = []

    def inspector(sandbox):
        return processes, [100, 101]

    def cleaner(sandbox, confirmed, **kwargs):
        cleaned.append((confirmed, kwargs))
        return {"term": [100], "kill": [], "remaining": [], "skipped": []}

    results = reconcile_orphan_sessions(
        object(),
        [_record()],
        inspector=inspector,
        cleaner=cleaner,
    )

    assert len(cleaned) == 1
    assert [item["pid"] for item in cleaned[0][0]] == [100]
    assert cleaned[0][1]["session_id"] == "sh_session"
    by_status = {item["status"]: item for item in results}
    assert set(by_status) == {"cleaned", "orphan_unconfirmed"}
    assert [item["pid"] for item in by_status["orphan_unconfirmed"]["evidence"]] == [
        101
    ]


def test_reconcile_does_not_clean_when_nothing_is_confirmed():
    cleaned = []
    results = reconcile_orphan_sessions(
        object(),
        [_record()],
        inspector=lambda sandbox: ([_proc(100, envs={})], [100]),
        cleaner=lambda *args, **kwargs: cleaned.append((args, kwargs)),
    )

    assert cleaned == []
    assert results[0]["status"] == "orphan_unconfirmed"
    assert "session_marker_missing_or_conflict" in results[0]["evidence"][0]["reasons"]


def test_inspect_remote_processes_reads_proc_and_commands_list_candidates():
    payload = [
        {
            "pid": 100,
            "ppid": 1,
            "pgid": 100,
            "sid": 100,
            "starttime": "12345",
            "cmd": "bash",
            "cwd": "/workspace/session",
            "envs": _env(),
        }
    ]

    class _Commands:
        def __init__(self):
            self.list_calls = 0

        def list(self, request_timeout=30):
            self.list_calls += 1
            return [SimpleNamespace(pid=100), SimpleNamespace(pid=101)]

        def run(self, command, timeout=30):
            return SimpleNamespace(
                exit_code=0,
                stdout="__CUTE_PROCESSES__" + json.dumps(payload) + "\n",
                stderr="",
                error=None,
            )

    commands = _Commands()
    sandbox = SimpleNamespace(commands=commands)

    processes, listed = inspect_remote_processes(sandbox)

    assert commands.list_calls == 1
    assert listed == [100, 101]
    assert len(processes) == 1
    assert processes[0].pid == 100
    assert processes[0].envs[ENV_SESSION_ID] == "sh_session"
    assert processes[0].starttime == "12345"
