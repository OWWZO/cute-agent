# -*- coding: utf-8 -*-
"""Shell 进程树核对与保守清理。

commands.list() 只用于发现候选；真正清理前必须同时匹配会话环境标记、
owner、scope、工作区 cwd 和进程树关系。无法确认归属的进程不自动终止。
"""

from __future__ import annotations

import base64
import json
import shlex
from collections import defaultdict
from dataclasses import dataclass
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

from loguru import logger

from pathlib import Path

from cute_tool.tool.e2b_home_sync import resolve_home_identity
from cute_tool.tool.e2b_home_watcher import remote_home_root
from cute_tool.tool.e2b_session_sync import session_remote_root

ENV_SESSION_ID = "CUTE_SHELL_SESSION_ID"
ENV_OWNER_KEY = "CUTE_OWNER_KEY"
ENV_SCOPE_ID = "CUTE_SCOPE_ID"
ENV_STARTED_AT = "CUTE_SHELL_STARTED_AT"

_PROCESS_MARKER = "__CUTE_PROCESSES__"
_CLEANUP_MARKER = "__CUTE_CLEANUP__"


@dataclass
class RemoteProcessInfo:
    pid: int
    ppid: int
    pgid: int
    sid: int
    starttime: str
    cmd: str
    cwd: str
    envs: Dict[str, str]


def shell_process_env(
    owner_key: str, scope_id: str, session_id: str, started_at: float
) -> Dict[str, str]:
    return {
        ENV_SESSION_ID: session_id,
        ENV_OWNER_KEY: owner_key,
        ENV_SCOPE_ID: scope_id,
        ENV_STARTED_AT: str(started_at),
    }


def _run_remote_python(
    sandbox: Any, script: str, *, timeout: float = 30.0
) -> str:
    commands = getattr(sandbox, "commands", None)
    run = getattr(commands, "run", None) if commands is not None else None
    if not callable(run):
        raise RuntimeError("E2B sandbox does not support commands.run")
    try:
        result = run(f"python -c {shlex.quote(script)}", timeout=timeout)
    except TypeError:
        result = run(f"python -c {shlex.quote(script)}")
    exit_code = getattr(result, "exit_code", 0)
    if exit_code not in (None, 0) or getattr(result, "error", None):
        raise RuntimeError(
            str(getattr(result, "stderr", "") or "remote python failed")
        )
    return str(getattr(result, "stdout", "") or "")


