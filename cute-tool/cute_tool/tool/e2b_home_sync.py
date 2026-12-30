# -*- coding: utf-8 -*-
"""Home 增量镜像：本地 Home <-> E2B 沙箱 Home 根（阶段 4 步骤 4-8）。

同步成本只与变化量成正比。visitor/无 Home 身份没有共享
Home，E2B 执行入口直接拒绝（阶段 6 旧会话镜像已删除）。

- push（执行前）：查 ``home_change`` 水位线增量
  （``last_pushed_seq`` -> ``home_version``），按 path 折叠最新
  op，黑名单（``home/sync_scope``）过滤，上传 upsert / 删除
  delete，推进水位线。改 3 个文件只传 3 个，与 Home 总量无关。
- pull（执行后）：读沙箱 watcher journal 增量
  （``e2b_home_watcher``），按冲突矩阵下载/删除/保留冲突副本，
  记账回 ``home_change``，推进 ``remote_cursor``。

基线与冲突判定：``home_replica.baseline_state`` 存 JSON
``{"complete": bool, "remote_root": str, "hashes": {path: sha256},
"sizes": {path: int}, "mtimes": {path: int}}``，hashes 是「双方
上次达成一致」的内容哈希，sizes/mtimes 是达成一致时远端文件的
stat（对账 stat-first 候选判定用，旧基线无此二表时对账首轮
对基线内远端文件 hash 一次补齐）。本地当前 hash 与基线
不同 = 本地越过基线；journal hash 与基线相同 = 自己 push 的
回声。副本不存在 / 沙箱或 generation 变化 / 水位线落后于日志
裁剪点（``min_change_seq``）/ 基线不完整时走基线重建：本地
剪枝扫描 + ``bulk_index`` + 远端 snapshot 比对、全量推 syncable、
**禁删一轮**（远端多余文件只登记 pending 删除，下一轮 push
才真删，防基线误判误删远端数据）。

失败语义：单文件失败进 ``home_sync_pending``（push/pull 用
``<replica_id>:push`` / ``:pull`` 命名空间区分方向），水位线/
游标照常推进，下一轮重试；连续失败 3 次起隔离退避
60/300/900/3600s（沿用旧 mirror 参数），内容变化（更新的
seq）或 ``E2B_SYNC_FORCE_RETRY`` 立即放行。
``deletion_sync=False`` 时删除不执行、进 pending 待下轮
（重复禁用轮次不累加 attempts），水位线/游标照常推进。
单文件超 100MB 跳过并在 warnings 明说，不进 pending（内容
不变重试无意义，新变更会重新触发判定）。

push/pull 全程持 owner 锁（``home.locking.owner_lock``，与
工具写入同一把），串行化落盘记账与同步读写。
"""
from __future__ import annotations

import hashlib
import json
import os
import posixpath
import re
import time
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Iterable, Optional

from loguru import logger

from cute_tool.home.conflicts import next_conflict_rel
from cute_tool.home.denylist import is_denied_logical
from cute_tool.home.locking import owner_lock
from cute_tool.home.paths import validate_owner_id
from cute_tool.home.sync_scope import (
    SYNC_SKIP_DIR_NAMES,
    TRANSIENT_FILE_NAMES,
    is_syncable,
    is_syncable_dir,
)
from cute_tool.tool.e2b_file_upload import local_upload_data
from cute_tool.home.config import home_db_path, home_root
from cute_tool.home.store import HomeStore
from cute_tool.tool.e2b_home_watcher import (
    clear_overflow,
    ensure_watcher,
    flush_journal,
    journal_state,
    read_journal,
    remote_home_root,
)
from cute_tool.tool.e2b_session_sync import (
    SyncResult,
    _is_safe_remote_relative_path,
    download_remote_file_to_path,
    e2b_remote_path_ok,
    remove_remote_file,
    run_remote_python,
    snapshot_remote_files,
    stat_remote_files,
    write_files,
)
from cute_tool.tool.sandbox_backend_config import get_e2b_workdir

#: 单文件同步上限（王 2026-12-29 确认）：超过跳过并明说。
MAX_SYNC_FILE_BYTES = 100 * 1024 * 1024

# 隔离退避沿用旧 mirror：前两次失败下轮照常重试，第 3 次起退避。
_QUARANTINE_THRESHOLD = 3
_QUARANTINE_BACKOFF_SECONDS = (60, 300, 900, 3600)

_UPLOAD_BATCH_FILES = 50
_HASH_MARKER = "__CUTE_HOME_HASHES__"


def owner_id_from_owner_key(owner_key: Any) -> str:
    """owner_key -> Home owner_id 映射。

    ``user:<id>`` 剥前缀；裸 id 原样校验；``visitor:*`` 没有
    共享 Home（访客沙箱不与任何用户 Home 互通），抛明确错误，
    不能静默映射到某个 Home。
    """
    text = str(owner_key or "").strip()
    if text.startswith("visitor:") or text == "visitor":
        raise ValueError(
            f"visitor owner {text!r} has no shared Home; "
            "Home mirror requires a logged-in user owner"
        )
    if text.startswith("user:"):
        return validate_owner_id(text[len("user:"):])
    if ":" in text:
        raise ValueError(f"unsupported owner_key form: {text!r}")
    return validate_owner_id(text)


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            chunk = handle.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def _backoff_seconds(failure_count: int) -> int:
    if failure_count < _QUARANTINE_THRESHOLD:
        return 0
    index = min(
        failure_count - _QUARANTINE_THRESHOLD,
        len(_QUARANTINE_BACKOFF_SECONDS) - 1,
    )
    return _QUARANTINE_BACKOFF_SECONDS[index]


def _parse_iso_epoch(text: Any) -> float:
    try:
        parsed = datetime.fromisoformat(str(text))
    except ValueError:
        return 0.0
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.timestamp()



# ---- 调用方身份解析（步骤 6） --------------------------------------

#: 系统技能在沙箱内的落点：<workdir>/.cute-system-skills/<name>，
#: 在同步根（home）之外，不污染 Home、不进 journal。
SYSTEM_SKILLS_DIR_NAME = ".cute-system-skills"

_TMP_REFERENCE_RE = re.compile(
    r"(?<![A-Za-z0-9_-])"
    r"((?:\.\./|\./)*\.cute[/\\]tmp[/\\][A-Za-z0-9_-]+[/\\]"
    r"[A-Za-z0-9_.\-/\\]+)"
)


@dataclass(frozen=True)
class HomeIdentity:
    """workspace_root 解析出的共享 Home 身份。

    ``cwd_rel`` 是 workspace_root 相对 Home 根的逻辑路径（无后缀
    默认 ``workspace``），远端 cwd 即 ``<remote_home>/<cwd_rel>``。
    """

    owner_id: str
    home_dir: Path
    home_parent: Path
    db_path: Path
    cwd_rel: str = ""

    def open_store(self) -> HomeStore:
        return HomeStore(self.db_path)

    def mirror(
        self,
        sandbox: Any,
        store: Any,
        *,
        sandbox_id: Optional[str] = None,
        generation: int = 0,
        session_id: Optional[str] = None,
        workdir: Optional[str] = None,
    ) -> "HomeMirror":
        return HomeMirror(
            sandbox,
            self.owner_id,
            self.home_dir,
            store,
            sandbox_id=sandbox_id,
            generation=generation,
            session_id=session_id,
            workdir=workdir,
        )

    def remote_cwd(self, remote_home: str) -> str:
        # Default execution cwd is the Home root itself so that
        # Home-relative paths (workspace/..., memory/..., skills/...)
        # mean the same thing in shell/code as in workspace_* tools.
        # cwd=home/workspace made Path('workspace/x') nest into
        # workspace/workspace/x (browser acceptance 2026-12-30).
        root = remote_home.rstrip('/')
        return f"{root}/{self.cwd_rel}" if self.cwd_rel else root


def _home_shape(
    workspace_root: Path,
) -> Optional[tuple[Path, str, Path, str]]:
    """识别 ``<parent>/<ownerId>/home[/<cwd...>]`` 形态。

    返回 (home_parent, owner_id, home_dir, cwd_rel)；不是该形态
    返回 None。parent 必须是配置的 Home 父目录或名为 home-data
    的目录，避免把任意 ``x/y/home`` 误认成用户 Home。
    """
    resolved = Path(workspace_root).expanduser().resolve()
    parts = resolved.parts
    for index in range(len(parts) - 1, 1, -1):
        if parts[index] != "home":
            continue
        owner_id = parts[index - 1]
        parent = Path(*parts[: index - 1]) if index > 1 else Path(parts[0])
        if parent.name != "home-data" and parent != home_root():
            continue
        try:
            validate_owner_id(owner_id)
        except Exception:
            continue
        home_dir = Path(*parts[: index + 1])
        suffix = parts[index + 1 :]
        cwd_rel = "/".join(suffix) if suffix else ""
        return parent, owner_id, home_dir, cwd_rel
    return None


