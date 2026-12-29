# -*- coding: utf-8 -*-
"""Home 文件直连传输（阶段3，5.8）：签名票、staging、原子落位与记账。

Java 只做决定与记账（file_record、签票、确认核实），字节浏览器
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
_TICKET_TTL_DEFAULT = 900
_SKILL_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")

_MAGIC: dict[str, tuple[bytes, ...]] = {
    ".png": (b"\x89PNG\r\n\x1a\n",),
    ".jpg": (b"\xff\xd8\xff",),
    ".jpeg": (b"\xff\xd8\xff",),
    ".gif": (b"GIF87a", b"GIF89a"),
    ".pdf": (b"%PDF-",),
    ".zip": (b"PK\x03\x04", b"PK\x05\x06"),
    ".xlsx": (b"PK\x03\x04",),
    ".docx": (b"PK\x03\x04",),
    ".pptx": (b"PK\x03\x04",),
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
    payload.setdefault("exp", int(time.time()) + _TICKET_TTL_DEFAULT)
    body = _b64url(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode())
    sig = hmac.new(resolved.encode(), body.encode(), hashlib.sha256).hexdigest()
    return f"{body}.{sig}"


def verify_ticket(ticket: str, *, kind: str, secret: Optional[str] = None) -> dict[str, Any]:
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
    if int(claims.get("exp") or 0) < int(time.time()):
        raise HomeSemanticError("HOME_TICKET_EXPIRED","transfer ticket expired",status_code=403)
    validate_owner_id(claims.get("ownerId"))
    return claims


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _check_magic(path: Path, name: str) -> None:
    suffix = Path(name).suffix.lower()
    magics = _MAGIC.get(suffix)
    if not magics:
        return
    with path.open("rb") as handle:
        head = handle.read(16)
    if not any(head.startswith(magic) for magic in magics):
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
        elif suffix == ".pdf":
            data = path.read_bytes()
            meta["pageCount"] = max(1, data.count(b"/Type /Page") - data.count(b"/Type /Pages"))
    except Exception:
        pass
    return meta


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
    ) -> dict[str, Any]:
        """原子落位 + 恰好一条 upsert 日志；同哈希重放不重复记账。"""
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

    def _stage_stream(self, owner_id: str, file_id: str, chunks: Iterable[bytes],
                      *, max_bytes: int = MAX_UPLOAD_BYTES) -> tuple[Path, int]:
        staging = self._home_dir(owner_id) / ".cute" / "tmp" / "staging"
        staging.mkdir(parents=True, exist_ok=True)
        safe_id = re.sub(r"[^A-Za-z0-9_-]", "_", str(file_id))[:80] or "upload"
        staged = staging / f"{safe_id}.part"
        total = 0
        with staged.open("wb") as handle:
            for chunk in chunks:
                if not chunk:
                    continue
                total += len(chunk)
                if total > max_bytes:
                    handle.close()
                    staged.unlink(missing_ok=True)
                    raise HomeSemanticError("HOME_UPLOAD_TOO_LARGE", f"file exceeds {max_bytes} bytes limit", status_code=413)
                handle.write(chunk)
        return staged, total

    # ---- 浏览器直传 --------------------------------------------------
    def accept_upload(self, claims: dict[str, Any], chunks: Iterable[bytes]) -> dict[str, Any]:
        owner_id = validate_owner_id(claims.get("ownerId"))
        purpose = str(claims.get("purpose") or "attachment")
        name = str(claims.get("name") or "file")
        declared = claims.get("size")
        if declared is not None and int(declared) > MAX_UPLOAD_BYTES:
            raise HomeSemanticError("HOME_UPLOAD_TOO_LARGE", "file exceeds 500MB limit", status_code=413)
        staged, total = self._stage_stream(owner_id, str(claims.get("fileId") or "upload"), chunks)
        try:
            if declared is not None and int(declared) != total:
                raise HomeSemanticError("HOME_UPLOAD_SIZE_MISMATCH", f"size mismatch: declared {declared}, actual {total}", status_code=422)
            _check_magic(staged, name)
            if purpose == "skill-parse":
                result = self.parse_skill_package(owner_id, [staged.read_bytes()])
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
        """parse-package：直传 Python 解析预览，不落 Home、不记账。

        同样做威胁扫描但不拒绝：BLOCK 只以 blocked/blockers 标记
        告知，真正拒绝发生在安装（_install_skill）；zip slip/符号
        链接/压缩炸弹等结构校验仍拒绝。
        """
        staged, _ = self._stage_stream(owner_id, "parse-package", chunks)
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
            staged.unlink(missing_ok=True)

    # ---- 服务端生成物登记 --------------------------------------------
    def register_artifact(self, owner_id: str, home_path: str, chunks: Iterable[bytes],
                          *, capture_id: str, session_id: Optional[str] = None,
                          expected_hash: Optional[str] = None) -> dict[str, Any]:
        owner_id = validate_owner_id(owner_id)
        logical, target = self._resolve_write(owner_id, home_path)
        idem_key = f"artifact:{capture_id}:{expected_hash or ''}:{logical}"
        prior = self.store.get_idempotency(owner_id, idem_key)
        if prior and target.is_file():
            result = dict(prior["result"])
            result["idempotentReplay"] = True
            return result
        staged, _ = self._stage_stream(owner_id, capture_id, chunks)
        try:
            _check_magic(staged, target.name)
            result = self._place_and_record(
                owner_id, logical, target, staged,
                session_id=session_id, expected_hash=expected_hash,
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
        file_hash = _sha256_file(target)
        index = self.store.get_file(owner_id, logical)
        verified = bool(index and not index.get("deleted")
                        and index.get("hash") == file_hash
                        and (not expected_hash or expected_hash.lower() == file_hash))
        return {
            "exists": True, "verified": verified, "homePath": logical,
            "size": target.stat().st_size, "hash": file_hash,
            "version": index.get("version") if index else None,
            "homeVersion": self.store.home_version(owner_id),
            "meta": _extract_meta(target, target.name),
        }

    def preview_target(self, claims: dict[str, Any]) -> tuple[Path, str, Optional[str]]:
        owner_id = validate_owner_id(claims.get("ownerId"))
        resolved = self.resolver.resolve(owner_id, str(claims.get("homePath") or ""), None)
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
        import io as _io
        logical, target = self._resolve_write(owner_id, home_path)
        if not target.is_file():
            raise HomeError("HOME_NOT_FOUND", "file not found", status=404)
        text = target.read_text(encoding="utf-8-sig", errors="replace")
        reader = _csv.reader(_io.StringIO(text),
                             delimiter=(delimiter or ",")[:1])
        rows_raw = []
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

    def cleanup_staging(self, owner_id: str, *, older_than_seconds: int = 86400) -> int:
        staging = self._home_dir(owner_id) / ".cute" / "tmp" / "staging"
        if not staging.is_dir():
            return 0
        cutoff = time.time() - older_than_seconds
        removed = 0
        for path in staging.iterdir():
            if path.stat().st_mtime < cutoff:
                if path.is_dir():
                    shutil.rmtree(path, ignore_errors=True)
                else:
                    path.unlink(missing_ok=True)
                removed += 1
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
