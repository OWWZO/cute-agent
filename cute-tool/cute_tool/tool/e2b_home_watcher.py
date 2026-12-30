# -*- coding: utf-8 -*-
"""沙箱内 Home watcher 与变更 journal（共享根目录迁移阶段 4 步骤 3）。

远端布局固定（计划 5.2/5.3，远端根不再按会话切）：

```text
<workdir>/home/                  远端 Home 根（同步范围见 home/sync_scope）
<workdir>/.cute-home-sync/       状态目录，在同步根之外
    journal.jsonl  append-only 变更日志，一行一条
                   {seq, op, path, size, mtime_ns, hash?}
    cursor         journal 已写到的最大 seq
    lock           单实例锁（内容为 pid）
    overflow       溢出/断档标记（存在即需要对账兜底，见计划 5.4）
    pid            watcher 进程 pid（探活依据之一，见 heartbeat）
    heartbeat      watcher 每秒刷新 mtime；过期即判死（pid 可能
                   已被别的进程复用，只探 pid 存活会误判在跑）
    watcher.py     本模块生成的 watcher 脚本
    ready          基线扫描完成标记（内容为本次启动 token）
    stop           停止哨兵（stop_watcher 写入，watcher 轮询到后退出）
    flush/flush_done  pull 前强制落账握手（flush_journal 写 token，
                   watcher 立即扫描+flush pending 后回写同 token）
    watcher.log    watcher stdout/stderr
```

watcher 实现是轮询 stat diff：递归 ``os.scandir`` 剪枝同步黑名单
（``sync_scope.remote_predicate_source`` 注入，与本地谓词同源），
与上一轮快照比对，去抖窗口内同 path 只保留最新状态，落 journal
前对 upsert 文件算 sha256（超同步上限的文件不算，hash 缺省）。
没有用 inotify：真 E2B 里 inotify 可用性未经探针验证，轮询在
假远端（真文件系统 + 真子进程）与真沙箱行为一致；Home 文件量
大时轮询是 O(N) stat/轮，poll 间隔默认 0.5s，后续真机探针
确认 inotify 后可替换扫描层，journal 协议不变。

启动语义：先建基线快照、不回传历史（基线之前已存在的文件不进
journal）；ready 标记在基线完成后才写，``ensure_watcher`` 等到
ready 才返回，调用方随后启动的命令写入不会被基线吞掉。watcher
死后重启、且 journal 已有历史时写 overflow（停机期间的变更
可能漏检），由上层对账兜底，不假装 journal 完整。

本模块只管 watcher 生命周期与 journal 读取，不切任何调用方；
push/pull 在 ``e2b_home_sync``。
"""
from __future__ import annotations

import json
import time
import uuid
from typing import Any, Optional

from loguru import logger

from cute_tool.home.sync_scope import remote_predicate_source
from cute_tool.tool.e2b_session_sync import (
    e2b_remote_path_ok,
    remove_remote_file,
    run_remote_python,
    write_files,
)
from cute_tool.tool.sandbox_backend_config import get_e2b_workdir

STATE_DIR_NAME = ".cute-home-sync"
HOME_DIR_NAME = "home"
JOURNAL_NAME = "journal.jsonl"
CURSOR_NAME = "cursor"
LOCK_NAME = "lock"
OVERFLOW_NAME = "overflow"
PID_NAME = "pid"
HEARTBEAT_NAME = "heartbeat"

#: upsert 落 journal 时算 hash 的上限，与单文件同步上限一致：
#: 超过的文件本来就不同步，为它读全文件算 hash 是纯浪费。
HASH_MAX_BYTES = 100 * 1024 * 1024
#: 去抖窗口内待落 journal 的 path 上限；超过立即 flush 并写
#: overflow 标记（journal 本身不丢条目，标记只提示上层对账）。
MAX_PENDING_PATHS = 20000

_MARKER = "__CUTE_HOME_WATCHER__"

#: 心跳过期阈值：watcher 每秒刷新，10s 没刷新视为已死/卡死。
#: 沙箱 pause/resume 后 watcher 可能已死而 pid 被 ipykernel 等
#: 进程复用（accept-1230f 实证），只探 pid 存活会误判在跑，
#: flush 每轮等满 10s 且 journal 永不更新、新文件 pull 不回来。
HEARTBEAT_STALE_SEC = 10.0