def resolve_home_identity(
    workspace_root: Path | str, owner_key: Any
) -> Optional[HomeIdentity]:
    """路径与 owner_key 双路校验解析 Home 身份（步骤 6）。

    - workspace_root 是 ``home-data/<userId>/home[/...]``（或配置
      ``CUTE_HOME_ROOT/<userId>/home[/...]``）形态：路径 owner 必须
      与 owner_key 一致，不一致直接报错不猜（安全问题）；visitor /
      非法 owner_key 指向某用户 Home 同样报错。
    - 非 Home 形态（旧 skilloutput 等）：返回 None；执行入口用
      ``require_home_identity`` 把它转成明确错误，不回退旧镜像。
      清理/记录等只读路径仍可据此优雅降级。
    """
    shape = _home_shape(Path(workspace_root))
    if shape is None:
        return None
    parent, path_owner, home_dir, cwd_rel = shape
    try:
        key_owner = owner_id_from_owner_key(owner_key)
    except ValueError as exc:
        raise ValueError(
            f"workspace_root {workspace_root} is the Home of "
            f"{path_owner!r} but owner_key {owner_key!r} has no "
            "matching Home identity"
        ) from exc
    if key_owner != path_owner:
        raise ValueError(
            f"workspace_root owner {path_owner!r} mismatch with "
            f"owner_key {owner_key!r} ({key_owner!r}); refusing to guess"
        )
    if os.getenv("CUTE_HOME_DB_PATH", "").strip():
        db_path = home_db_path()
    else:
        db_path = (parent / ".cute" / "home.db").resolve()
    return HomeIdentity(
        owner_id=path_owner,
        home_dir=home_dir,
        home_parent=parent,
        db_path=db_path,
        cwd_rel=cwd_rel,
    )


def require_home_identity(
    workspace_root: Path | str, owner_key: Any
) -> HomeIdentity:
    """执行入口用：无 Home 身份直接拒绝，不回退旧会话镜像。"""
    identity = resolve_home_identity(workspace_root, owner_key)
    if identity is None:
        raise ValueError(
            f"workspace_root {workspace_root} is not a shared Home "
            f"for owner_key {owner_key!r}; E2B execution requires a "
            "logged-in user Home (visitor/legacy session workspace "
            "is no longer supported)"
        )
    return identity


def extract_tmp_references(text: str) -> list[str]:
    """从 command/source 文本提取被引用的 ``.cute/tmp/<session>/...``。

    保序去重，剥尾随标点；``../.cute/tmp``（cwd 在 home/workspace
    时指向 Home 根）归一为 Home 相对路径；只到会话目录、含内部
    ``..`` 逃逸的引用不收。供 push ``extra_paths`` 按需带入。
    """
    found: list[str] = []
    seen: set[str] = set()
    for match in _TMP_REFERENCE_RE.finditer(text or ""):
        rel = match.group(1).replace("\\", "/").rstrip(".,;:!?")
        parts = [part for part in rel.split("/") if part not in ("", ".")]
        while parts and parts[0] == "..":
            parts.pop(0)
        if len(parts) < 4 or ".." in parts:
            continue
        normalized = "/".join(parts)
        if normalized not in seen:
            seen.add(normalized)
            found.append(normalized)
    return found


def system_skills_remote_dir(workdir: Optional[str] = None) -> str:
    base = (workdir or get_e2b_workdir()).rstrip("/")
    return f"{base}/{SYSTEM_SKILLS_DIR_NAME}"


def ensure_remote_dirs(sandbox: Any, dirs: Iterable[str]) -> None:
    """只建指定远端目录（旧 mkdir_remote 顺手建 skills/input/output，
    在 Home 根下会污染同步范围，Home 路径不用它）。"""
    wanted = [str(d).rstrip("/") for d in dirs if str(d).strip()]
    if not wanted:
        return
    for directory in wanted:
        if not e2b_remote_path_ok(directory):
            raise ValueError(f"unsafe remote dir: {directory!r}")
    script = (
        "from pathlib import Path\n"
        f"for _d in {wanted!r}:\n"
        "    Path(_d).mkdir(parents=True, exist_ok=True)\n"
        "print('ok')\n"
    )
    run_remote_python(sandbox, script, timeout=60)


def cleanup_system_skill_links(
    sandbox: Any,
    remote_home: str,
    skill_names: Iterable[str],
    workdir: Optional[str] = None,
) -> None:
    """push 前清指向系统技能目录的旧 symlink。

    否则本地真实 ``workspace/skills/<name>`` 文件经旧链接会被
    push 写进系统技能目录。真实目录/文件不碰（用户技能优先）。
    """
    names = [str(n) for n in skill_names if str(n).strip()]
    if not names:
        return
    system_dir = system_skills_remote_dir(workdir)
    script = f"""
import os
from pathlib import Path
home = Path({remote_home!r})
system_dir = {system_dir!r}
for name in {names!r}:
    for parent in (home / 'skills', home / 'workspace' / 'skills'):
        link = parent / name
        if link.is_symlink():
            try:
                target = os.readlink(link)
            except OSError:
                continue
            if target.replace(chr(92), '/').startswith(system_dir):
                link.unlink()
print('ok')
"""
    run_remote_python(sandbox, script, timeout=60)


def link_system_skills(
    sandbox: Any,
    remote_home: str,
    skill_names: Iterable[str],
    *,
    home_dir: Path,
    workdir: Optional[str] = None,
) -> None:
    """把系统技能本体挂到 home/skills 与 home/workspace/skills。

    本体在 ``<workdir>/.cute-system-skills/<name>``（同步根外），
    symlink 使既有 ``skills/<name>/...`` 契约在 cwd=home/workspace
    时可用；symlink 被 watcher/snapshot 跳过，不进 journal、不回拉。
    本地已有同名用户技能时不挂，用户技能优先。
    """
    names = []
    for name in skill_names:
        text = str(name).strip()
        if not text:
            continue
        if (home_dir / "skills" / text).exists() or (
            home_dir / "workspace" / "skills" / text
        ).exists():
            continue
        names.append(text)
    if not names:
        return
    system_dir = system_skills_remote_dir(workdir)
    script = f"""
import os
from pathlib import Path
home = Path({remote_home!r})
system_dir = Path({system_dir!r})
for name in {names!r}:
    target = system_dir / name
    if not target.is_dir():
        continue
    for parent in (home / 'skills', home / 'workspace' / 'skills'):
        parent.mkdir(parents=True, exist_ok=True)
        link = parent / name
        if link.is_symlink():
            try:
                if os.readlink(link).replace(chr(92), '/') == str(target):
                    continue
            except OSError:
                pass
            link.unlink()
        elif link.exists():
            continue
        link.symlink_to(target, target_is_directory=True)
print('ok')
"""
    run_remote_python(sandbox, script, timeout=60)


def resolve_home_cwd(requested: str, remote_home: str) -> str:
    """shell cwd 按 Home 逻辑路径解析，限定 Home 内。

    ``.``/空 -> ``home``（Home 根）；相对路径按 Home 逻辑路径拼
    （``workspace/projects/x`` -> ``home/workspace/projects/x``，
    ``src`` -> ``home/src``）；绝对路径只接受已在远端 Home 内；
    逃逸抛 ValueError。
    """
    root = posixpath.normpath(remote_home.rstrip("/"))
    raw = (requested or "").strip()
    if raw in ("", "."):
        return root
    if raw.startswith("/"):
        candidate = posixpath.normpath(raw)
    else:
        candidate = posixpath.normpath(posixpath.join(root, raw))
    if candidate != root and not candidate.startswith(root + "/"):
        raise ValueError(f"cwd must stay inside Home: {requested!r}")
    return candidate


