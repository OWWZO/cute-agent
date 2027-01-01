# -*- coding: utf-8 -*-
"""Home 文件直连传输（阶段3，5.8）：签名票、staging、原子落位与记账。

Java 只做决定与记账（runtime_resources、签票、确认核实），字节浏览器
直连本模块：票据是 HMAC 签名的 claims（owner/purpose/fileId/
homePath/size/exp），Python 校验后写 ``.cute/tmp/staging`` 暂存，
校验大小/魔数/哈希后原子 ``os.replace`` 落正式位置并追加
home_change（一文件恰好一条）。服务端生成物（CLI/生图/Canvas）
走内部 artifact 登记，幂等键 captureId+hash 防重试重复记账。

删除进回收站、重命名、外部写对账也收敛在这里：所有写路径最终
都经 HomeStore 记账，日志口径只有一份。
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import io
import json
import mimetypes
import os
import re
import shutil
import time
import uuid
import zipfile
from pathlib import Path
from typing import Any, Iterable, Optional

from cute_tool.util.internal_auth import get_shared_secret

from .config import HomeConfig
from .models import HomeError, HomeForbiddenError, HomeNotFoundError, HomePathError, HomeSemanticError
from .paths import HomeResolver, validate_owner_id
from .skill_threat import scan_directory
from .store import HomeStore
from .sync_scope import is_syncable

MAX_UPLOAD_BYTES = 500 * 1024 * 1024
# CodeMode 流式 artifact 登记声明上限的硬顶 300MiB（CodeMode 单文件
# 上限）；与用户上传票 MAX_UPLOAD_BYTES 分开，票据/预览路径不变，
# 未声明 maxBytes 的历史 artifact 登记仍按 MAX_UPLOAD_BYTES。
MAX_ARTIFACT_BYTES = 300 * 1024 * 1024
_TICKET_TTL_DEFAULT = 900
_SKILL_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")

# 魔数表：扩展名 -> 若干备选签名，每签名是一组 (偏移, 字节) 全命中。
# 只收签名稳定、不会误杀合法文件的格式；文本类（txt/md/json/csv）
# 无魔数不查，tar/heic 等签名不稳定的不收，避免误拒。
def _sig(*checks: tuple[int, bytes]) -> tuple[tuple[int, bytes], ...]:
    return checks


def _head(data: bytes) -> tuple[tuple[int, bytes], ...]:
    return ((0, data),)


_PK = _head(b"PK\x03\x04")
_RIFF = lambda form: _sig((0, b"RIFF"), (8, form))  # noqa: E731
_FTYP = lambda brand: _sig((4, b"ftyp" + brand))  # noqa: E731
_OLE = _head(b"\xd0\xcf\x11\xe0\xa1\xb1\x1a\xe1")
_MAGIC: dict[str, tuple[tuple[tuple[int, bytes], ...], ...]] = {
    ".png": (_head(b"\x89PNG\r\n\x1a\n"),),
    ".jpg": (_head(b"\xff\xd8\xff"),),
    ".jpeg": (_head(b"\xff\xd8\xff"),),
    ".gif": (_head(b"GIF87a"), _head(b"GIF89a")),
    ".webp": (_RIFF(b"WEBP"),),
    ".bmp": (_head(b"BM"),),
    ".ico": (_head(b"\x00\x00\x01\x00"),),
    ".tif": (_head(b"II*\x00"), _head(b"MM\x00*")),
    ".tiff": (_head(b"II*\x00"), _head(b"MM\x00*")),
    ".psd": (_head(b"8BPS"),),
    ".pdf": (_head(b"%PDF-"),),
    ".eps": (_head(b"%!PS"),),
    ".rtf": (_head(b"{\\rtf"),),
    ".zip": (_PK, _head(b"PK\x05\x06")),
    ".xlsx": (_PK,), ".docx": (_PK,), ".pptx": (_PK,),
    ".odt": (_PK,), ".ods": (_PK,), ".odp": (_PK,),
    ".epub": (_PK,), ".jar": (_PK,), ".apk": (_PK,),
    ".doc": (_OLE,), ".xls": (_OLE,), ".ppt": (_OLE,),
    ".gz": (_head(b"\x1f\x8b"),),
    ".bz2": (_head(b"BZh"),),
    ".xz": (_head(b"\xfd7zXZ\x00"),),
    ".7z": (_head(b"7z\xbc\xaf'\x1c"),),
    ".rar": (_head(b"Rar!\x1a\x07\x00"), _head(b"Rar!\x1a\x07\x01")),
    ".zst": (_head(b"\x28\xb5\x2f\xfd"),),
    ".mp4": (_FTYP(b"isom"), _FTYP(b"iso2"), _FTYP(b"mp41"),
             _FTYP(b"mp42"), _FTYP(b"avc1"), _FTYP(b"M4V "),
             _FTYP(b"dash")),
    ".mov": (_FTYP(b"qt  "),),
    ".m4a": (_FTYP(b"M4A "),),
    ".3gp": (_FTYP(b"3gp"),),
    ".avi": (_RIFF(b"AVI "),),
    ".wav": (_RIFF(b"WAVE"),),
    ".mkv": (_head(b"\x1aE\xdf\xa3"),),
    ".webm": (_head(b"\x1aE\xdf\xa3"),),
    ".mp3": (_head(b"ID3"), _head(b"\xff\xfb"), _head(b"\xff\xf3"),
             _head(b"\xff\xf2")),
    ".flac": (_head(b"fLaC"),),
    ".ogg": (_head(b"OggS"),),
    ".mid": (_head(b"MThd"),),
    ".midi": (_head(b"MThd"),),
    ".woff": (_head(b"wOFF"),),
    ".woff2": (_head(b"wOF2"),),
    ".ttf": (_head(b"\x00\x01\x00\x00"), _head(b"true")),
    ".otf": (_head(b"OTTO"),),
    ".wasm": (_head(b"\x00asm"),),
    ".class": (_head(b"\xca\xfe\xba\xbe"),),
    ".exe": (_head(b"MZ"),),
    ".dll": (_head(b"MZ"),),
    ".elf": (_head(b"\x7fELF"),),
    ".sqlite": (_head(b"SQLite format 3\x00"),),
    ".db": (_head(b"SQLite format 3\x00"),),
    ".parquet": (_head(b"PAR1"),),
    ".avro": (_head(b"Obj\x01"),),
}


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


def mint_ticket(claims: dict[str, Any], secret: Optional[str] = None) -> str:
    """签票（Java 同算法：base64url(json).hmac_sha256_hex）。"""
    resolved = (secret if secret is not None else get_shared_secret()).strip()
    if not resolved:
        raise HomeSemanticError("HOME_TRANSFER_NO_SECRET", "transfer secret is not configured", status_code=503)
    payload = dict(claims)
    payload.setdefault("v", 1)
    # 预览读票不过期（王指令）：preview/file_preview 不写 exp；
    # 上传与 download 保持 900s。Java HomeTransferTicket 同口径。
    if payload.get("kind") in ("preview", "file_preview"):
        payload.pop("exp", None)
    else:
        payload.setdefault("exp", int(time.time()) + _TICKET_TTL_DEFAULT)
    body = _b64url(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode())
    sig = hmac.new(resolved.encode(), body.encode(), hashlib.sha256).hexdigest()
    return f"{body}.{sig}"


def verify_ticket(ticket: str, *, kind: str, secret: Optional[str] = None,
                  require_owner: bool = True) -> dict[str, Any]:
    resolved = (secret if secret is not None else get_shared_secret()).strip()
    if not resolved:
        raise HomeSemanticError("HOME_TRANSFER_NO_SECRET", "transfer secret is not configured", status_code=503)
    try:
        body, sig = str(ticket).rsplit(".", 1)
    except ValueError:
        raise HomeSemanticError("HOME_TICKET_INVALID","invalid transfer ticket",status_code=403) from None
    expected = hmac.new(resolved.encode(), body.encode(), hashlib.sha256).hexdigest()
    if not hmac.compare_digest(expected, sig.strip().lower()):
        raise HomeSemanticError("HOME_TICKET_INVALID","invalid transfer ticket signature",status_code=403)
    try:
        claims = json.loads(base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)))
    except Exception:
        raise HomeSemanticError("HOME_TICKET_INVALID","invalid transfer ticket payload",status_code=403) from None
    if claims.get("kind") != kind:
        raise HomeSemanticError("HOME_TICKET_INVALID","transfer ticket kind mismatch",status_code=403)
    # 预览读票不过期：无 exp 的新票与带旧 exp 的历史票都放行；
    # 其余 kind 缺 exp 视为过期拒绝。
    if kind not in ("preview", "file_preview") and int(claims.get("exp") or 0) < int(time.time()):
        raise HomeSemanticError("HOME_TICKET_EXPIRED","transfer ticket expired",status_code=403)
    if require_owner:
        validate_owner_id(claims.get("ownerId"))
    return claims


FILE_TICKET_KINDS = ("file_preview", "file_download")


def mint_file_access_ticket(kind: str, request_id: str, file_name: str,
                            secret: Optional[str] = None) -> str:
    """旧 file_tool 预览/下载签名票：绑 kind/requestId/fileName；preview 不过期，download 带 exp。

    Python 生成的 preview/download URL 一律带此票（见
    db/file_table_op）；无票直读在 api/file_manage 拒绝。预览票
    不过期可复用（刷新/Range/304 需要），不是一次性票。
    """
    if kind not in FILE_TICKET_KINDS:
        raise ValueError(f"unknown file ticket kind: {kind}")
    return mint_ticket(
        {"kind": kind, "requestId": str(request_id),
         "fileName": str(file_name).replace("\\", "/").strip("/")},
        secret)


def verify_file_access_ticket(ticket: str, *, kind: str, request_id: str,
                              file_name: str) -> dict[str, Any]:
    """校验 file_tool 票并核对绑定：requestId 必须一致，文件名须
    精确命中；preview 额外放行同目录子资源（HTML 预览引用的
    assets 由浏览器按相对路径请求、带不上新票），download 只认
    精确文件。"""
    claims = verify_ticket(ticket, kind=kind, require_owner=False)
    requested = str(file_name).replace("\\", "/").strip("/")
    bound = str(claims.get("fileName") or "")
    if str(claims.get("requestId") or "") != str(request_id):
        raise HomeSemanticError(
            "HOME_TICKET_INVALID", "file ticket request mismatch",
            status_code=403)
    if requested == bound:
        return claims
    bound_dir = bound.rsplit("/", 1)[0] if "/" in bound else ""
    if kind == "file_preview" and bound_dir and (
            requested.startswith(bound_dir + "/")):
        return claims
    raise HomeSemanticError(
        "HOME_TICKET_INVALID", "file ticket path mismatch",
        status_code=403)


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _check_magic(path: Path, name: str) -> None:
    suffix = Path(name).suffix.lower()
    signatures = _MAGIC.get(suffix)
    if not signatures:
        return
    with path.open("rb") as handle:
        head = handle.read(32)
    matched = any(
        all(head[offset:offset + len(data)] == data
            for offset, data in signature)
        for signature in signatures)
    if not matched:
        raise HomeSemanticError("HOME_UPLOAD_MAGIC_MISMATCH", f"file content does not match extension {suffix}", status_code=422)


def _extract_meta(path: Path, name: str) -> dict[str, Any]:
    """确认核实回 Java 的元数据：xlsx 工作表、PDF 页数（尽力而为）。"""
    meta: dict[str, Any] = {}
    suffix = Path(name).suffix.lower()
    try:
        if suffix in (".xlsx", ".docx", ".pptx", ".zip"):
            with zipfile.ZipFile(path) as archive:
                names = archive.namelist()
            meta["zipEntries"] = len(names)
            sheets = [n for n in names if n.startswith("xl/worksheets/sheet")]
            if sheets:
                meta["sheetCount"] = len(sheets)
        elif suffix == ".pdf" and path.stat().st_size <= 8 * 1024 * 1024:
            # 页数是尽力而为元数据：大 PDF 全量扫描拖慢 confirm，
            # 超 8MiB 跳过。流式计数不全量进内存；末尾 11 字节留到下一轮，
            # 防标记跨 chunk 断开也不重复计数。
            pages = pages_root = 0
            tail = b""
            with path.open("rb") as handle:
                for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                    data = tail + chunk
                    pages += data[:-11].count(b"/Type /Page")
                    pages_root += data[:-11].count(b"/Type /Pages")
                    tail = data[-11:]
            pages += tail.count(b"/Type /Page")
            pages_root += tail.count(b"/Type /Pages")
            meta["pageCount"] = max(1, pages - pages_root)
    except Exception:
        pass
    return meta


class StagingWriter:
    """限长 staging 写手：逐 chunk 落盘，超限删残片抛 413。"""

    def __init__(self, staged: Path, max_bytes: int):
        self.staged = staged
        self.max_bytes = max_bytes
        self.total = 0
        self._handle = staged.open("wb")

    def write(self, chunk: bytes) -> None:
        if not chunk:
            return
        self.total += len(chunk)
        if self.total > self.max_bytes:
            self.abort()
            raise HomeSemanticError(
                "HOME_UPLOAD_TOO_LARGE",
                f"file exceeds {self.max_bytes} bytes limit",
                status_code=413)
        self._handle.write(chunk)

    def finish(self) -> tuple[Path, int]:
        self._handle.close()
        return self.staged, self.total

    def abort(self) -> None:
        try:
            self._handle.close()
        finally:
            self.staged.unlink(missing_ok=True)



def materialize_legacy_output(owner_id: str, logical: str, target: Path,
                              store: HomeStore) -> bool:
    """存量 output/ 产物自愈迁移：旧会话文件只在 skilloutput/
    {session}/output/ 与 file_db_dir/{session}/，未进新 Home。
    workspace/output/<rel> 缺失时唯一匹配（同内容多副本算一个）
    才复制进 Home 并记账；多份不同内容不猜。"""
    prefix = "workspace/output/"
    if target.is_file() or not logical.startswith(prefix):
        return target.is_file()
    rel = logical[len(prefix):]
    if not rel or ".." in rel.split("/"):
        return False
    roots = []
    skill_root = Path(os.getenv("CUTE_LEGACY_SKILLOUTPUT_ROOT", "skilloutput"))
    file_root = Path(os.getenv("FILE_SAVE_PATH", "file_db_dir"))
    candidates = list(skill_root.glob(f"*/output/{rel}"))
    if "/" not in rel:
        candidates += list(file_root.glob(f"*/{rel}"))
    by_hash: dict[str, Path] = {}
    for cand in candidates:
        if cand.is_file():
            by_hash.setdefault(_sha256_file(cand), cand)
    if len(by_hash) != 1:
        return False
    file_hash, source = next(iter(by_hash.items()))
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".legacy-tmp")
    shutil.copyfile(source, tmp)
    os.replace(tmp, target)
    stat = target.stat()
    store.record_upsert(owner_id, logical, size=stat.st_size,
                        mtime_ns=stat.st_mtime_ns, file_hash=file_hash)
    return True

class HomeTransferService:
    def __init__(self, config: HomeConfig):
        self.config = config
        self.resolver = HomeResolver.from_config(config)
        self.store = HomeStore(config.db_path)

    @classmethod
    def from_env(cls) -> "HomeTransferService":
        return cls(HomeConfig.from_env())

    def close(self) -> None:
        self.store.close()

    # ---- 落位与记账 ------------------------------------------------
    def _home_dir(self, owner_id: str) -> Path:
        home = self.resolver.home_dir(owner_id)
        home.mkdir(parents=True, exist_ok=True)
        return home

    def _resolve_write(self, owner_id: str, home_path: str) -> tuple[str, Path]:
        resolved = self.resolver.resolve(owner_id, home_path, None)
        if resolved.readonly or resolved.source != "home":
            raise HomeForbiddenError(f"path is readonly: {home_path}")
        if not resolved.logical_path:
            raise HomePathError("homePath must not be empty")
        return resolved.logical_path, resolved.absolute_path

    def _place_and_record(
        self, owner_id: str, logical: str, target: Path, staged: Path,
        *, session_id: Optional[str], expected_hash: Optional[str] = None,
        if_absent: bool = False,
    ) -> dict[str, Any]:
        """原子落位 + 恰好一条 upsert 日志；同哈希重放不重复记账。

        if_absent（第二批 RunSql 等不覆盖语义）：目标已存在且内容
        不同回 409 HOME_ARTIFACT_EXISTS 不静默覆盖，同哈希重放仍成功；
        调用方换名重试。检查与落位同临界区语义靠单 worker 串行请求，
        并发双写仍由 os.replace 原子裁决不产生半成品。"""
        file_hash = _sha256_file(staged)
        if expected_hash and expected_hash.lower() != file_hash:
            staged.unlink(missing_ok=True)
            raise HomeSemanticError("HOME_UPLOAD_HASH_MISMATCH", "hash mismatch", status_code=422)
        existing = self.store.get_file(owner_id, logical)
        if (
            target.is_file() and existing and not existing.get("deleted")
            and existing.get("hash") == file_hash
            and _sha256_file(target) == file_hash
        ):
            staged.unlink(missing_ok=True)
            return self._result(owner_id, logical, target, file_hash, existing, replay=True)
        if if_absent and target.exists():
            staged.unlink(missing_ok=True)
            raise HomeSemanticError(
                "HOME_ARTIFACT_EXISTS",
                f"artifact already exists: {logical}", status_code=409)
        target.parent.mkdir(parents=True, exist_ok=True)
        os.replace(staged, target)
        stat = target.stat()
        record = self.store.record_upsert(
            owner_id, logical, size=stat.st_size, mtime_ns=stat.st_mtime_ns,
            file_hash=file_hash, source_session_id=session_id,
        )
        return self._result(owner_id, logical, target, file_hash, record, replay=False)

    @staticmethod
    def _result(owner_id, logical, target, file_hash, record, *, replay):
        stat = target.stat()
        return {
            "ownerId": owner_id, "homePath": logical, "path": logical,
            "name": target.name, "size": stat.st_size, "hash": file_hash,
            "version": record.get("version"), "homeVersion": record.get("seq"),
            "mimeType": mimetypes.guess_type(target.name)[0],
            "idempotentReplay": replay,
        }

    def open_staging(self, owner_id: str, label: str,
                     *, max_bytes: int = MAX_UPLOAD_BYTES) -> "StagingWriter":
        """开一个限长 staging 写手：路由层流式接收逐 chunk 写入，
        超限立即抛 413 并删残片，body 不全量进内存。"""
        staging = self._home_dir(owner_id) / ".cute" / "tmp" / "staging"
        staging.mkdir(parents=True, exist_ok=True)
        safe_id = re.sub(r"[^A-Za-z0-9_-]", "_", str(label))[:80] or "upload"
        staged = staging / f"{safe_id}-{uuid.uuid4().hex[:12]}.part"
        return StagingWriter(staged, max_bytes)

    def _stage_stream(self, owner_id: str, file_id: str, chunks: Iterable[bytes],
                      *, max_bytes: int = MAX_UPLOAD_BYTES) -> tuple[Path, int]:
        writer = self.open_staging(owner_id, file_id, max_bytes=max_bytes)
        try:
            for chunk in chunks:
                writer.write(chunk)
        except BaseException:
            writer.abort()
            raise
        return writer.finish()

    # ---- 票据一次性消费 ------------------------------------------------
    def claim_upload_ticket(self, claims: dict[str, Any]) -> str:
        """消费上传票（落 SQLite，防重启/并发重放），返回 ownerId。

        票绑 fileId/owner/purpose/homePath/size/exp（签名 claims）；
        消费键是 (owner, fileId)：二次 PUT、confirm 后重放、同
        fileId 重签票都 409。先消费后接收：校验失败/中断也烧票，
        前端须重新向 Java 申请新票（新 fileId），不得重试旧票。
        预览票不走这里：可复用至过期，保刷新/Range/304。
        """
        owner_id = validate_owner_id(claims.get("ownerId"))
        file_id = str(claims.get("fileId") or "").strip()
        if not file_id:
            raise HomeSemanticError(
                "HOME_TICKET_INVALID", "upload ticket missing fileId",
                status_code=403)
        declared = claims.get("size")
        size = None
        if declared is not None:
            try:
                size = int(declared)
            except (TypeError, ValueError):
                raise HomeSemanticError(
                    "HOME_TICKET_INVALID", "upload ticket size invalid",
                    status_code=403) from None
            if size < 0 or size > MAX_UPLOAD_BYTES:
                raise HomeSemanticError(
                    "HOME_UPLOAD_TOO_LARGE", "file exceeds 500MB limit",
                    status_code=413)
        claimed = self.store.claim_upload_ticket(
            owner_id, file_id,
            purpose=str(claims.get("purpose") or "attachment"),
            home_path=str(claims.get("homePath") or ""),
            size=size,
            exp=int(claims.get("exp") or 0) or None)
        if not claimed:
            raise HomeSemanticError(
                "HOME_TICKET_CONSUMED",
                "upload ticket already consumed; apply for a new ticket",
                status_code=409)
        # 顺手清该 owner 的 staging 孤儿（>2h 必为中断残留）。
        try:
            self.cleanup_staging(owner_id)
        except Exception:
            pass
        return owner_id

    @staticmethod
    def upload_limit(claims: dict[str, Any]) -> int:
        """流式接收上限：票面 size 优先，否则 500MB。"""
        declared = claims.get("size")
        if declared is None:
            return MAX_UPLOAD_BYTES
        try:
            return max(0, min(int(declared), MAX_UPLOAD_BYTES))
        except (TypeError, ValueError):
            return MAX_UPLOAD_BYTES  # 非法 size 由 claim 阶段 403

    # ---- 浏览器直传 --------------------------------------------------
    def accept_upload(self, claims: dict[str, Any], chunks: Iterable[bytes],
                      *, ticket_claimed: bool = False) -> dict[str, Any]:
        owner_id = (validate_owner_id(claims.get("ownerId"))
                    if ticket_claimed else self.claim_upload_ticket(claims))
        staged, total = self._stage_stream(
            owner_id, str(claims.get("fileId") or "upload"), chunks,
            max_bytes=self.upload_limit(claims))
        return self.accept_upload_staged(claims, staged, total)

    def accept_upload_staged(self, claims: dict[str, Any], staged: Path,
                             total: int) -> dict[str, Any]:
        """已消费票 + 已流式落 staging 后的校验落位（路由层入口）。"""
        owner_id = validate_owner_id(claims.get("ownerId"))
        purpose = str(claims.get("purpose") or "attachment")
        name = str(claims.get("name") or "file")
        declared = claims.get("size")
        try:
            if declared is not None and int(declared) != total:
                raise HomeSemanticError("HOME_UPLOAD_SIZE_MISMATCH", f"size mismatch: declared {declared}, actual {total}", status_code=422)
            _check_magic(staged, name)
            if purpose == "skill-parse":
                result = self.parse_skill_package_staged(owner_id, staged)
                result.update({"fileId": claims.get("fileId"), "purpose": purpose})
                return result
            if purpose == "skill":
                return self._install_skill(owner_id, staged, claims)
            logical, target = self._resolve_write(owner_id, str(claims.get("homePath") or ""))
            result = self._place_and_record(
                owner_id, logical, target, staged,
                session_id=claims.get("sessionId"),
                expected_hash=claims.get("hash"),
            )
            result.update({
                "fileId": claims.get("fileId"), "purpose": purpose,
                "meta": _extract_meta(target, name),
            })
            return result
        finally:
            staged.unlink(missing_ok=True)

    @staticmethod
    def _extract_skill_package(staged: Path, extract_root: Path) -> None:
        """解压前校验 zip slip/符号链接/压缩炸弹，全过才落 staging。"""
        with zipfile.ZipFile(staged) as archive:
            infos = archive.infolist()
            total = sum(i.file_size for i in infos)
            if total > MAX_UPLOAD_BYTES or len(infos) > 10000:
                raise HomeSemanticError("HOME_SKILL_TOO_LARGE", "skill package too large", status_code=413)
            for info in infos:
                entry = info.filename.replace("\\", "/")
                if entry.startswith("/") or ".." in entry.split("/"):
                    raise HomeSemanticError("HOME_SKILL_ZIP_SLIP", f"zip slip entry: {entry}", status_code=422)
                if (info.external_attr >> 16) & 0o170000 == 0o120000:
                    raise HomeSemanticError("HOME_SKILL_SYMLINK", "symlink in skill package", status_code=422)
                if info.compress_size and info.file_size / max(1, info.compress_size) > 200:
                    raise HomeSemanticError("HOME_SKILL_ZIP_BOMB", "zip bomb ratio", status_code=422)
            archive.extractall(extract_root)

    def _install_skill(self, owner_id: str, staged: Path, claims) -> dict[str, Any]:
        """Skill zip：结构校验与威胁扫描（BLOCK 拒绝）后原子装进 skills/<name>/。"""
        home = self._home_dir(owner_id)
        extract_root = home / ".cute" / "tmp" / "staging" / f"skill-{int(time.time()*1000)}"
        extract_root.mkdir(parents=True, exist_ok=True)
        try:
            self._extract_skill_package(staged, extract_root)
            skill_md = next(extract_root.rglob("SKILL.md"), None)
            if skill_md is None:
                raise HomeSemanticError("HOME_SKILL_NO_MANIFEST", "SKILL.md not found in package", status_code=422)
            source_dir = skill_md.parent
            name = self._skill_name(skill_md) or source_dir.name
            if not _SKILL_NAME_RE.fullmatch(name):
                raise HomeSemanticError("HOME_SKILL_BAD_NAME", f"invalid skill name: {name}", status_code=422)
            # 威胁扫描必须在旧目录移入回收站之前：BLOCK 拒绝时
            # 不安装、不动已有同名 skill（口径见 skill_threat）。
            findings = scan_directory(source_dir)
            blockers = [f for f in findings if f["severity"] == "BLOCK"]
            warnings = [f for f in findings if f["severity"] == "WARN"]
            if blockers:
                rule_ids = list(dict.fromkeys(f["ruleId"] for f in blockers))
                raise HomeSemanticError(
                    "HOME_SKILL_THREAT_BLOCKED",
                    f"skill threat scan blocked: {', '.join(rule_ids)}",
                    status_code=422,
                    details={"findings": blockers, "warnings": warnings},
                )
            target_dir = home / "skills" / name
            if target_dir.exists():
                trash = home / ".cute" / "trash" / f"skill-{name}-{int(time.time())}"
                trash.parent.mkdir(parents=True, exist_ok=True)
                shutil.move(str(target_dir), str(trash))
                for old in trash.rglob("*"):
                    if old.is_file():
                        rel = f"skills/{name}/" + old.relative_to(trash).as_posix()
                        self.store.record_delete(owner_id, rel, source_session_id=claims.get("sessionId"))
            target_dir.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(source_dir), str(target_dir))
            files = []
            for path in sorted(target_dir.rglob("*")):
                if path.is_file() and not path.is_symlink():
                    logical = path.relative_to(home).as_posix()
                    stat = path.stat()
                    record = self.store.record_upsert(
                        owner_id, logical, size=stat.st_size,
                        mtime_ns=stat.st_mtime_ns, file_hash=_sha256_file(path),
                        source_session_id=claims.get("sessionId"),
                    )
                    files.append({"homePath": logical, "version": record.get("version")})
            return {
                "fileId": claims.get("fileId"), "purpose": "skill",
                "skillName": name, "homePath": f"skills/{name}",
                "path": f"skills/{name}", "files": files,
                "size": staged.stat().st_size if staged.exists() else None,
                "hash": _sha256_file(target_dir / "SKILL.md"),
                "meta": {"skillName": name, "fileCount": len(files),
                         "warnings": warnings},
            }
        finally:
            shutil.rmtree(extract_root, ignore_errors=True)

    @staticmethod
    def _skill_name(skill_md: Path) -> Optional[str]:
        try:
            text = skill_md.read_text(encoding="utf-8", errors="ignore")[:4000]
        except OSError:
            return None
        match = re.search(r"(?m)^name:\s*[\"']?([A-Za-z0-9_-]+)", text)
        return match.group(1) if match else None

    def parse_skill_package(self, owner_id: str, chunks: Iterable[bytes]) -> dict[str, Any]:
        staged, _ = self._stage_stream(owner_id, "parse-package", chunks)
        try:
            return self.parse_skill_package_staged(owner_id, staged)
        finally:
            staged.unlink(missing_ok=True)

    def parse_skill_package_staged(self, owner_id: str, staged: Path) -> dict[str, Any]:
        """parse-package：直传 Python 解析预览，不落 Home、不记账。

        同样做威胁扫描但不拒绝：BLOCK 只以 blocked/blockers 标记
        告知，真正拒绝发生在安装（_install_skill）；zip slip/符号
        链接/压缩炸弹等结构校验仍拒绝。staged 由调用方清理。
        """
        home = self._home_dir(owner_id)
        extract_root = (home / ".cute" / "tmp" / "staging"
                        / f"skill-parse-{time.time_ns()}")
        extract_root.mkdir(parents=True, exist_ok=True)
        try:
            _check_magic(staged, "package.zip")
            with zipfile.ZipFile(staged) as archive:
                names = archive.namelist()
            self._extract_skill_package(staged, extract_root)
            skill_md = next(extract_root.rglob("SKILL.md"), None)
            if skill_md is None:
                raise HomeSemanticError("HOME_SKILL_NO_MANIFEST", "SKILL.md not found", status_code=422)
            text = skill_md.read_text(encoding="utf-8", errors="ignore")
            findings = scan_directory(skill_md.parent)
            blockers = [f for f in findings if f["severity"] == "BLOCK"]
            warnings = [f for f in findings if f["severity"] == "WARN"]
            name_match = re.search(r"(?m)^name:\s*[\"']?([A-Za-z0-9_-]+)", text)
            desc_match = re.search(r"(?m)^description:\s*(.+)$", text)
            return {
                "name": name_match.group(1) if name_match else None,
                "description": desc_match.group(1).strip() if desc_match else None,
                "files": names, "fileCount": len(names),
                "warnings": warnings, "blockers": blockers,
                "blocked": bool(blockers),
            }
        finally:
            shutil.rmtree(extract_root, ignore_errors=True)

    # ---- 服务端生成物登记 --------------------------------------------
    def register_artifact(self, owner_id: str, home_path: str, chunks: Iterable[bytes],
                          *, capture_id: str, session_id: Optional[str] = None,
                          expected_hash: Optional[str] = None,
                          max_bytes: int = MAX_UPLOAD_BYTES,
                          if_absent: bool = False) -> dict[str, Any]:
        owner_id = validate_owner_id(owner_id)
        staged, _ = self._stage_stream(
            owner_id, capture_id, chunks,
            max_bytes=max(0, min(int(max_bytes), MAX_UPLOAD_BYTES)))
        return self.register_artifact_staged(
            owner_id, home_path, staged, capture_id=capture_id,
            session_id=session_id, expected_hash=expected_hash,
            if_absent=if_absent)

    def register_artifact_staged(self, owner_id: str, home_path: str,
                                 staged: Path, *, capture_id: str,
                                 session_id: Optional[str] = None,
                                 expected_hash: Optional[str] = None,
                                 if_absent: bool = False) -> dict[str, Any]:
        owner_id = validate_owner_id(owner_id)
        logical, target = self._resolve_write(owner_id, home_path)
        idem_key = f"artifact:{capture_id}:{expected_hash or ''}:{logical}"
        try:
            prior = self.store.get_idempotency(owner_id, idem_key)
            if prior and target.is_file():
                result = dict(prior["result"])
                result["idempotentReplay"] = True
                return result
            _check_magic(staged, target.name)
            result = self._place_and_record(
                owner_id, logical, target, staged,
                session_id=session_id, expected_hash=expected_hash,
                if_absent=if_absent,
            )
            self.store.record_idempotency(
                owner_id, idem_key, op="artifact", path=logical, result=result)
            return result
        finally:
            staged.unlink(missing_ok=True)

    # ---- 核实 / 预览 ---------------------------------------------------
    def verify(self, owner_id: str, home_path: str,
               expected_hash: Optional[str] = None) -> dict[str, Any]:
        """Java 确认核实：索引与磁盘双查，不信前端。"""
        logical, target = self._resolve_write(owner_id, home_path)
        if not target.is_file():
            return {"exists": False, "homePath": logical, "verified": False}
        stat = target.stat()
        index = self.store.get_file(owner_id, logical)
        # 登记落位时已对 staged 字节算哈希、原子替换后记
        # size/mtime_ns 入索引；stat 与索引全等即文件未被外部
        # 改写，信任登记哈希免全量回读（大文件 confirm 瓶颈）。
        # 任一不等（外部改写/索引缺失）回落全量哈希核实，
        # expected_hash 仍须与登记哈希一致才 verified。
        if (index and not index.get("deleted") and index.get("hash")
                and index.get("size") == stat.st_size
                and index.get("mtime_ns") == stat.st_mtime_ns):
            file_hash = index["hash"]
        else:
            file_hash = _sha256_file(target)
        verified = bool(index and not index.get("deleted")
                        and index.get("hash") == file_hash
                        and index.get("size") == stat.st_size
                        and (not expected_hash or expected_hash.lower() == file_hash))
        return {
            "exists": True, "verified": verified, "homePath": logical,
            "size": stat.st_size, "hash": file_hash,
            "version": index.get("version") if index else None,
            "homeVersion": self.store.home_version(owner_id),
            "meta": _extract_meta(target, target.name),
        }

    def preview_target(self, claims: dict[str, Any]) -> tuple[Path, str, Optional[str]]:
        owner_id = validate_owner_id(claims.get("ownerId"))
        resolved = self.resolver.resolve(owner_id, str(claims.get("homePath") or ""), None)
        materialize_legacy_output(owner_id, resolved.logical_path,
                                  resolved.absolute_path, self.store)
        if not resolved.absolute_path.is_file():
            raise HomeNotFoundError(f"file not found: {claims.get('homePath')}")
        index = self.store.get_file(owner_id, resolved.logical_path)
        return resolved.absolute_path, resolved.logical_path, (
            index.get("hash") if index else None)

    # ---- 删除 / 重命名 / 对账 ------------------------------------------
    def delete(self, owner_id: str, home_path: str,
               session_id: Optional[str] = None) -> dict[str, Any]:
        logical, target = self._resolve_write(owner_id, home_path)
        if not target.exists():
            raise HomeNotFoundError(f"file not found: {home_path}")
        home = self._home_dir(owner_id)
        trash = home / ".cute" / "trash" / f"{int(time.time()*1000)}-{target.name}"
        trash.parent.mkdir(parents=True, exist_ok=True)
        is_dir = target.is_dir()
        files = [p for p in target.rglob("*") if p.is_file()] if is_dir else [target]
        rels = [p.relative_to(home).as_posix() for p in files]
        shutil.move(str(target), str(trash))
        records = [self.store.record_delete(owner_id, rel, source_session_id=session_id)
                   for rel in rels]
        return {"homePath": logical, "deleted": rels, "trashPath": trash.name,
                "homeVersion": records[-1]["seq"] if records else self.store.home_version(owner_id)}

    def move(self, owner_id: str, home_path: str, dest_path: str,
             session_id: Optional[str] = None) -> dict[str, Any]:
        logical, target = self._resolve_write(owner_id, home_path)
        dest_logical, dest = self._resolve_write(owner_id, dest_path)
        if not target.exists():
            raise HomeNotFoundError(f"file not found: {home_path}")
        if dest.exists():
            raise HomeSemanticError("HOME_MOVE_EXISTS", f"destination exists: {dest_path}", status_code=409)
        home = self._home_dir(owner_id)
        is_dir = target.is_dir()
        files = [p for p in target.rglob("*") if p.is_file()] if is_dir else [target]
        pairs = [(p.relative_to(home).as_posix(),
                  dest_logical + "/" + p.relative_to(target).as_posix() if is_dir else dest_logical,
                  p) for p in files]
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(target), str(dest))
        for old_rel, new_rel, _ in pairs:
            self.store.record_delete(owner_id, old_rel, source_session_id=session_id)
            new_abs = home / new_rel
            stat = new_abs.stat()
            self.store.record_upsert(
                owner_id, new_rel, size=stat.st_size, mtime_ns=stat.st_mtime_ns,
                file_hash=_sha256_file(new_abs), source_session_id=session_id)
        return {"homePath": dest_logical, "movedFrom": logical,
                "homeVersion": self.store.home_version(owner_id)}

    def reconcile(self, owner_id: str, session_id: Optional[str] = None) -> dict[str, Any]:
        """外部写对账：磁盘 vs 索引 diff，新增/修改/删除各记一条日志。

        重命名表现为 delete+upsert 两条（与 move 同口径）。只扫同步
        范围内文件；staging/trash/tmp 不记账。
        """
        home = self._home_dir(owner_id)
        disk: dict[str, Path] = {}
        for path in home.rglob("*"):
            if path.is_file() and not path.is_symlink():
                rel = path.relative_to(home).as_posix()
                if is_syncable(rel):
                    disk[rel] = path
        indexed = {row["path"]: row for row in self.store.list_files(owner_id)
                   if not row.get("deleted")}
        added, modified, deleted = [], [], []
        for rel, path in sorted(disk.items()):
            stat = path.stat()
            row = indexed.get(rel)
            if row is None:
                file_hash = _sha256_file(path)
                self.store.record_upsert(owner_id, rel, size=stat.st_size,
                                         mtime_ns=stat.st_mtime_ns, file_hash=file_hash,
                                         source_session_id=session_id)
                added.append(rel)
            elif row.get("size") != stat.st_size or row.get("mtime_ns") != stat.st_mtime_ns:
                file_hash = _sha256_file(path)
                if file_hash != row.get("hash"):
                    self.store.record_upsert(owner_id, rel, size=stat.st_size,
                                             mtime_ns=stat.st_mtime_ns, file_hash=file_hash,
                                             source_session_id=session_id)
                    modified.append(rel)
        for rel in sorted(set(indexed) - set(disk)):
            if is_syncable(rel):
                self.store.record_delete(owner_id, rel, source_session_id=session_id)
                deleted.append(rel)
        return {"added": added, "modified": modified, "deleted": deleted,
                "homeVersion": self.store.home_version(owner_id)}

    def parse_csv(self, owner_id: str, home_path: str, cwd=None,
                  delimiter: str = ",", max_rows: int = 100000,
                  max_columns: int = 1000) -> dict[str, Any]:
        """CSV 解析在 Python，只回 rows（CodeMode 5.10）。"""
        import csv as _csv
        logical, target = self._resolve_write(owner_id, home_path)
        if not target.is_file():
            raise HomeError("HOME_NOT_FOUND", "file not found", status=404)
        # 流式逐行解析：只读到 max_rows+1 行就停，不整文件进内存
        # （单行/单单元格本身过大仍按行驻留，属结构化返回的固有代价）。
        rows_raw = []
        with target.open("r", encoding="utf-8-sig", errors="replace",
                         newline="") as handle:
            reader = _csv.reader(handle, delimiter=(delimiter or ",")[:1])
            for row in reader:
                rows_raw.append(row[:max_columns])
                if len(rows_raw) > max_rows + 1:
                    break
        if not rows_raw:
            return {"path": logical, "columns": [], "rows": [], "rowCount": 0}
        columns = rows_raw[0]
        rows = [dict(zip(columns, r + [""] * (len(columns) - len(r))))
                for r in rows_raw[1:max_rows + 1]]
        return {"path": logical, "columns": columns, "rows": rows,
                "rowCount": len(rows)}

    def cleanup_staging(self, owner_id: str, *, older_than_seconds: int = 7200) -> int:
        """清 staging 孤儿：整个 .cute/tmp 树（不只 staging 子目录），
        超龄文件/目录递归删、空目录顺手收，竞态消失的条目不报错。

        默认 2 小时：上传票 TTL 15 分钟，超 2 小时的 .part/解压
        目录必为中断残留；进行中的上传不会被误删。回收站
        （.cute/trash）不在清理范围，保留期另行决定。
        """
        tmp = self._home_dir(owner_id) / ".cute" / "tmp"
        if not tmp.is_dir():
            return 0
        cutoff = time.time() - older_than_seconds
        removed = 0
        # 先快照超龄集合再删：删子文件会刷新父目录 mtime，
        # 边删边查会把超龄目录误判成新鲜。
        entries = []
        for path in tmp.rglob("*"):
            try:
                entries.append((path, path.stat().st_mtime < cutoff))
            except OSError:
                continue
        # 自底向上：先删超龄文件，再删超龄且已空的目录。
        for path, stale in sorted(entries,
                                  key=lambda e: len(e[0].parts),
                                  reverse=True):
            try:
                if path.is_dir() and not path.is_symlink():
                    # 只删超龄且已空的目录：新鲜空目录可能是并发
                    # 请求刚建的解压根，不能误删。
                    if stale:
                        path.rmdir()
                        removed += 1
                elif stale:
                    path.unlink(missing_ok=True)
                    removed += 1
            except OSError:
                continue
        return removed

    # ---- 用户技能元数据 --------------------------------------------------
    def list_skills(self, owner_id: str) -> list[dict[str, Any]]:
        home = self._home_dir(owner_id)
        skills = []
        roots = [(home / "skills", "home"), (self.config.system_skill_root, "system")]
        seen: set[str] = set()
        for root, source in roots:
            if not root.is_dir():
                continue
            for skill_md in sorted(root.glob("*/SKILL.md")):
                name = self._skill_name(skill_md) or skill_md.parent.name
                if name in seen:
                    continue
                seen.add(name)
                text = skill_md.read_text(encoding="utf-8", errors="ignore")
                desc = re.search(r"(?m)^description:\s*(.+)$", text)
                skills.append({
                    "name": name, "source": source,
                    "description": desc.group(1).strip() if desc else None,
                    "homePath": f"skills/{skill_md.parent.name}/SKILL.md",
                })
        return skills

    def read_skill(self, owner_id: str, name: str) -> dict[str, Any]:
        if not _SKILL_NAME_RE.fullmatch(name or ""):
            raise HomePathError(f"invalid skill name: {name}")
        resolved = self.resolver.resolve(owner_id, f"skills/{name}/SKILL.md", None)
        if not resolved.absolute_path.is_file():
            raise HomeNotFoundError(f"skill not found: {name}")
        return {
            "name": name, "source": resolved.source,
            "homePath": resolved.logical_path,
            "content": resolved.absolute_path.read_text(encoding="utf-8", errors="ignore"),
        }