# 远端脚本共用的 pid 探活：POSIX 用 kill(pid, 0)；Windows 的
# os.kill(pid, 0) 不可靠（可能直接终止进程），走 OpenProcess。
_PID_ALIVE_SOURCE = """
def _pid_alive(pid):
    if not pid or pid <= 0:
        return False
    if os.name == 'nt':
        import ctypes
        kernel32 = ctypes.windll.kernel32
        handle = kernel32.OpenProcess(0x1000, False, int(pid))
        if not handle:
            return False
        try:
            exit_code = ctypes.c_ulong(0)
            ok = kernel32.GetExitCodeProcess(handle, ctypes.byref(exit_code))
            return bool(ok) and exit_code.value == 259
        finally:
            kernel32.CloseHandle(handle)
    try:
        os.kill(int(pid), 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except OSError:
        return False
    return True
"""

# 远端脚本共用的 watcher 在跑判定：pid 存活 + 身份/心跳双检。
# Linux 有 /proc 时 cmdline 必须含 watcher.py（pid 复用直接判死）；
# 心跳文件存在且过期判死；旧版 watcher 无心跳文件时退回 pid/身份
# 判定，不误杀还在跑的旧进程（flush 不通时上层会重启升级）。
_WATCHER_RUNNING_SOURCE = """
def _watcher_running(pid, state):
    if not _pid_alive(pid):
        return False
    try:
        with open('/proc/%d/cmdline' % int(pid), 'rb') as handle:
            cmdline = handle.read().decode('utf-8', 'replace')
        if cmdline and 'watcher.py' not in cmdline:
            return False
    except OSError:
        pass
    try:
        age = time.time() - (state / 'heartbeat').stat().st_mtime
    except OSError:
        return True
    return age <= 10.0
"""

def remote_home_root(workdir: Optional[str] = None) -> str:
    """远端 Home 根：``<workdir>/home``。"""
    base = (workdir or get_e2b_workdir()).rstrip("/")
    return f"{base}/{HOME_DIR_NAME}"


def remote_state_dir(workdir: Optional[str] = None) -> str:
    """watcher 状态目录：``<workdir>/.cute-home-sync``（同步根之外）。"""
    base = (workdir or get_e2b_workdir()).rstrip("/")
    return f"{base}/{STATE_DIR_NAME}"


def watcher_script_source() -> str:
    """生成自包含 watcher 脚本源码（写入远端状态目录后常驻运行）。

    脚本不硬编码任何远端绝对路径，root/state/token/节奏参数全走
    argv；同步谓词由 ``sync_scope`` 同源注入，保证远端黑名单与
    本地 ``is_syncable`` 语义一致。
    """
    return (
        _WATCHER_TEMPLATE.replace(
            "__PREDICATE_SOURCE__", remote_predicate_source()
        )
        .replace("__PID_ALIVE_SOURCE__", _PID_ALIVE_SOURCE)
        .replace("__WATCHER_RUNNING_SOURCE__", _WATCHER_RUNNING_SOURCE)
    )


def _parse_marker(stdout: str) -> dict[str, Any]:
    for line in reversed(stdout.splitlines()):
        if _MARKER in line:
            return json.loads(line.split(_MARKER, 1)[1].strip() or "{}")
    raise RuntimeError("E2B home watcher output was missing its marker")


def _status_script(workdir: str) -> str:
    state = remote_state_dir(workdir)
    home = remote_home_root(workdir)
    return f"""
import json
import os
import time
from pathlib import Path
{_PID_ALIVE_SOURCE}
{_WATCHER_RUNNING_SOURCE}
state = Path({state!r})
home = Path({home!r})
state.mkdir(parents=True, exist_ok=True)
home.mkdir(parents=True, exist_ok=True)
def _read_text(name):
    try:
        return (state / name).read_text(encoding='utf-8').strip()
    except OSError:
        return ''
pid_text = _read_text({PID_NAME!r})
try:
    pid = int(pid_text) if pid_text else 0
except ValueError:
    pid = 0
try:
    cursor = int(_read_text({CURSOR_NAME!r}) or 0)
except ValueError:
    cursor = 0
journal = state / {JOURNAL_NAME!r}
log_tail = ''
try:
    log_tail = (state / 'watcher.log').read_text(
        encoding='utf-8', errors='replace')[-2000:]
except OSError:
    pass
payload = {{
    'running': _watcher_running(pid, state),
    'pid': pid,
    'cursor': cursor,
    'journal_exists': journal.is_file(),
    'journal_size': journal.stat().st_size if journal.is_file() else 0,
    'overflow': (state / {OVERFLOW_NAME!r}).is_file(),
    'ready_token': _read_text('ready'),
    'log_tail': log_tail,
}}
print({_MARKER!r} + json.dumps(payload, ensure_ascii=True))
"""