def inspect_remote_processes(
    sandbox: Any, *, timeout: float = 30.0
) -> Tuple[List[RemoteProcessInfo], List[int]]:
    listed_pids: List[int] = []
    commands = getattr(sandbox, "commands", None)
    list_fn = getattr(commands, "list", None) if commands is not None else None
    if callable(list_fn):
        try:
            try:
                listed = list_fn(request_timeout=timeout)
            except TypeError:
                listed = list_fn()
            for item in listed or []:
                pid = int(getattr(item, "pid", 0) or 0)
                if pid > 0:
                    listed_pids.append(pid)
        except Exception as exc:
            logger.debug("[shell_cleanup] commands.list failed: {}", exc)

    script = f"""
import json
import os
from pathlib import Path

wanted = {{
    {ENV_SESSION_ID!r},
    {ENV_OWNER_KEY!r},
    {ENV_SCOPE_ID!r},
    {ENV_STARTED_AT!r},
}}
result = []
for entry in os.listdir('/proc'):
    if not entry.isdigit():
        continue
    pid = int(entry)
    try:
        stat = (Path('/proc') / entry / 'stat').read_text(errors='replace')
        right = stat.rfind(')')
        fields = stat[right + 2:].split()
        ppid = int(fields[1])
        pgid = int(fields[2])
        sid = int(fields[3])
        starttime = fields[19]
        raw_cmd = (Path('/proc') / entry / 'cmdline').read_bytes()
        cmd = raw_cmd.replace(b'\\x00', b' ').decode('utf-8', 'replace').strip()
        try:
            cwd = os.readlink(f'/proc/{{entry}}/cwd')
        except OSError:
            cwd = ''
        envs = {{}}
        try:
            raw_env = (Path('/proc') / entry / 'environ').read_bytes()
            for pair in raw_env.split(b'\\x00'):
                if b'=' not in pair:
                    continue
                key, value = pair.split(b'=', 1)
                key_text = key.decode('utf-8', 'replace')
                if key_text in wanted:
                    envs[key_text] = value.decode('utf-8', 'replace')
        except OSError:
            pass
        result.append({{
            'pid': pid,
            'ppid': ppid,
            'pgid': pgid,
            'sid': sid,
            'starttime': starttime,
            'cmd': cmd,
            'cwd': cwd,
            'envs': envs,
        }})
    except Exception:
        continue
print({_PROCESS_MARKER!r} + json.dumps(result, ensure_ascii=True))
"""
    try:
        stdout = _run_remote_python(sandbox, script, timeout=timeout)
    except Exception as exc:
        logger.warning("[shell_cleanup] inspect processes failed: {}", exc)
        return [], listed_pids
    for line in reversed(stdout.splitlines()):
        if _PROCESS_MARKER not in line:
            continue
        try:
            raw = json.loads(line.split(_PROCESS_MARKER, 1)[1].strip() or "[]")
        except Exception:
            raw = []
        processes = [
            RemoteProcessInfo(
                pid=int(item.get("pid") or 0),
                ppid=int(item.get("ppid") or 0),
                pgid=int(item.get("pgid") or 0),
                sid=int(item.get("sid") or 0),
                starttime=str(item.get("starttime") or ""),
                cmd=str(item.get("cmd") or ""),
                cwd=str(item.get("cwd") or ""),
                envs={
                    str(key): str(value)
                    for key, value in dict(item.get("envs") or {}).items()
                },
            )
            for item in raw
            if int(item.get("pid") or 0) > 0
        ]
        return processes, listed_pids
    return [], listed_pids


def _path_within(cwd: str, root: str) -> bool:
    if not cwd or not root:
        return False
    normalized_cwd = cwd.rstrip("/") or "/"
    normalized_root = root.rstrip("/") or "/"
    return normalized_cwd == normalized_root or normalized_cwd.startswith(
        normalized_root + "/"
    )


def _descendants(root_pid: int, processes: Sequence[RemoteProcessInfo]) -> set[int]:
    if root_pid <= 0:
        return set()
    children: Dict[int, List[int]] = defaultdict(list)
    for process in processes:
        children[process.ppid].append(process.pid)
    found: set[int] = set()
    stack = list(children.get(root_pid, []))
    while stack:
        pid = stack.pop()
        if pid in found:
            continue
        found.add(pid)
        stack.extend(children.get(pid, []))
    return found



def record_remote_root(record: Any) -> str:
    """记录的远端根：能解析 Home 身份时恒用 ``<workdir>/home``。

    覆盖切换前落账的旧会话根（sessions/<id>）；身份不一致不猜、
    回退记录原值；visitor/无 Home 身份用记录值或会话根。
    """
    workspace_root = str(getattr(record, "workspace_root", "") or "")
    owner_key = str(getattr(record, "owner_key", "") or "")
    if workspace_root:
        try:
            identity = resolve_home_identity(Path(workspace_root), owner_key)
        except ValueError:
            identity = None
        if identity is not None:
            return remote_home_root()
    remote_root = str(getattr(record, "remote_root", "") or "")
    if remote_root:
        return remote_root
    session_id = str(getattr(record, "session_id", "") or "")
    if session_id:
        try:
            return session_remote_root(session_id)
        except Exception:
            return ""
    return ""