class HomeMirror:
    """一个 owner 的 Home 与一个 E2B 沙箱之间的增量镜像。

    ``owner_id`` 接受裸 id 或 ``user:<id>``（内部归一，
    ``visitor:*`` 抛错）；``remote_root`` 缺省
    ``<E2B_WORKDIR>/home``，``workdir`` 缺省取 remote_root 的
    父目录（watcher 状态目录在其下）。``replica_id`` 缺省
    ``e2b:<sandbox_id>:<generation>``。
    """

    def __init__(
        self,
        sandbox: Any,
        owner_id: str,
        home_dir: Path | str,
        store: Any,
        *,
        sandbox_id: Optional[str] = None,
        generation: int = 0,
        session_id: Optional[str] = None,
        remote_root: Optional[str] = None,
        workdir: Optional[str] = None,
        replica_id: Optional[str] = None,
    ):
        self.sandbox = sandbox
        self.owner_id = owner_id_from_owner_key(owner_id)
        self.home_dir = Path(home_dir)
        self.store = store
        resolved_sandbox_id = (
            sandbox_id
            or getattr(sandbox, "sandbox_id", None)
            or getattr(sandbox, "id", None)
        )
        if not resolved_sandbox_id:
            raise ValueError(
                "sandbox_id is required (sandbox object has no id)"
            )
        self.sandbox_id = str(resolved_sandbox_id)
        self.generation = int(generation or 0)
        self.session_id = session_id
        if workdir:
            self.workdir = workdir.rstrip("/")
            self.remote_root = (remote_root or remote_home_root(self.workdir)).rstrip("/")
        elif remote_root:
            self.remote_root = remote_root.rstrip("/")
            self.workdir = self.remote_root.rsplit("/", 1)[0]
        else:
            self.workdir = get_e2b_workdir()
            self.remote_root = remote_home_root(self.workdir)
        if not e2b_remote_path_ok(self.remote_root):
            raise ValueError(f"unsafe remote root: {self.remote_root!r}")
        self.replica_id = replica_id or (
            f"e2b:{self.sandbox_id}:{self.generation}"
        )

    # ---- 基础 ----------------------------------------------------
    def _pending_id(self, direction: str) -> str:
        return f"{self.replica_id}:{direction}"

    def _local_path(self, rel: str) -> Path:
        if not _is_safe_remote_relative_path(rel):
            raise ValueError(f"unsafe home relative path: {rel!r}")
        return self.home_dir.joinpath(*rel.split("/"))

    def _remote_path(self, rel: str) -> str:
        return f"{self.remote_root}/{rel}"

    def _source(self) -> str:
        return self.session_id or f"e2b:{self.sandbox_id}"

    def _flush_journal(self) -> None:
        """push/pull 前强制 watcher 落账（去抖竞态），失败不堵同步。

        watcher 已死（pid 复用/心跳过期）或 flush 等满超时说明它
        不再落账：不自愈的话每步白等 10s 且新文件永远 pull 不
        回来。判死直接 ensure 拉起（断档 overflow 触发对账）；
        在跑却不回 flush 的重启一次再 flush。
        """
        try:
            result = flush_journal(self.sandbox, self.workdir)
        except Exception as exc:
            logger.warning("[home_sync] flush journal failed: {}", exc)
            return
        if result.get("flushed"):
            return
        if not result.get("running") and not result.get("pid_exists"):
            # watcher 从未启动（无 pid 文件）：启动时机归调用方
            # ensure，这里不擅自拉起改变基线语义。
            return
        try:
            if result.get("running"):
                logger.warning(
                    "[home_sync] watcher flush timed out; restarting it"
                )
                from cute_tool.tool.e2b_home_watcher import stop_watcher

                stop_watcher(self.sandbox, self.workdir)
            ensure_watcher(self.sandbox, self.workdir)
            flush_journal(self.sandbox, self.workdir)
        except Exception as exc:
            logger.warning(
                "[home_sync] watcher self-heal failed: {}", exc
            )

    @staticmethod
    def _parse_baseline(replica: Optional[dict]) -> dict[str, Any]:
        if not replica:
            return {}
        raw = replica.get("baseline_state")
        if not raw:
            return {}
        try:
            parsed = json.loads(raw)
        except (TypeError, ValueError):
            return {}
        return parsed if isinstance(parsed, dict) else {}

    def _save_replica(
        self,
        *,
        hashes: dict[str, str],
        complete: bool,
        last_pushed_seq: Optional[int] = None,
        last_pulled_seq: Optional[int] = None,
        remote_cursor: Optional[int] = None,
        sizes: Optional[dict[str, int]] = None,
        mtimes: Optional[dict[str, int]] = None,
    ) -> dict[str, Any]:
        # sizes/mtimes 只保留仍在 hashes 里的路径，避免删文件后残留。
        baseline_state = json.dumps(
            {
                "complete": bool(complete),
                "remote_root": self.remote_root,
                "hashes": hashes,
                "sizes": {
                    rel: int(size)
                    for rel, size in (sizes or {}).items()
                    if rel in hashes
                },
                "mtimes": {
                    rel: int(mtime)
                    for rel, mtime in (mtimes or {}).items()
                    if rel in hashes
                },
            },
            ensure_ascii=False,
            sort_keys=True,
        )
        return self.store.upsert_replica(
            self.owner_id,
            self.replica_id,
            sandbox_id=self.sandbox_id,
            generation=self.generation,
            last_pushed_seq=last_pushed_seq,
            last_pulled_seq=last_pulled_seq,
            remote_cursor=remote_cursor,
            baseline_state=baseline_state,
            state="active",
        )

    @staticmethod
    def _baseline_meta(
        baseline: dict[str, Any],
    ) -> tuple[dict[str, int], dict[str, int]]:
        sizes = {
            str(rel): int(size)
            for rel, size in (baseline.get("sizes") or {}).items()
        }
        mtimes = {
            str(rel): int(mtime)
            for rel, mtime in (baseline.get("mtimes") or {}).items()
        }
        return sizes, mtimes

    def _align_remote_stat(
        self,
        rels: list[str],
        sizes: dict[str, int],
        mtimes: dict[str, int],
    ) -> None:
        """上传后定点 stat 远端，把基线 sizes/mtimes 对齐现状。"""
        if not rels:
            return
        try:
            remote_stat = stat_remote_files(
                self.sandbox, self.remote_root, rels
            )
        except Exception as exc:
            logger.warning("[home_sync] align remote stat failed: {}", exc)
            for rel in rels:
                mtimes.pop(rel, None)
            return
        for rel in rels:
            if rel in remote_stat:
                sizes[rel] = int(remote_stat[rel][0])
                mtimes[rel] = int(remote_stat[rel][1])
            else:
                mtimes.pop(rel, None)

    # ---- pending / 隔离 ------------------------------------------
    def _pending_map(self, direction: str) -> dict[str, dict[str, Any]]:
        rows = self.store.list_pending(
            self.owner_id, self._pending_id(direction)
        )
        return {row["path"]: row for row in rows}

    def _pending_due(
        self, entry: dict[str, Any], *, newer_seq: Optional[int] = None
    ) -> tuple[bool, int]:
        """pending 是否到期可重试；返回 (due, 剩余退避毫秒)。"""
        pending_seq = entry.get("seq")
        if (
            newer_seq is not None
            and pending_seq is not None
            and int(newer_seq) > int(pending_seq)
        ):
            return True, 0
        if (os.getenv("E2B_SYNC_FORCE_RETRY") or "").strip().lower() in {
            "1", "true", "yes", "on",
        }:
            return True, 0
        failure_count = int(entry.get("attempts") or 0) + 1
        backoff = _backoff_seconds(failure_count)
        if not backoff:
            return True, 0
        retry_at = _parse_iso_epoch(entry.get("updated_at")) + backoff
        remaining_ms = int((retry_at - time.time()) * 1000)
        return remaining_ms <= 0, max(0, remaining_ms)

    def _report_quarantined(
        self, result: SyncResult, rel: str, entry: dict, remaining_ms: int
    ) -> None:
        if rel not in result.quarantined:
            result.quarantined.append(rel)
        if rel not in result.pending_retry:
            result.pending_retry.append(rel)
        if remaining_ms and (
            not result.quarantine_retry_after_ms
            or remaining_ms < result.quarantine_retry_after_ms
        ):
            result.quarantine_retry_after_ms = remaining_ms
        result.warnings.append(
            f"quarantined {rel}: sync failed "
            f"{int(entry.get('attempts') or 0) + 1} times; "
            f"skipping retry for {remaining_ms // 1000}s"
        )

    def _record_failure(
        self,
        result: SyncResult,
        direction: str,
        rel: str,
        *,
        op: str,
        seq: Optional[int],
        exc: BaseException,
        label: str,
    ) -> None:
        entry = self.store.record_pending(
            self.owner_id,
            self._pending_id(direction),
            rel,
            op=op,
            seq=seq,
        )
        failure_count = int(entry.get("attempts") or 0) + 1
        backoff = _backoff_seconds(failure_count)
        if rel not in result.pending_retry:
            result.pending_retry.append(rel)
        if backoff:
            if rel not in result.quarantined:
                result.quarantined.append(rel)
            backoff_ms = backoff * 1000
            if (
                not result.quarantine_retry_after_ms
                or backoff_ms < result.quarantine_retry_after_ms
            ):
                result.quarantine_retry_after_ms = backoff_ms
            result.warnings.append(
                f"{label} {rel}: {exc} (attempt {failure_count}, "
                f"quarantined for {backoff}s)"
            )
        else:
            result.warnings.append(
                f"{label} {rel}: {exc} (attempt {failure_count})"
            )

    def _clear_pending(self, direction: str, rels: Iterable[str]) -> None:
        paths = list(dict.fromkeys(rels))
        if paths:
            self.store.clear_pending(
                self.owner_id, self._pending_id(direction), paths
            )

    def _record_deferred_delete(
        self,
        direction: str,
        rel: str,
        seq: Optional[int],
        pending_map: dict[str, dict[str, Any]],
    ) -> None:
        """禁用删除轮次登记 pending；已登记同 op 不重复记（不涨 attempts）。"""
        existing = pending_map.get(rel)
        if existing and existing.get("op") == "delete":
            return
        self.store.record_pending(
            self.owner_id,
            self._pending_id(direction),
            rel,
            op="delete",
            seq=seq,
        )

    # ---- 远端辅助 --------------------------------------------------
    def _remote_hashes(self, rels: list[str]) -> dict[str, str]:
        """定点算远端文件 sha256（基线比对/pending 回拉判定用）。"""
        result: dict[str, str] = {}
        ordered = [rel for rel in dict.fromkeys(rels)
                   if _is_safe_remote_relative_path(rel)]
        for start in range(0, len(ordered), 200):
            chunk = ordered[start:start + 200]
            script = f"""
import hashlib
import json
from pathlib import Path
root = Path({self.remote_root!r})
rels = {chunk!r}
hashes = {{}}
for rel in rels:
    path = root.joinpath(*rel.split('/'))
    if path.is_symlink() or not path.is_file():
        continue
    digest = hashlib.sha256()
    with open(path, 'rb') as handle:
        while True:
            data = handle.read(1024 * 1024)
            if not data:
                break
            digest.update(data)
    hashes[rel] = digest.hexdigest()
print({_HASH_MARKER!r} + json.dumps(hashes, ensure_ascii=True))
"""
            stdout = run_remote_python(self.sandbox, script, timeout=120)
            for line in reversed(stdout.splitlines()):
                if _HASH_MARKER in line:
                    raw = json.loads(
                        line.split(_HASH_MARKER, 1)[1].strip() or "{}"
                    )
                    result.update({str(k): str(v) for k, v in raw.items()})
                    break
            else:
                raise RuntimeError("remote hash output missing marker")
        return result

    def _journal_latest_hashes(
        self, remote_cursor: int
    ) -> dict[str, str]:
        """未拉 journal 里各 path 最新 upsert hash（push 回声抑制）。

        只读不推进游标；journal 不存在/读取失败返回空表，
        回声抑制退化为基线 hash + 远端 stat，不堵 push。
        """
        try:
            journal = read_journal(
                self.sandbox, self.workdir, int(remote_cursor or 0)
            )
        except Exception as exc:
            logger.warning("[home_sync] read journal for echo failed: {}", exc)
            return {}
        latest: dict[str, Optional[str]] = {}
        for entry in journal.get("entries") or []:
            path = str(entry.get("path") or "")
            if entry.get("op") == "upsert" and entry.get("hash"):
                latest[path] = str(entry["hash"])
            elif entry.get("op") == "delete":
                latest[path] = None
        return {p: h for p, h in latest.items() if h}

    def _upload_many(
        self, rels: list[str]
    ) -> tuple[list[str], dict[str, BaseException]]:
        """批量上传，批失败时逐个重试隔离单文件失败。"""
        succeeded: list[str] = []
        failures: dict[str, BaseException] = {}
        for start in range(0, len(rels), _UPLOAD_BATCH_FILES):
            batch = rels[start:start + _UPLOAD_BATCH_FILES]
            try:
                items = [
                    {
                        "path": self._remote_path(rel),
                        "data": local_upload_data(self._local_path(rel)),
                    }
                    for rel in batch
                ]
                write_files(self.sandbox, items, label="home-push")
                succeeded.extend(batch)
                continue
            except Exception:
                if len(batch) == 1:
                    failures[batch[0]] = _last_exc()
                    continue
            for rel in batch:
                try:
                    # data 可能是流，批失败后重新取一份保证可重读。
                    item = {
                        "path": self._remote_path(rel),
                        "data": local_upload_data(self._local_path(rel)),
                    }
                    write_files(self.sandbox, [item], label="home-push")
                    succeeded.append(rel)
                except Exception as exc:
                    failures[rel] = exc
        return succeeded, failures

    # ---- push ------------------------------------------------------
    def push(
        self,
        deletion_sync: bool = True,
        *,
        extra_paths: Optional[Iterable[str]] = None,
    ) -> SyncResult:
        """执行前增量推送。``extra_paths`` 是被命令引用的 tmp 等
        默认不同步路径的一次性上传（不记 journal/基线/pending，
        密钥类仍拒绝；文本提取引用留调用方）。"""
        with owner_lock(self.store.db_path, self.owner_id):
            self._flush_journal()
            return self._push_locked(
                deletion_sync=deletion_sync,
                extra_paths=list(extra_paths or []),
            )

    def _push_locked(
        self, *, deletion_sync: bool, extra_paths: list[str]
    ) -> SyncResult:
        result = SyncResult(deletion_sync_enabled=bool(deletion_sync))
        replica = self.store.get_replica(self.owner_id, self.replica_id)
        baseline = self._parse_baseline(replica)
        hashes: dict[str, str] = dict(baseline.get("hashes") or {})
        sizes, mtimes = self._baseline_meta(baseline)
        identity_changed = bool(replica) and (
            (replica.get("sandbox_id") not in (None, self.sandbox_id))
            or (
                replica.get("generation") is not None
                and int(replica["generation"]) != self.generation
            )
        )
        last_pushed = int((replica or {}).get("last_pushed_seq") or 0)
        min_seq = self.store.min_change_seq(self.owner_id)
        rebuild_reason = None
        if replica is None:
            rebuild_reason = "no replica baseline"
        elif identity_changed:
            rebuild_reason = "sandbox/generation changed"
        elif not baseline.get("complete"):
            rebuild_reason = "baseline incomplete"
        elif baseline.get("remote_root") not in (None, self.remote_root):
            rebuild_reason = "remote root changed"
        elif min_seq is not None and last_pushed < min_seq - 1:
            rebuild_reason = (
                f"watermark {last_pushed} behind pruned journal "
                f"min seq {min_seq}"
            )
        if rebuild_reason:
            if identity_changed:
                sizes, mtimes = {}, {}
                self.store.delete_replica(self.owner_id, self.replica_id)
                self._clear_pending(
                    "push",
                    list(self._pending_map("push").keys()),
                )
                self._clear_pending(
                    "pull",
                    list(self._pending_map("pull").keys()),
                )
                replica = None
                hashes = {}
            self._push_baseline(
                result,
                reason=rebuild_reason,
                replica=replica,
                hashes=hashes,
            )
        else:
            # overflow 说明远端变更可能漏检：先对账收敛再增量推，
            # 避免本地变更覆盖漏检的远端修改（计划 5.4）。
            try:
                state = journal_state(self.sandbox, self.workdir)
            except Exception as exc:
                logger.warning(
                    "[home_sync] journal state probe failed: {}", exc
                )
                state = {}
            if state.get("overflow"):
                reconciled = self._reconcile_locked(
                    deletion_sync=deletion_sync,
                    reason="journal overflow before push",
                )
                result.merge(reconciled)
                # 对账已收敛并推进水位线，重新读基线再增量推剩余。
                replica = self.store.get_replica(
                    self.owner_id, self.replica_id
                )
                baseline = self._parse_baseline(replica)
                hashes = dict(baseline.get("hashes") or {})
                sizes, mtimes = self._baseline_meta(baseline)
                last_pushed = int(
                    (replica or {}).get("last_pushed_seq") or 0
                )
            self._push_incremental(
                result,
                replica=replica or {},
                hashes=hashes,
                sizes=sizes,
                mtimes=mtimes,
                last_pushed=last_pushed,
                deletion_sync=deletion_sync,
            )
        if extra_paths:
            self._push_extra(result, extra_paths)
        return result

    def _scan_local(
        self, *, with_hash: bool = True
    ) -> dict[str, dict[str, Any]]:
        """本地剪枝扫描：{rel: {size, mtime_ns, hash|None}}。

        只进 syncable 子树；symlink 不跟随。超上限文件 hash
        为 None（不为注定跳过的文件读全量）。``with_hash=False``
        是对账的 stat-first 扫描，候选才另算 hash。
        """
        found: dict[str, dict[str, Any]] = {}
        if not self.home_dir.is_dir():
            return found
        stack: list[tuple[Path, str]] = [(self.home_dir, "")]
        while stack:
            dir_path, rel_dir = stack.pop()
            try:
                entries = list(os.scandir(dir_path))
            except OSError as exc:
                logger.warning("[home_sync] scan {} failed: {}", dir_path, exc)
                continue
            for entry in entries:
                rel = entry.name if not rel_dir else f"{rel_dir}/{entry.name}"
                try:
                    if entry.is_symlink():
                        continue
                    if entry.is_dir(follow_symlinks=False):
                        if is_syncable_dir(rel):
                            stack.append((Path(entry.path), rel))
                        continue
                    if not entry.is_file(follow_symlinks=False):
                        continue
                    if not is_syncable(rel):
                        continue
                    stat_result = entry.stat(follow_symlinks=False)
                except OSError:
                    continue
                size = int(stat_result.st_size)
                file_hash = None
                if with_hash and size <= MAX_SYNC_FILE_BYTES:
                    try:
                        file_hash = _sha256_file(Path(entry.path))
                    except OSError as exc:
                        logger.warning(
                            "[home_sync] hash {} failed: {}", entry.path, exc
                        )
                        continue
                found[rel] = {
                    "size": size,
                    "mtime_ns": int(stat_result.st_mtime_ns),
                    "hash": file_hash,
                }
        return found

    def _push_baseline(
        self,
        result: SyncResult,
        *,
        reason: str,
        replica: Optional[dict],
        hashes: dict[str, str],
    ) -> None:
        result.baseline_rebuilt = True
        target = self.store.home_version(self.owner_id)
        scanned = self._scan_local()
        # 索引对齐：扫描现状灌 bulk_index（不写日志）；索引里
        # 还活着但磁盘已无的 syncable 路径标墓碑。
        indexed = {
            row["path"]: row
            for row in self.store.list_files(self.owner_id)
        }
        bulk_entries: list[dict[str, Any]] = [
            {
                "path": rel,
                "size": info["size"],
                "mtime_ns": info["mtime_ns"],
                "hash": info["hash"],
            }
            for rel, info in scanned.items()
        ]
        for rel in indexed:
            if rel not in scanned and is_syncable(rel):
                bulk_entries.append({"path": rel, "deleted": True})
        if bulk_entries:
            self.store.bulk_index(self.owner_id, bulk_entries)

        remote = snapshot_remote_files(
            self.sandbox,
            self.remote_root,
            skip_top=(),
            use_sync_scope=True,
        )
        pending_map = self._pending_map("push")
        new_hashes: dict[str, str] = {}
        new_sizes: dict[str, int] = {}
        new_mtimes: dict[str, int] = {}
        upload_queue: list[str] = []
        identical_candidates = [
            rel
            for rel, info in scanned.items()
            if info["hash"]
            and rel in remote
            and remote[rel][0] == info["size"]
        ]
        remote_hashes: dict[str, str] = {}
        if identical_candidates:
            try:
                remote_hashes = self._remote_hashes(identical_candidates)
            except Exception as exc:
                logger.warning(
                    "[home_sync] baseline remote hash failed, "
                    "uploading candidates: {}",
                    exc,
                )
        for rel in sorted(scanned):
            info = scanned[rel]
            if info["size"] > MAX_SYNC_FILE_BYTES:
                result.warnings.append(
                    f"skipped oversized file {rel}: {info['size']} bytes "
                    f"over the {MAX_SYNC_FILE_BYTES // (1024 * 1024)}MB "
                    "sync limit"
                )
                continue
            if not e2b_remote_path_ok(self._remote_path(rel)):
                self._record_failure(
                    result, "push", rel, op="upsert", seq=None,
                    exc=ValueError("remote path is not safe"),
                    label="push",
                )
                continue
            if remote_hashes.get(rel) == info["hash"]:
                new_hashes[rel] = info["hash"]
                new_sizes[rel] = int(remote[rel][0])
                new_mtimes[rel] = int(remote[rel][1])
                continue
            upload_queue.append(rel)
        succeeded, failures = self._upload_many(upload_queue)
        for rel in succeeded:
            result.uploaded.append(rel)
            new_hashes[rel] = scanned[rel]["hash"]
            new_sizes[rel] = int(scanned[rel]["size"])
        self._align_remote_stat(succeeded, new_sizes, new_mtimes)
        for rel, exc in failures.items():
            self._record_failure(
                result, "push", rel, op="upsert", seq=None,
                exc=exc, label="push",
            )
        # 禁删一轮：远端多余文件只登记 pending 删除，下一轮才删。
        remote_extra = sorted(set(remote) - set(scanned))
        for rel in remote_extra:
            self._record_deferred_delete("push", rel, None, pending_map)
            result.ignored_deletes.append(rel)
        if remote_extra:
            result.warnings.append(
                f"baseline rebuilt ({reason}): kept "
                f"{len(remote_extra)} remote-only file(s) this round, "
                "deletion deferred to next push"
            )
        else:
            result.warnings.append(f"baseline rebuilt ({reason})")
        # 已被基线覆盖的 pending upsert 清掉；pending delete 若
        # 路径本地又存在或远端已无，同样作废。
        clear = [
            rel
            for rel, entry in pending_map.items()
            if entry.get("op") == "upsert" and rel in new_hashes
            or entry.get("op") == "delete"
            and (rel in scanned or rel not in remote)
        ]
        self._clear_pending("push", clear)
        # 游标对齐 journal 现状：基线之前的远端变更不再回放。
        remote_cursor = None
        try:
            journal = read_journal(self.sandbox, self.workdir, 0, limit=1)
            if journal.get("exists"):
                remote_cursor = int(journal.get("max_seq") or 0)
        except Exception as exc:
            logger.warning("[home_sync] baseline journal probe failed: {}", exc)
        clear_overflow(self.sandbox, self.workdir)
        self._save_replica(
            hashes=new_hashes,
            complete=True,
            last_pushed_seq=target,
            remote_cursor=remote_cursor,
            sizes=new_sizes,
            mtimes=new_mtimes,
        )

    def _push_incremental(
        self,
        result: SyncResult,
        *,
        replica: dict,
        hashes: dict[str, str],
        sizes: dict[str, int],
        mtimes: dict[str, int],
        last_pushed: int,
        deletion_sync: bool,
    ) -> None:
        target = self.store.home_version(self.owner_id)
        folded: dict[str, dict[str, Any]] = {}
        cursor = last_pushed
        while cursor < target:
            changes = self.store.changes_between(
                self.owner_id, cursor, target, limit=1000
            )
            if not changes:
                break
            for change in changes:
                folded[change["path"]] = change
                cursor = max(cursor, int(change["seq"]))
            if len(changes) < 1000:
                break
        pending_map = self._pending_map("push")
        work: dict[str, dict[str, Any]] = {}
        for rel, change in folded.items():
            work[rel] = {"op": change["op"], "seq": int(change["seq"])}
        for rel, entry in pending_map.items():
            if rel in work:
                due, remaining = self._pending_due(
                    entry, newer_seq=work[rel]["seq"]
                )
                if not due:
                    self._report_quarantined(result, rel, entry, remaining)
                    del work[rel]
                continue
            due, remaining = self._pending_due(entry)
            if due:
                work[rel] = {
                    "op": entry.get("op") or "upsert",
                    "seq": entry.get("seq"),
                }
            else:
                self._report_quarantined(result, rel, entry, remaining)

        journal_hashes: dict[str, str] = {}
        if any(item["op"] == "upsert" for item in work.values()):
            journal_hashes = self._journal_latest_hashes(
                int(replica.get("remote_cursor") or 0)
            )
        upload_queue: list[str] = []
        upload_hashes: dict[str, str] = {}
        delete_queue: list[str] = []
        echo_candidates: dict[str, tuple[str, int]] = {}
        clear_pending: list[str] = []
        for rel in sorted(work):
            item = work[rel]
            if not is_syncable(rel):
                clear_pending.append(rel)
                continue
            local_path = self._local_path(rel)
            local_exists = local_path.is_file() and not local_path.is_symlink()
            op = item["op"]
            if op == "upsert" and not local_exists:
                op = "delete"
            if op == "delete":
                if not deletion_sync:
                    self._record_deferred_delete(
                        "push", rel, item["seq"], pending_map
                    )
                    result.ignored_deletes.append(rel)
                else:
                    delete_queue.append(rel)
                continue
            size = local_path.stat().st_size
            if size > MAX_SYNC_FILE_BYTES:
                result.warnings.append(
                    f"skipped oversized file {rel}: {size} bytes over "
                    f"the {MAX_SYNC_FILE_BYTES // (1024 * 1024)}MB "
                    "sync limit"
                )
                clear_pending.append(rel)
                continue
            if not e2b_remote_path_ok(self._remote_path(rel)):
                self._record_failure(
                    result, "push", rel, op="upsert", seq=item["seq"],
                    exc=ValueError("remote path is not safe"),
                    label="push",
                )
                continue
            file_hash = _sha256_file(local_path)
            if journal_hashes.get(rel) == file_hash:
                hashes[rel] = file_hash
                sizes[rel] = size
                mtimes.pop(rel, None)
                clear_pending.append(rel)
                continue
            if hashes.get(rel) == file_hash:
                echo_candidates[rel] = (file_hash, size)
                continue
            upload_queue.append(rel)
            upload_hashes[rel] = file_hash
        if echo_candidates:
            # 基线 hash 相同还不够：远端文件得真在且大小对得上，
            # 否则（远端被删）要补传。
            try:
                remote_stat = stat_remote_files(
                    self.sandbox, self.remote_root, list(echo_candidates)
                )
            except Exception as exc:
                logger.warning("[home_sync] echo stat failed: {}", exc)
                remote_stat = {}
            for rel, (file_hash, size) in echo_candidates.items():
                if remote_stat.get(rel, (None, None))[0] == size:
                    sizes[rel] = size
                    mtimes[rel] = int(remote_stat[rel][1])
                    clear_pending.append(rel)
                else:
                    upload_queue.append(rel)
                    upload_hashes[rel] = file_hash
        succeeded, failures = self._upload_many(sorted(upload_queue))
        for rel in succeeded:
            result.uploaded.append(rel)
            hashes[rel] = upload_hashes[rel]
            sizes[rel] = int(self._local_path(rel).stat().st_size)
            clear_pending.append(rel)
        self._align_remote_stat(succeeded, sizes, mtimes)
        for rel, exc in failures.items():
            self._record_failure(
                result, "push", rel, op="upsert",
                seq=work.get(rel, {}).get("seq"), exc=exc, label="push",
            )
        for rel in sorted(delete_queue):
            try:
                remove_remote_file(self.sandbox, self._remote_path(rel))
            except Exception as exc:
                self._record_failure(
                    result, "push", rel, op="delete",
                    seq=work.get(rel, {}).get("seq"), exc=exc,
                    label="push delete",
                )
                continue
            result.deleted_remote.append(rel)
            hashes.pop(rel, None)
            sizes.pop(rel, None)
            mtimes.pop(rel, None)
            clear_pending.append(rel)
        self._clear_pending("push", clear_pending)
        self._save_replica(
            hashes=hashes,
            complete=True,
            last_pushed_seq=target,
            sizes=sizes,
            mtimes=mtimes,
        )
        self._prune_journal_best_effort()

    def _push_extra(self, result: SyncResult, extra_paths: list[str]) -> None:
        """被引用 tmp 等路径一次性上传：不记基线/journal/pending。"""
        queue: list[str] = []
        for raw in extra_paths:
            rel = str(raw).replace("\\", "/").strip("/")
            if not _is_safe_remote_relative_path(rel):
                result.warnings.append(
                    f"skipped extra path {raw!r}: unsafe relative path"
                )
                continue
            if is_denied_logical(rel):
                result.warnings.append(
                    f"skipped extra path {rel}: secret-denylisted, "
                    "never synced even when referenced"
                )
                continue
            segments = [seg.casefold() for seg in rel.split("/")]
            if any(
                seg in SYNC_SKIP_DIR_NAMES or seg in TRANSIENT_FILE_NAMES
                for seg in segments
            ):
                result.warnings.append(
                    f"skipped extra path {rel}: dependency/build "
                    "directory, not synced even when referenced"
                )
                continue
            local_path = self._local_path(rel)
            if not local_path.is_file() or local_path.is_symlink():
                result.warnings.append(
                    f"skipped extra path {rel}: local file missing"
                )
                continue
            size = local_path.stat().st_size
            if size > MAX_SYNC_FILE_BYTES:
                result.warnings.append(
                    f"skipped oversized file {rel}: {size} bytes over "
                    f"the {MAX_SYNC_FILE_BYTES // (1024 * 1024)}MB "
                    "sync limit"
                )
                continue
            if not e2b_remote_path_ok(self._remote_path(rel)):
                result.warnings.append(
                    f"skipped extra path {rel}: remote path is not safe"
                )
                continue
            queue.append(rel)
        succeeded, failures = self._upload_many(sorted(set(queue)))
        for rel in succeeded:
            if rel not in result.uploaded:
                result.uploaded.append(rel)
        for rel, exc in failures.items():
            if rel not in result.pending_retry:
                result.pending_retry.append(rel)
            result.warnings.append(f"push extra {rel}: {exc}")

    # ---- pull ------------------------------------------------------
    def pull(
        self,
        deletion_sync: bool = True,
        *,
        produced_paths: Optional[list[Path]] = None,
    ) -> SyncResult:
        """执行后按 watcher journal 增量回拉。

        冲突矩阵（基线 hash = 双方上次一致内容）：
        - 远端改 + 本地未越基线 -> 下载覆盖记账；
        - 远端改 + 本地越基线且 hash 不同（含本地已删/双方
          独立新建）-> 远端内容落冲突副本记账上报，本地不动；
        - 远端删 + 本地未改 -> 删本地记账；
        - 远端删 + 本地已改 -> 保留本地 + 冲突上报；
        - ``deletion_sync=False`` 删除跳过进 pending 待下轮。
        journal hash 与本地相同是自己 push 的回声，直接跳过。
        cursor 在全部条目处理完（含失败进 pending）后才推进；
        中途崩溃重跑靠 hash 回声/冲突副本复用保持幂等。
        """
        with owner_lock(self.store.db_path, self.owner_id):
            self._flush_journal()
            return self._pull_locked(
                deletion_sync=deletion_sync,
                produced_paths=produced_paths,
            )

    def _pull_locked(
        self,
        *,
        deletion_sync: bool,
        produced_paths: Optional[list[Path]],
    ) -> SyncResult:
        result = SyncResult(deletion_sync_enabled=bool(deletion_sync))
        replica = self.store.get_replica(self.owner_id, self.replica_id)
        baseline = self._parse_baseline(replica)
        hashes: dict[str, str] = dict(baseline.get("hashes") or {})
        sizes, mtimes = self._baseline_meta(baseline)
        complete = bool(baseline.get("complete"))
        remote_cursor = int((replica or {}).get("remote_cursor") or 0)

        entries: list[dict[str, Any]] = []
        max_seq = remote_cursor
        journal_exists = False
        journal_overflow = False
        fetch_cursor = remote_cursor
        while True:
            journal = read_journal(
                self.sandbox, self.workdir, fetch_cursor, limit=1000
            )
            journal_exists = bool(journal.get("exists"))
            if journal.get("overflow"):
                journal_overflow = True
            if journal.get("malformed"):
                result.warnings.append(
                    f"home watcher journal has "
                    f"{journal['malformed']} malformed line(s), skipped"
                )
            batch = journal.get("entries") or []
            entries.extend(batch)
            max_seq = max(max_seq, int(journal.get("max_seq") or 0))
            if len(batch) < 1000:
                break
            fetch_cursor = int(batch[-1]["seq"])
        if complete and (journal_overflow or not journal_exists):
            # overflow/journal 缺失：journal 增量不可信，转对账兜底
            # 收敛（计划 5.4），收敛后清 overflow。基线未建时不
            # 对账，等 push 基线重建。
            reason = (
                "journal overflow/gap"
                if journal_overflow
                else "journal missing"
            )
            reconciled = self._reconcile_locked(
                deletion_sync=deletion_sync,
                reason=reason,
                produced_paths=produced_paths,
            )
            reconciled.warnings.insert(
                0,
                f"home watcher {reason}: reconciled by stat scan "
                "instead of journal pull",
            )
            return reconciled
        if journal_overflow:
            result.warnings.append(
                "home watcher journal overflow/gap: remote changes "
                "may be missing, reconciliation needed"
            )
        if not journal_exists:
            result.warnings.append(
                "home watcher journal missing: remote changes cannot "
                "be pulled (watcher never ran for this sandbox)"
            )

        folded: dict[str, dict[str, Any]] = {}
        for entry in entries:
            path = str(entry.get("path") or "")
            if path:
                folded[path] = entry
        pending_map = self._pending_map("pull")
        work: dict[str, dict[str, Any]] = {}
        for rel, entry in folded.items():
            work[rel] = {
                "op": entry.get("op"),
                "seq": int(entry.get("seq") or 0),
                "entry": entry,
            }
        for rel, pending in pending_map.items():
            if rel in work:
                due, remaining = self._pending_due(
                    pending, newer_seq=work[rel]["seq"]
                )
                if not due:
                    self._report_quarantined(
                        result, rel, pending, remaining
                    )
                    del work[rel]
                continue
            due, remaining = self._pending_due(pending)
            if due:
                work[rel] = {
                    "op": pending.get("op") or "upsert",
                    "seq": pending.get("seq"),
                    "entry": None,
                }
            else:
                self._report_quarantined(result, rel, pending, remaining)

        upsert_records: list[dict[str, Any]] = []
        delete_records: list[dict[str, Any]] = []
        clear_pending: list[str] = []
        for rel in sorted(work):
            item = work[rel]
            self._pull_one(
                result,
                rel=rel,
                item=item,
                hashes=hashes,
                sizes=sizes,
                mtimes=mtimes,
                deletion_sync=deletion_sync,
                pending_map=pending_map,
                upsert_records=upsert_records,
                delete_records=delete_records,
                clear_pending=clear_pending,
                produced_paths=produced_paths,
            )
        recorded_seqs: list[int] = []
        if upsert_records:
            recorded = self.store.record_upserts(
                self.owner_id,
                upsert_records,
                source_session_id=self._source(),
            )
            recorded_seqs.extend(int(row["seq"]) for row in recorded)
        if delete_records:
            recorded = self.store.record_deletes(
                self.owner_id,
                delete_records,
                source_session_id=self._source(),
            )
            recorded_seqs.extend(int(row["seq"]) for row in recorded)
        self._clear_pending("pull", clear_pending)
        self._save_replica(
            hashes=hashes,
            complete=complete,
            last_pulled_seq=max(recorded_seqs) if recorded_seqs else None,
            remote_cursor=max_seq if journal_exists else None,
            sizes=sizes,
            mtimes=mtimes,
        )
        self._prune_journal_best_effort()
        return result


    # ---- 对账兜底 + 日志裁剪（步骤 7） ----------------------------
    def prune_journal(
        self, *, retention_days: Optional[float] = None
    ) -> int:
        """保守裁剪 home_change：所有副本水位线越过 + 过保留期。

        无副本 / 任一副本水位线为 0 时不裁（新副本靠 home_file
        快照建基线，但旧副本水位线落后裁剪点会被迫基线重建，
        保守起见等全部越过）。保留期默认 30 天，
        ``CUTE_HOME_CHANGE_RETENTION_DAYS`` 可调。返回删除条数。
        """
        if retention_days is None:
            raw = os.getenv("CUTE_HOME_CHANGE_RETENTION_DAYS", "").strip()
            try:
                retention_days = float(raw) if raw else 30.0
            except ValueError:
                retention_days = 30.0
        replicas = self.store.list_replicas(self.owner_id)
        if not replicas:
            return 0
        upto = min(
            int(row.get("last_pushed_seq") or 0) for row in replicas
        )
        if upto <= 0:
            return 0
        before = (
            datetime.now(timezone.utc)
            - timedelta(days=max(0.0, float(retention_days)))
        ).isoformat()
        return self.store.prune_changes(
            self.owner_id, upto_seq=upto, before_iso=before
        )

    def _prune_journal_best_effort(self) -> None:
        try:
            pruned = self.prune_journal()
            if pruned:
                logger.info(
                    "[home_sync] pruned {} change log row(s) owner={}",
                    pruned,
                    self.owner_id,
                )
        except Exception as exc:
            logger.warning("[home_sync] prune journal failed: {}", exc)

    def reconcile_fallback(
        self,
        deletion_sync: bool = True,
        *,
        reason: str = "manual",
        produced_paths: Optional[list[Path]] = None,
    ) -> SyncResult:
        """对账兜底：overflow/journal 缺失/手动触发时收敛（计划 5.4）。

        本地剪枝 stat 扫描 vs home_file 索引、远端 snapshot
        （sync_scope），只有 stat 与基线/索引对不上的候选才 hash
        确认；本地独改上传/删远端，远端独改走冲突矩阵下载/删
        本地，双方都改保留冲突副本后本地赢主路径（本地已删则
        远端赢主路径并报冲突）。收敛且无 pending 失败时清
        overflow。基线未建时退化为基线重建（禁删一轮）。
        """
        with owner_lock(self.store.db_path, self.owner_id):
            self._flush_journal()
            return self._reconcile_locked(
                deletion_sync=deletion_sync,
                reason=reason,
                produced_paths=produced_paths,
            )

    def _reconcile_locked(
        self,
        *,
        deletion_sync: bool,
        reason: str,
        produced_paths: Optional[list[Path]] = None,
    ) -> SyncResult:
        result = SyncResult(deletion_sync_enabled=bool(deletion_sync))
        replica = self.store.get_replica(self.owner_id, self.replica_id)
        baseline = self._parse_baseline(replica)
        if replica is None or not baseline.get("complete"):
            self._push_baseline(
                result,
                reason=f"reconcile fallback ({reason})",
                replica=replica,
                hashes=dict(baseline.get("hashes") or {}),
            )
            return result
        hashes: dict[str, str] = dict(baseline.get("hashes") or {})
        sizes, mtimes = self._baseline_meta(baseline)
        local_stat = self._scan_local(with_hash=False)
        indexed = {
            row["path"]: row
            for row in self.store.list_files(self.owner_id)
        }
        remote = snapshot_remote_files(
            self.sandbox,
            self.remote_root,
            skip_top=(),
            use_sync_scope=True,
        )
        pending_push = self._pending_map("push")
        pending_pull = self._pending_map("pull")
        paths = (
            set(local_stat)
            | set(remote)
            | set(hashes)
            | set(pending_push)
            | set(pending_pull)
            | {
                rel
                for rel, row in indexed.items()
                if not row.get("deleted") and is_syncable(rel)
            }
        )
        # 本地候选 hash：stat 与索引对不上 / 索引缺失才读文件。
        local_hashes: dict[str, Optional[str]] = {}
        for rel in paths:
            info = local_stat.get(rel)
            if info is None:
                local_hashes[rel] = None
                continue
            if info["size"] > MAX_SYNC_FILE_BYTES:
                local_hashes[rel] = None
                continue
            row = indexed.get(rel)
            if (
                row is not None
                and not row.get("deleted")
                and int(row.get("size") or -1) == info["size"]
                and int(row.get("mtime_ns") or -1) == info["mtime_ns"]
                and row.get("hash")
            ):
                local_hashes[rel] = str(row["hash"])
            else:
                try:
                    local_hashes[rel] = _sha256_file(
                        self._local_path(rel)
                    )
                except OSError as exc:
                    result.warnings.append(
                        f"reconcile hash local {rel}: {exc}"
                    )
                    local_hashes[rel] = None
        # 远端候选 hash：stat 与基线对不上 / 不在基线 / 本地已改。
        remote_candidates: list[str] = []
        for rel in paths:
            if rel not in remote:
                continue
            if int(remote[rel][0]) > MAX_SYNC_FILE_BYTES:
                continue
            if (
                rel not in hashes
                or sizes.get(rel) != int(remote[rel][0])
                or mtimes.get(rel) != int(remote[rel][1])
                or local_hashes.get(rel) != hashes.get(rel)
            ):
                remote_candidates.append(rel)
        remote_hashes: dict[str, str] = {}
        if remote_candidates:
            try:
                remote_hashes = self._remote_hashes(
                    sorted(remote_candidates)
                )
            except Exception as exc:
                result.warnings.append(
                    f"reconcile remote hash failed: {exc}"
                )

        upsert_records: list[dict[str, Any]] = []
        delete_records: list[dict[str, Any]] = []
        clear_push: list[str] = []
        clear_pull: list[str] = []
        upload_queue: list[str] = []
        upload_meta: dict[str, tuple[str, int]] = {}

        def record_local(rel: str) -> None:
            row = indexed.get(rel)
            info = local_stat[rel]
            if (
                row is None
                or row.get("deleted")
                or row.get("hash") != local_hashes[rel]
                or int(row.get("size") or -1) != info["size"]
                or int(row.get("mtime_ns") or -1) != info["mtime_ns"]
            ):
                upsert_records.append(
                    {
                        "path": rel,
                        "size": info["size"],
                        "mtime_ns": info["mtime_ns"],
                        "hash": local_hashes[rel],
                    }
                )

        def pull_synthetic(rel: str, op: str) -> None:
            entry: dict[str, Any] = {"op": op, "path": rel}
            if op == "upsert" and rel in remote:
                entry["size"] = int(remote[rel][0])
                entry["mtime_ns"] = int(remote[rel][1])
                if remote_hashes.get(rel):
                    entry["hash"] = remote_hashes[rel]
            self._pull_one(
                result,
                rel=rel,
                item={"op": op, "seq": None, "entry": entry},
                hashes=hashes,
                sizes=sizes,
                mtimes=mtimes,
                deletion_sync=deletion_sync,
                pending_map=pending_pull,
                upsert_records=upsert_records,
                delete_records=delete_records,
                clear_pending=clear_pull,
                produced_paths=produced_paths,
            )

        for rel in sorted(paths):
            if not _is_safe_remote_relative_path(rel) or not is_syncable(rel):
                continue
            baseline_hash = hashes.get(rel)
            local_exists = rel in local_stat
            remote_exists = rel in remote
            local_hash = local_hashes.get(rel)
            remote_hash = remote_hashes.get(rel)
            if local_exists and local_stat[rel]["size"] > MAX_SYNC_FILE_BYTES:
                result.warnings.append(
                    f"skipped oversized file {rel}: "
                    f"{local_stat[rel]['size']} bytes over the "
                    f"{MAX_SYNC_FILE_BYTES // (1024 * 1024)}MB sync limit"
                )
                continue
            if remote_exists and int(remote[rel][0]) > MAX_SYNC_FILE_BYTES:
                result.warnings.append(
                    f"skipped oversized file {rel}: "
                    f"{int(remote[rel][0])} bytes over the "
                    f"{MAX_SYNC_FILE_BYTES // (1024 * 1024)}MB sync limit"
                )
                continue
            if remote_exists and remote_hash is None:
                # 未 hash 的远端文件 stat 与基线一致且本地未改，
                # 内容即基线；候选 hash 失败则 remote_hash 缺失，
                # 按基线处理并保留 warning（上面已记）。
                remote_hash = baseline_hash
            local_changed = local_hash != baseline_hash
            remote_changed = (
                remote_hash != baseline_hash
                if remote_exists
                else baseline_hash is not None
            )
            if not local_changed and not remote_changed:
                if remote_exists:
                    sizes[rel] = int(remote[rel][0])
                    mtimes[rel] = int(remote[rel][1])
                clear_push.append(rel)
                clear_pull.append(rel)
                continue
            if local_changed and remote_changed:
                if local_exists and remote_exists and local_hash == remote_hash:
                    hashes[rel] = local_hash  # type: ignore[assignment]
                    sizes[rel] = int(remote[rel][0])
                    mtimes[rel] = int(remote[rel][1])
                    record_local(rel)
                    clear_push.append(rel)
                    clear_pull.append(rel)
                    continue
                if not local_exists and remote_exists:
                    # 本地删 + 远端改：远端赢主路径，报冲突不丢数据。
                    result.conflicts.append(
                        {
                            "path": rel,
                            "code": "WORKSPACE_DELETE_CONFLICT",
                            "message": (
                                f"local deleted {rel} but remote "
                                "changed since last sync; remote "
                                "copy kept"
                            ),
                        }
                    )
                    hashes.pop(rel, None)
                    sizes.pop(rel, None)
                    mtimes.pop(rel, None)
                    pull_synthetic(rel, "upsert")
                    clear_push.append(rel)
                    continue
                # 双方都改：先冲突矩阵落远端冲突副本，再本地赢主路径。
                pull_synthetic(
                    rel, "upsert" if remote_exists else "delete"
                )
                if local_exists:
                    record_local(rel)
                    upload_queue.append(rel)
                    upload_meta[rel] = (
                        str(local_hash),
                        int(local_stat[rel]["size"]),
                    )
                clear_pull.append(rel)
                continue
            if local_changed:
                if local_exists:
                    record_local(rel)
                    upload_queue.append(rel)
                    upload_meta[rel] = (
                        str(local_hash),
                        int(local_stat[rel]["size"]),
                    )
                else:
                    row = indexed.get(rel)
                    if row is not None and not row.get("deleted"):
                        delete_records.append({"path": rel})
                    if remote_exists:
                        if not deletion_sync:
                            self._record_deferred_delete(
                                "push", rel, None, pending_push
                            )
                            result.ignored_deletes.append(rel)
                            continue
                        try:
                            remove_remote_file(
                                self.sandbox, self._remote_path(rel)
                            )
                        except Exception as exc:
                            self._record_failure(
                                result, "push", rel, op="delete",
                                seq=None, exc=exc,
                                label="reconcile delete",
                            )
                            continue
                        result.deleted_remote.append(rel)
                    hashes.pop(rel, None)
                    sizes.pop(rel, None)
                    mtimes.pop(rel, None)
                    clear_push.append(rel)
                    clear_pull.append(rel)
                continue
            # 远端独改：冲突矩阵下载/删本地。
            pull_synthetic(rel, "upsert" if remote_exists else "delete")
            clear_push.append(rel)

        if upload_queue:
            succeeded, failures = self._upload_many(sorted(upload_queue))
            for rel in succeeded:
                result.uploaded.append(rel)
                hashes[rel] = upload_meta[rel][0]
                sizes[rel] = upload_meta[rel][1]
                clear_push.append(rel)
                clear_pull.append(rel)
            self._align_remote_stat(succeeded, sizes, mtimes)
            for rel, exc in failures.items():
                self._record_failure(
                    result, "push", rel, op="upsert", seq=None,
                    exc=exc, label="reconcile push",
                )
        recorded_seqs: list[int] = []
        if upsert_records:
            recorded = self.store.record_upserts(
                self.owner_id,
                upsert_records,
                source_session_id=self._source(),
            )
            recorded_seqs.extend(int(row["seq"]) for row in recorded)
        if delete_records:
            recorded = self.store.record_deletes(
                self.owner_id,
                delete_records,
                source_session_id=self._source(),
            )
            recorded_seqs.extend(int(row["seq"]) for row in recorded)
        self._clear_pending("push", clear_push)
        self._clear_pending("pull", clear_pull)
        remote_cursor = None
        try:
            journal = read_journal(self.sandbox, self.workdir, 0, limit=1)
            if journal.get("exists"):
                remote_cursor = int(journal.get("max_seq") or 0)
        except Exception as exc:
            logger.warning(
                "[home_sync] reconcile journal probe failed: {}", exc
            )
        self._save_replica(
            hashes=hashes,
            complete=True,
            last_pushed_seq=self.store.home_version(self.owner_id),
            last_pulled_seq=max(recorded_seqs) if recorded_seqs else None,
            remote_cursor=remote_cursor,
            sizes=sizes,
            mtimes=mtimes,
        )
        if not result.pending_retry:
            clear_overflow(self.sandbox, self.workdir)
        result.warnings.append(f"reconciled ({reason})")
        self._prune_journal_best_effort()
        return result

    def _local_state(self, rel: str) -> tuple[str, Path, Optional[str]]:
        """本地状态：(kind, path, hash)。kind=missing/file/dir/symlink。"""
        path = self._local_path(rel)
        current = self.home_dir
        for segment in rel.split("/"):
            current = current / segment
            if current.is_symlink():
                return "symlink", path, None
        if path.is_dir():
            return "dir", path, None
        if not path.is_file():
            return "missing", path, None
        return "file", path, _sha256_file(path)

    def _existing_conflict_copy(
        self, rel: str, remote_hash: Optional[str]
    ) -> Optional[str]:
        """已有同内容冲突副本则复用（重跑幂等，不堆副本）。"""
        if not remote_hash:
            return None
        parent_rel, _, name = rel.rpartition("/")
        parent = (
            self.home_dir.joinpath(*parent_rel.split("/"))
            if parent_rel
            else self.home_dir
        )
        if not parent.is_dir():
            return None
        for candidate in sorted(parent.glob(f"{name}.conflict-*")):
            if candidate.is_file() and not candidate.is_symlink():
                if _sha256_file(candidate) == remote_hash:
                    return (
                        f"{parent_rel}/{candidate.name}"
                        if parent_rel
                        else candidate.name
                    )
        return None

    def _pull_one(
        self,
        result: SyncResult,
        *,
        rel: str,
        item: dict[str, Any],
        hashes: dict[str, str],
        sizes: dict[str, int],
        mtimes: dict[str, int],
        deletion_sync: bool,
        pending_map: dict[str, dict[str, Any]],
        upsert_records: list[dict[str, Any]],
        delete_records: list[dict[str, Any]],
        clear_pending: list[str],
        produced_paths: Optional[list[Path]],
    ) -> None:
        op = item.get("op")
        seq = item.get("seq")
        entry = item.get("entry") or {}
        if not _is_safe_remote_relative_path(rel) or not is_syncable(rel):
            result.warnings.append(
                f"skipped journal entry {rel!r}: outside sync scope"
            )
            clear_pending.append(rel)
            return
        baseline_hash = hashes.get(rel)
        kind, local_path, local_hash = self._local_state(rel)

        if op == "delete":
            if not deletion_sync:
                self._record_deferred_delete(
                    "pull", rel, seq, pending_map
                )
                result.ignored_deletes.append(rel)
                return
            if kind == "missing":
                row = self.store.get_file(self.owner_id, rel)
                if row and not row.get("deleted"):
                    delete_records.append({"path": rel})
                    result.deleted_local.append(rel)
                hashes.pop(rel, None)
                sizes.pop(rel, None)
                mtimes.pop(rel, None)
                clear_pending.append(rel)
                return
            if kind == "file" and (
                local_hash == baseline_hash
                or (baseline_hash is None and local_hash is None)
            ):
                local_path.unlink()
                parent = local_path.parent
                while parent != self.home_dir and parent.is_dir():
                    try:
                        parent.rmdir()
                    except OSError:
                        break
                    parent = parent.parent
                delete_records.append({"path": rel})
                result.deleted_local.append(rel)
                hashes.pop(rel, None)
                sizes.pop(rel, None)
                mtimes.pop(rel, None)
                clear_pending.append(rel)
                return
            # 本地已改（含基线无此文件但本地有）/目录/symlink：保留。
            result.conflicts.append(
                {
                    "path": rel,
                    "code": "WORKSPACE_DELETE_CONFLICT",
                    "message": (
                        f"remote deleted {rel} but local copy changed "
                        "since last sync; local copy kept"
                    ),
                }
            )
            clear_pending.append(rel)
            return

        if op != "upsert":
            result.warnings.append(
                f"skipped journal entry {rel!r}: unknown op {op!r}"
            )
            clear_pending.append(rel)
            return

        remote_size = entry.get("size")
        remote_hash = entry.get("hash")
        if item.get("entry") is None:
            # pending 重试：journal 条目已消费，按远端现状判定。
            try:
                remote_stat = stat_remote_files(
                    self.sandbox, self.remote_root, [rel]
                )
            except Exception as exc:
                self._record_failure(
                    result, "pull", rel, op="upsert", seq=seq,
                    exc=exc, label="pull",
                )
                return
            if rel not in remote_stat:
                result.warnings.append(
                    f"pull {rel}: remote file gone, pending dropped"
                )
                clear_pending.append(rel)
                return
            remote_size = remote_stat[rel][0]
            if remote_size <= MAX_SYNC_FILE_BYTES:
                try:
                    remote_hash = self._remote_hashes([rel]).get(rel)
                except Exception:
                    remote_hash = None
        if remote_size is not None and int(remote_size) > MAX_SYNC_FILE_BYTES:
            result.warnings.append(
                f"skipped oversized file {rel}: {int(remote_size)} bytes "
                f"over the {MAX_SYNC_FILE_BYTES // (1024 * 1024)}MB "
                "sync limit"
            )
            clear_pending.append(rel)
            return
        if kind == "file" and remote_hash and local_hash == remote_hash:
            # 自己 push 的回声 / 上轮已下载未推进游标：只对齐基线。
            hashes[rel] = remote_hash
            if remote_size is not None:
                sizes[rel] = int(remote_size)
            if entry.get("mtime_ns") is not None:
                mtimes[rel] = int(entry["mtime_ns"])
            row = self.store.get_file(self.owner_id, rel)
            if not row or row.get("deleted") or row.get("hash") != remote_hash:
                stat_result = local_path.stat()
                upsert_records.append(
                    {
                        "path": rel,
                        "size": stat_result.st_size,
                        "mtime_ns": stat_result.st_mtime_ns,
                        "hash": remote_hash,
                    }
                )
            clear_pending.append(rel)
            return
        local_crossed = (
            kind in ("dir", "symlink")
            or (kind == "missing" and baseline_hash is not None)
            or (kind == "file" and local_hash != baseline_hash)
        )
        if local_crossed:
            conflict_rel = self._existing_conflict_copy(rel, remote_hash)
            if conflict_rel is None:
                conflict_rel = next_conflict_rel(
                    rel,
                    lambda candidate: os.path.lexists(
                        self._local_path(candidate)
                    ),
                )
                try:
                    _, size, downloaded_hash = download_remote_file_to_path(
                        self.sandbox,
                        self._remote_path(rel),
                        self._local_path(conflict_rel),
                        expected_size=(
                            int(remote_size)
                            if remote_size is not None
                            else None
                        ),
                        expected_hash=remote_hash,
                        max_bytes=MAX_SYNC_FILE_BYTES,
                    )
                except Exception as exc:
                    self._record_failure(
                        result, "pull", rel, op="upsert", seq=seq,
                        exc=exc, label="pull",
                    )
                    return
                stat_result = self._local_path(conflict_rel).stat()
                upsert_records.append(
                    {
                        "path": conflict_rel,
                        "size": size,
                        "mtime_ns": stat_result.st_mtime_ns,
                        "hash": downloaded_hash,
                    }
                )
                if produced_paths is not None:
                    produced_paths.append(self._local_path(conflict_rel))
            if conflict_rel not in result.downloaded:
                result.downloaded.append(conflict_rel)
            result.conflicts.append(
                {
                    "path": rel,
                    "code": "WORKSPACE_WRITE_CONFLICT",
                    "message": (
                        f"remote and local both changed {rel} since "
                        f"last sync; remote copy saved to {conflict_rel}, "
                        "local copy kept"
                    ),
                    "conflictPath": conflict_rel,
                }
            )
            clear_pending.append(rel)
            return
        try:
            _, size, downloaded_hash = download_remote_file_to_path(
                self.sandbox,
                self._remote_path(rel),
                local_path,
                expected_size=(
                    int(remote_size) if remote_size is not None else None
                ),
                expected_hash=remote_hash,
                max_bytes=MAX_SYNC_FILE_BYTES,
            )
        except Exception as exc:
            self._record_failure(
                result, "pull", rel, op="upsert", seq=seq,
                exc=exc, label="pull",
            )
            return
        stat_result = local_path.stat()
        upsert_records.append(
            {
                "path": rel,
                "size": size,
                "mtime_ns": stat_result.st_mtime_ns,
                "hash": downloaded_hash,
            }
        )
        hashes[rel] = downloaded_hash
        sizes[rel] = int(size)
        if entry.get("mtime_ns") is not None:
            mtimes[rel] = int(entry["mtime_ns"])
        else:
            mtimes.pop(rel, None)
        result.downloaded.append(rel)
        if produced_paths is not None:
            produced_paths.append(local_path)
        clear_pending.append(rel)


def _last_exc() -> BaseException:
    import sys

    exc = sys.exc_info()[1]
    return exc if exc is not None else RuntimeError("upload failed")


__all__ = [
    "MAX_SYNC_FILE_BYTES",
    "SYSTEM_SKILLS_DIR_NAME",
    "HomeIdentity",
    "HomeMirror",
    "cleanup_system_skill_links",
    "ensure_remote_dirs",
    "extract_tmp_references",
    "link_system_skills",
    "owner_id_from_owner_key",
    "resolve_home_cwd",
    "require_home_identity",
    "resolve_home_identity",
    "system_skills_remote_dir",
]