def watcher_status(
    sandbox: Any, workdir: Optional[str] = None
) -> dict[str, Any]:
    """探活 + 状态快照：running/pid/cursor/overflow/journal 是否存在。"""
    base = (workdir or get_e2b_workdir()).rstrip("/")
    if not e2b_remote_path_ok(base):
        raise ValueError(f"unsafe remote workdir: {base!r}")
    status = _parse_marker(run_remote_python(sandbox, _status_script(base)))
    status["state_dir"] = remote_state_dir(base)
    status["remote_root"] = remote_home_root(base)
    return status


def ensure_watcher(
    sandbox: Any,
    workdir: Optional[str] = None,
    *,
    poll_interval: float = 0.5,
    debounce: float = 0.3,
    timeout: float = 60.0,
) -> dict[str, Any]:
    """确保 watcher 在跑且基线已建；已在跑直接返回其状态。

    返回 status dict 并带 ``already_running``。启动后等 ready
    token 出现才返回：基线扫描期间的写入属于「历史」会被吞，
    调用方必须在 ensure 返回之后才放命令进沙箱。
    """
    base = (workdir or get_e2b_workdir()).rstrip("/")
    status = watcher_status(sandbox, base)
    if status.get("running"):
        status["already_running"] = True
        return status

    state = remote_state_dir(base)
    home = remote_home_root(base)
    write_files(
        sandbox,
        [
            {
                "path": f"{state}/watcher.py",
                "data": watcher_script_source().encode("utf-8"),
            }
        ],
        label="home-watcher-script",
    )
    token = uuid.uuid4().hex
    # journal 已有历史而 watcher 不在跑 = 停机断档，重启后写
    # overflow 让上层对账；首次启动（无 journal/游标为 0）不算。
    gap = bool(status.get("journal_exists")) and (
        int(status.get("cursor") or 0) > 0
        or int(status.get("journal_size") or 0) > 0
    )
    launcher = f"""
import json
import os
import subprocess
import sys
from pathlib import Path
state = Path({state!r})
for name in ('stop', 'ready', 'flush', 'flush_done', {PID_NAME!r}, {LOCK_NAME!r}, {HEARTBEAT_NAME!r}):
    try:
        (state / name).unlink()
    except OSError:
        pass
log = open(state / 'watcher.log', 'ab')
kwargs = {{'stdin': subprocess.DEVNULL, 'stdout': log, 'stderr': log,
           'close_fds': True}}
if os.name == 'nt':
    kwargs['creationflags'] = 0x00000200 | 0x00000008
else:
    kwargs['start_new_session'] = True
proc = subprocess.Popen(
    [sys.executable, {f"{state}/watcher.py"!r},
     {home!r}, {state!r}, {token!r},
     {str(float(poll_interval))!r}, {str(float(debounce))!r},
     {str(int(MAX_PENDING_PATHS))!r}, {str(int(HASH_MAX_BYTES))!r},
     {'1' if gap else '0'!r}],
    **kwargs,
)
print({_MARKER!r} + json.dumps({{'pid': proc.pid}}))
"""
    launched = _parse_marker(run_remote_python(sandbox, launcher, timeout=30))
    deadline = time.monotonic() + max(1.0, float(timeout))
    while time.monotonic() < deadline:
        status = watcher_status(sandbox, base)
        if status.get("running") and status.get("ready_token") == token:
            status["already_running"] = False
            return status
        if not status.get("running") and status.get("ready_token") != token:
            # 进程刚拉起 pidfile 可能还没写，给它一点时间再判死。
            if time.monotonic() > deadline - max(1.0, float(timeout)) + 5.0:
                raise RuntimeError(
                    "home watcher exited during startup: "
                    f"{status.get('log_tail') or 'no log'}"
                )
        time.sleep(0.1)
    raise RuntimeError(
        "home watcher did not become ready in "
        f"{timeout}s (launched pid={launched.get('pid')}): "
        f"{status.get('log_tail') or 'no log'}"
    )