def classify_session_processes(
    record: Any,
    processes: Sequence[RemoteProcessInfo],
    listed_pids: Sequence[int] = (),
) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]]]:
    session_id = str(getattr(record, "session_id", "") or "")
    owner_key = str(getattr(record, "owner_key", "") or "")
    scope_id = str(getattr(record, "scope_id", "") or "")
    root_pid = int(getattr(record, "remote_pid", 0) or 0)
    remote_root = record_remote_root(record)
    descendants = _descendants(root_pid, processes)
    listed = {int(pid) for pid in listed_pids if int(pid) > 0}
    confirmed: List[Dict[str, Any]] = []
    unconfirmed: List[Dict[str, Any]] = []
    for process in processes:
        marker = process.envs.get(ENV_SESSION_ID, "")
        relevant = (
            process.pid == root_pid
            or process.pid in descendants
            or marker == session_id
        )
        if not relevant:
            continue
        reasons: List[str] = []
        if marker != session_id:
            reasons.append("session_marker_missing_or_conflict")
        if process.envs.get(ENV_OWNER_KEY) != owner_key:
            reasons.append("owner_marker_mismatch")
        if process.envs.get(ENV_SCOPE_ID) != scope_id:
            reasons.append("scope_marker_mismatch")
        if not _path_within(process.cwd, remote_root):
            reasons.append("cwd_outside_session_workspace")
        if process.pid != root_pid and process.pid not in descendants:
            reasons.append("pid_not_in_session_tree")
        evidence = {
            "pid": process.pid,
            "ppid": process.ppid,
            "pgid": process.pgid,
            "sid": process.sid,
            "starttime": process.starttime,
            "cmd": process.cmd,
            "cwd": process.cwd,
            "envs": dict(process.envs),
            "listed_by_envd": process.pid in listed,
        }
        if reasons:
            evidence["reasons"] = reasons
            unconfirmed.append(evidence)
        else:
            confirmed.append(evidence)
    return confirmed, unconfirmed


def deepest_first(items: Sequence[Dict[str, Any]]) -> List[Dict[str, Any]]:
    by_pid = {int(item.get("pid") or 0): item for item in items}

    def depth(pid: int) -> int:
        seen: set[int] = set()
        current = pid
        value = 0
        while current in by_pid and current not in seen:
            seen.add(current)
            parent = int(by_pid[current].get("ppid") or 0)
            if parent <= 0 or parent not in by_pid or parent == current:
                break
            value += 1
            current = parent
        return value

    return sorted(
        items,
        key=lambda item: (-depth(int(item.get("pid") or 0)), -int(item.get("pid") or 0)),
    )