def read_journal(
    sandbox: Any,
    workdir: Optional[str] = None,
    cursor: int = 0,
    *,
    limit: Optional[int] = None,
) -> dict[str, Any]:
    """读 journal 中 ``seq > cursor`` 的增量条目。

    返回 ``{entries, cursor, overflow, exists, malformed}``：
    ``cursor`` 是本次返回条目的最大 seq（无新条目时为入参
    cursor 与 journal 最大 seq 的较大者，调用方推进水位线用）；
    ``exists=False`` 表示状态目录里根本没有 journal（watcher
    从未跑过），与「跑过但无变更」区分，pull 据此报警而不是
    假装无变更。坏行跳过并计数，不让一行损坏堵死整个增量。
    """
    base = (workdir or get_e2b_workdir()).rstrip("/")
    if not e2b_remote_path_ok(base):
        raise ValueError(f"unsafe remote workdir: {base!r}")
    state = remote_state_dir(base)
    script = f"""
import json
from pathlib import Path
state = Path({state!r})
journal = state / {JOURNAL_NAME!r}
cursor = {int(cursor)!r}
limit = {int(limit) if limit else 0!r}
entries = []
max_seq = cursor
malformed = 0
exists = journal.is_file()
if exists:
    with open(journal, 'r', encoding='utf-8', errors='replace') as handle:
        for line in handle:
            line = line.strip()
            if not line:
                continue
            try:
                entry = json.loads(line)
                seq = int(entry['seq'])
            except (ValueError, KeyError, TypeError):
                malformed += 1
                continue
            if seq > max_seq:
                max_seq = seq
            if seq > cursor and (not limit or len(entries) < limit):
                entries.append(entry)
entries.sort(key=lambda item: int(item['seq']))
returned_cursor = int(entries[-1]['seq']) if entries else max_seq
payload = {{
    'entries': entries,
    'cursor': returned_cursor,
    'max_seq': max_seq,
    'overflow': (state / {OVERFLOW_NAME!r}).is_file(),
    'exists': exists,
    'malformed': malformed,
}}
print({_MARKER!r} + json.dumps(payload, ensure_ascii=True))
"""
    return _parse_marker(run_remote_python(sandbox, script, timeout=60))


def flush_journal(
    sandbox: Any,
    workdir: Optional[str] = None,
    *,
    timeout: float = 10.0,
) -> dict[str, Any]:
    """命令执行后 pull 前强制 watcher 落账，消除去抖竞态。

    watcher 是轮询+去抖：命令刚写完文件就 pull，journal 可能
    还没落条目，变更会漏到下一轮（甚至被下轮 push 覆盖）。
    这里写 flush token 并等 watcher 回写 flush_done；watcher
    不在跑 / 旧版脚本不支持 flush 时立即返回（supported=False），
    调用方按 journal 现状 pull，缺失/overflow 由对账兜底。
    """
    base = (workdir or get_e2b_workdir()).rstrip("/")
    if not e2b_remote_path_ok(base):
        raise ValueError(f"unsafe remote workdir: {base!r}")
    state = remote_state_dir(base)
    token = uuid.uuid4().hex
    script = f"""
import json
import os
import time
from pathlib import Path
{_PID_ALIVE_SOURCE}
{_WATCHER_RUNNING_SOURCE}
state = Path({state!r})
def _read(name):
    try:
        return (state / name).read_text(encoding='utf-8').strip()
    except OSError:
        return ''
try:
    pid = int(_read({PID_NAME!r}) or 0)
except ValueError:
    pid = 0
script_text = _read('watcher.py')
supported = 'flush_done' in script_text
running = _watcher_running(pid, state)
flushed = False
if running and supported:
    (state / 'flush').write_text({token!r}, encoding='utf-8')
    deadline = time.monotonic() + {float(timeout)!r}
    while time.monotonic() < deadline:
        if _read('flush_done') == {token!r}:
            flushed = True
            break
        time.sleep(0.05)
print({_MARKER!r} + json.dumps(
    {{'running': running, 'supported': supported, 'flushed': flushed,
      'journal_exists': (state / {JOURNAL_NAME!r}).is_file(),
      'pid_exists': (state / {PID_NAME!r}).is_file()}},
    ensure_ascii=True))
"""
    return _parse_marker(run_remote_python(sandbox, script, timeout=int(timeout) + 30))


def journal_state(
    sandbox: Any, workdir: Optional[str] = None
) -> dict[str, Any]:
    """便宜探 journal 状态：exists/overflow/cursor，不读 journal 全文。

    push 前探 overflow 用：标记存在说明远端变更可能漏检，
    先对账再推，避免覆盖漏检的远端修改。
    """
    base = (workdir or get_e2b_workdir()).rstrip("/")
    if not e2b_remote_path_ok(base):
        raise ValueError(f"unsafe remote workdir: {base!r}")
    state = remote_state_dir(base)
    script = f"""
import json
from pathlib import Path
state = Path({state!r})
try:
    cursor = int((state / {CURSOR_NAME!r}).read_text(
        encoding='utf-8').strip() or 0)
except (OSError, ValueError):
    cursor = 0
payload = {{
    'exists': (state / {JOURNAL_NAME!r}).is_file(),
    'overflow': (state / {OVERFLOW_NAME!r}).is_file(),
    'cursor': cursor,
}}
print({_MARKER!r} + json.dumps(payload, ensure_ascii=True))
"""
    return _parse_marker(run_remote_python(sandbox, script, timeout=30))


def clear_overflow(sandbox: Any, workdir: Optional[str] = None) -> None:
    """清 overflow 标记（对账/基线重建完成后由上层调用）。"""
    base = (workdir or get_e2b_workdir()).rstrip("/")
    try:
        remove_remote_file(sandbox, f"{remote_state_dir(base)}/{OVERFLOW_NAME}")
    except Exception as exc:  # 标记不存在或远端瞬时失败都不该堵主流程
        logger.warning("[home_watcher] clear overflow failed: {}", exc)


def stop_watcher(
    sandbox: Any,
    workdir: Optional[str] = None,
    *,
    timeout: float = 10.0,
) -> bool:
    """停 watcher：先写 stop 哨兵等它 flush 后自退，超时再杀 pid。

    返回 True 表示确认不在跑（本来没跑也算 True）。
    """
    base = (workdir or get_e2b_workdir()).rstrip("/")
    status = watcher_status(sandbox, base)
    if not status.get("running"):
        return True
    write_files(
        sandbox,
        [{"path": f"{remote_state_dir(base)}/stop", "data": b"stop\n"}],
        label="home-watcher-stop",
    )
    deadline = time.monotonic() + max(0.5, float(timeout))
    while time.monotonic() < deadline:
        if not watcher_status(sandbox, base).get("running"):
            return True
        time.sleep(0.1)
    pid = int(status.get("pid") or 0)
    if pid:
        kill_script = f"""
import os
import signal
pid = {pid!r}
try:
    if os.name == 'nt':
        import ctypes
        kernel32 = ctypes.windll.kernel32
        handle = kernel32.OpenProcess(0x0001, False, pid)
        if handle:
            kernel32.TerminateProcess(handle, 1)
            kernel32.CloseHandle(handle)
    else:
        os.kill(pid, signal.SIGTERM)
except OSError:
    pass
print({_MARKER!r} + '{{"killed": true}}')
"""
        try:
            run_remote_python(sandbox, kill_script, timeout=30)
        except Exception as exc:
            logger.warning("[home_watcher] kill pid {} failed: {}", pid, exc)
    deadline = time.monotonic() + 5.0
    while time.monotonic() < deadline:
        if not watcher_status(sandbox, base).get("running"):
            return True
        time.sleep(0.1)
    return False