def _run_cleanup_script(
    sandbox: Any,
    targets: Sequence[Dict[str, Any]],
    *,
    remote_root: str,
    session_id: str,
    owner_key: str,
    scope_id: str,
    term_wait_sec: float,
    timeout: float,
) -> Dict[str, Any]:
    encoded = base64.b64encode(
        json.dumps(list(targets), ensure_ascii=True).encode("utf-8")
    ).decode("ascii")
    script = f"""
import base64
import json
import os
import signal
import time
from pathlib import Path

targets = json.loads(base64.b64decode({encoded!r}).decode('utf-8'))
root = {remote_root!r}
session_id = {session_id!r}
owner_key = {owner_key!r}
scope_id = {scope_id!r}
term_wait_sec = {float(term_wait_sec)!r}

def within(cwd, base):
    if not cwd or not base:
        return False
    cwd = cwd.rstrip('/') or '/'
    base = base.rstrip('/') or '/'
    return cwd == base or cwd.startswith(base + '/')

def read_proc(pid):
    entry = str(pid)
    try:
        stat = (Path('/proc') / entry / 'stat').read_text(errors='replace')
        right = stat.rfind(')')
        fields = stat[right + 2:].split()
        starttime = fields[19]
        try:
            cwd = os.readlink(f'/proc/{{entry}}/cwd')
        except OSError:
            cwd = ''
        envs = {{}}
        try:
            raw_env = (Path('/proc') / entry / 'environ').read_bytes()
            for pair in raw_env.split(b'\\x00'):
                if b'=' not in pair:
                    continue
                key, value = pair.split(b'=', 1)
                key_text = key.decode('utf-8', 'replace')
                if key_text in ('CUTE_SHELL_SESSION_ID', 'CUTE_OWNER_KEY', 'CUTE_SCOPE_ID'):
                    envs[key_text] = value.decode('utf-8', 'replace')
        except OSError:
            pass
        return {{'starttime': starttime, 'cwd': cwd, 'envs': envs}}
    except Exception:
        return None

def verified(target):
    info = read_proc(target['pid'])
    if info is None or info['starttime'] != target.get('starttime'):
        return False
    envs = info['envs']
    if envs.get('CUTE_SHELL_SESSION_ID') != session_id:
        return False
    if envs.get('CUTE_OWNER_KEY') != owner_key:
        return False
    if envs.get('CUTE_SCOPE_ID') != scope_id:
        return False
    return within(info['cwd'], root)

term = []
skipped = []
for target in targets:
    if not verified(target):
        skipped.append(target['pid'])
        continue
    try:
        os.kill(target['pid'], signal.SIGTERM)
        term.append(target['pid'])
    except ProcessLookupError:
        pass
    except OSError:
        skipped.append(target['pid'])

deadline = time.time() + max(0.0, term_wait_sec)
remaining = [t for t in targets if t['pid'] in term and verified(t)]
while remaining and time.time() < deadline:
    time.sleep(0.05)
    remaining = [t for t in remaining if verified(t)]

killed = []
for target in targets:
    if target['pid'] not in term or not verified(target):
        continue
    try:
        os.kill(target['pid'], signal.SIGKILL)
        killed.append(target['pid'])
    except ProcessLookupError:
        pass
    except OSError:
        skipped.append(target['pid'])

still_alive = [t['pid'] for t in targets if verified(t)]
print({_CLEANUP_MARKER!r} + json.dumps({{
    'term': term,
    'kill': killed,
    'remaining': still_alive,
    'skipped': skipped,
}}))
"""
    stdout = _run_remote_python(sandbox, script, timeout=timeout)
    for line in reversed(stdout.splitlines()):
        if _CLEANUP_MARKER not in line:
            continue
        return json.loads(line.split(_CLEANUP_MARKER, 1)[1].strip() or "{}")
    raise RuntimeError("remote process cleanup output was missing its marker")


def cleanup_confirmed_processes(
    sandbox: Any,
    confirmed: Sequence[Dict[str, Any]],
    *,
    remote_root: str,
    session_id: str,
    owner_key: str,
    scope_id: str,
    term_wait_sec: float = 1.0,
    timeout: float = 30.0,
    runner: Optional[Callable[..., Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    ordered = deepest_first(confirmed)
    targets = [
        {"pid": int(item["pid"]), "starttime": str(item.get("starttime") or "")}
        for item in ordered
    ]
    if not targets:
        return {"term": [], "kill": [], "remaining": [], "skipped": []}
    execute = runner or _run_cleanup_script
    return execute(
        sandbox,
        targets,
        remote_root=remote_root,
        session_id=session_id,
        owner_key=owner_key,
        scope_id=scope_id,
        term_wait_sec=term_wait_sec,
        timeout=timeout,
    )


def reconcile_orphan_sessions(
    sandbox: Any,
    records: Sequence[Any],
    *,
    inspector: Callable[..., Tuple[List[RemoteProcessInfo], List[int]]] = inspect_remote_processes,
    cleaner: Callable[..., Dict[str, Any]] = cleanup_confirmed_processes,
) -> List[Dict[str, Any]]:
    if not records:
        return []
    processes, listed = inspector(sandbox)
    results: List[Dict[str, Any]] = []
    for record in records:
        confirmed, unconfirmed = classify_session_processes(record, processes, listed)
        session_id = str(getattr(record, "session_id", "") or "")
        if unconfirmed:
            results.append(
                {
                    "session_id": session_id,
                    "status": "orphan_unconfirmed",
                    "evidence": unconfirmed,
                }
            )
        if confirmed:
            cleanup = cleaner(
                sandbox,
                confirmed,
                remote_root=record_remote_root(record),
                session_id=session_id,
                owner_key=str(getattr(record, "owner_key", "") or ""),
                scope_id=str(getattr(record, "scope_id", "") or ""),
            )
            results.append(
                {
                    "session_id": session_id,
                    "status": "cleaned",
                    "cleanup": cleanup,
                }
            )
    return results