_WATCHER_TEMPLATE = '''# -*- coding: utf-8 -*-
"""cute Home watcher（由 e2b_home_watcher 生成，勿手改）。

轮询 stat diff + 去抖合并，变更 append 到 journal.jsonl。
argv: root state token poll_interval debounce max_pending hash_max gap
"""
import hashlib
import json
import os
import signal
import stat as stat_module
import sys
import time
from pathlib import Path

__PREDICATE_SOURCE__
__PID_ALIVE_SOURCE__
__WATCHER_RUNNING_SOURCE__

ROOT = Path(sys.argv[1])
STATE = Path(sys.argv[2])
TOKEN = sys.argv[3]
POLL = max(0.02, float(sys.argv[4]))
DEBOUNCE = max(0.0, float(sys.argv[5]))
MAX_PENDING = max(1, int(sys.argv[6]))
HASH_MAX = int(sys.argv[7])
GAP = sys.argv[8] == "1"

JOURNAL = STATE / "journal.jsonl"
CURSOR_FILE = STATE / "cursor"
LOCK_FILE = STATE / "lock"
OVERFLOW_FILE = STATE / "overflow"
PID_FILE = STATE / "pid"
READY_FILE = STATE / "ready"
STOP_FILE = STATE / "stop"
FLUSH_FILE = STATE / "flush"
FLUSH_DONE_FILE = STATE / "flush_done"
HEARTBEAT_FILE = STATE / "heartbeat"

_stop = False


def _on_signal(_signum, _frame):
    global _stop
    _stop = True


def _atomic_write(path, text):
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(text, encoding="utf-8")
    os.replace(tmp, path)


def _scan():
    """递归 scandir 剪枝黑名单，返回 {rel: (size, mtime_ns)}。"""
    found = {}
    stack = [(ROOT, "")]
    while stack:
        dir_path, rel_dir = stack.pop()
        try:
            entries = list(os.scandir(dir_path))
        except OSError:
            continue
        for entry in entries:
            rel = entry.name if not rel_dir else rel_dir + "/" + entry.name
            try:
                if entry.is_symlink():
                    continue
                if entry.is_dir(follow_symlinks=False):
                    if is_syncable_dir_rel(rel):
                        stack.append((Path(entry.path), rel))
                    continue
                if not entry.is_file(follow_symlinks=False):
                    continue
                if not is_syncable_rel(rel):
                    continue
                st = entry.stat(follow_symlinks=False)
            except OSError:
                continue
            if not stat_module.S_ISREG(st.st_mode):
                continue
            found[rel] = (int(st.st_size), int(st.st_mtime_ns))
    return found


def _hash_file(rel, expected):
    """算 sha256；文件在读期间又变了返回 None，留到下一轮。"""
    path = ROOT.joinpath(*rel.split("/"))
    digest = hashlib.sha256()
    try:
        with open(path, "rb") as handle:
            while True:
                chunk = handle.read(1024 * 1024)
                if not chunk:
                    break
                digest.update(chunk)
        st = path.stat()
    except OSError:
        return None
    if (int(st.st_size), int(st.st_mtime_ns)) != expected:
        return None
    return digest.hexdigest()


def _initial_seq():
    seq = 0
    try:
        seq = max(seq, int(CURSOR_FILE.read_text(encoding="utf-8").strip() or 0))
    except (OSError, ValueError):
        pass
    try:
        with open(JOURNAL, "r", encoding="utf-8", errors="replace") as handle:
            for line in handle:
                try:
                    seq = max(seq, int(json.loads(line)["seq"]))
                except (ValueError, KeyError, TypeError):
                    continue
    except OSError:
        pass
    return seq


def _write_overflow(reason, pending_count):
    try:
        _atomic_write(OVERFLOW_FILE, json.dumps({
            "reason": reason,
            "pending": pending_count,
            "at": time.time(),
        }))
    except OSError:
        pass


def main():
    STATE.mkdir(parents=True, exist_ok=True)
    ROOT.mkdir(parents=True, exist_ok=True)
    # 单实例锁：已有活 pid 直接退出（ensure 的探活是第一道，这里兜底竞态）。
    try:
        existing = int(LOCK_FILE.read_text(encoding="utf-8").strip() or 0)
    except (OSError, ValueError):
        existing = 0
    if existing and existing != os.getpid() and _watcher_running(existing, STATE):
        return 0
    _atomic_write(LOCK_FILE, str(os.getpid()))
    _atomic_write(PID_FILE, str(os.getpid()))
    for sig in ("SIGTERM", "SIGINT"):
        if hasattr(signal, sig):
            try:
                signal.signal(getattr(signal, sig), _on_signal)
            except (ValueError, OSError):
                pass
    if GAP:
        _write_overflow("watcher_restart_gap", 0)
    seq = _initial_seq()
    snapshot = _scan()
    # known: 已进 journal 或基线里存在的 path -> hash（未知为 None）。
    # 去抖窗口内新建又删除、且从未 journal 过的 path 不落条目。
    known = {rel: None for rel in snapshot}
    _atomic_write(CURSOR_FILE, str(seq))
    _atomic_write(READY_FILE, TOKEN)
    pending = {}
    last_change = 0.0
    last_heartbeat = 0.0
    while True:
        # 被新 watcher 接管（心跳过期误判/重启）时旧进程自退，
        # 避免两个 watcher 同时写 journal。
        try:
            owner = LOCK_FILE.read_text(encoding="utf-8").strip()
        except OSError:
            owner = ""
        if owner and owner != str(os.getpid()):
            break
        now = time.monotonic()
        if now - last_heartbeat >= 1.0:
            last_heartbeat = now
            try:
                _atomic_write(HEARTBEAT_FILE, str(time.time()))
            except OSError:
                pass
        stopping = _stop or STOP_FILE.is_file()
        if stopping and not pending:
            break
        flush_token = ""
        if not stopping:
            # 分片睡：flush/stop 哨兵出现立即醒，不等满一个 POLL。
            waited = 0.0
            while waited < POLL:
                if STOP_FILE.is_file() or FLUSH_FILE.is_file():
                    break
                step = min(0.05, POLL - waited)
                time.sleep(step)
                waited += step
            stopping = _stop or STOP_FILE.is_file()
            try:
                flush_token = FLUSH_FILE.read_text(
                    encoding="utf-8").strip()
            except OSError:
                flush_token = ""
        current = _scan()
        changed = False
        for rel, sig in current.items():
            if snapshot.get(rel) != sig:
                pending[rel] = ("upsert", sig)
                changed = True
        for rel in snapshot:
            if rel not in current:
                pending[rel] = ("delete", None)
                changed = True
        snapshot = current
        if changed:
            last_change = time.monotonic()
        if not pending:
            if flush_token:
                _atomic_write(FLUSH_DONE_FILE, flush_token)
                try:
                    FLUSH_FILE.unlink()
                except OSError:
                    pass
            continue
        overflowed = len(pending) > MAX_PENDING
        if (not stopping and not overflowed and not flush_token
                and time.monotonic() - last_change < DEBOUNCE):
            continue
        if overflowed:
            _write_overflow("pending_overflow", len(pending))
        lines = []
        requeue = {}
        for rel in sorted(pending):
            op, sig = pending[rel]
            if op == "delete":
                if rel not in known:
                    continue
                seq += 1
                lines.append({"seq": seq, "op": "delete", "path": rel,
                              "size": None, "mtime_ns": None})
                known.pop(rel, None)
                continue
            size, mtime_ns = sig
            file_hash = None
            if size <= HASH_MAX:
                file_hash = _hash_file(rel, sig)
                if file_hash is None:
                    if stopping:
                        _write_overflow("unstable_at_stop", len(pending))
                        continue
                    # 读期间又变了：不落半成品，下一轮按新状态重报。
                    requeue[rel] = (op, sig)
                    continue
                if known.get(rel) == file_hash:
                    continue
            seq += 1
            entry = {"seq": seq, "op": "upsert", "path": rel,
                     "size": size, "mtime_ns": mtime_ns}
            if file_hash:
                entry["hash"] = file_hash
            lines.append(entry)
            known[rel] = file_hash
        if lines:
            with open(JOURNAL, "a", encoding="utf-8") as handle:
                for entry in lines:
                    handle.write(json.dumps(entry, ensure_ascii=True) + "\\n")
                handle.flush()
                os.fsync(handle.fileno())
            _atomic_write(CURSOR_FILE, str(seq))
        pending = requeue
        if requeue:
            last_change = time.monotonic()
        elif flush_token:
            _atomic_write(FLUSH_DONE_FILE, flush_token)
            try:
                FLUSH_FILE.unlink()
            except OSError:
                pass
    # 退出清理：只删自己写的 pid/lock/ready/heartbeat，
    # journal/cursor/overflow 留存；已被接管时不删新 owner 的文件。
    try:
        owner = LOCK_FILE.read_text(encoding="utf-8").strip()
    except OSError:
        owner = ""
    if owner and owner != str(os.getpid()):
        return 0
    for path in (PID_FILE, LOCK_FILE, READY_FILE, STOP_FILE, HEARTBEAT_FILE):
        try:
            path.unlink()
        except OSError:
            pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
'''


__all__ = [
    "CURSOR_NAME",
    "HASH_MAX_BYTES",
    "HOME_DIR_NAME",
    "JOURNAL_NAME",
    "LOCK_NAME",
    "MAX_PENDING_PATHS",
    "OVERFLOW_NAME",
    "PID_NAME",
    "STATE_DIR_NAME",
    "clear_overflow",
    "ensure_watcher",
    "flush_journal",
    "journal_state",
    "read_journal",
    "remote_home_root",
    "remote_state_dir",
    "stop_watcher",
    "watcher_script_source",
    "watcher_status",
]
