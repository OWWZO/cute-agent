# -*- coding: utf-8 -*-
"""Home 直连传输入口：/v1/home/transfer/*（阶段3，5.8）。

公网面只有两个票据端点：PUT upload / GET preview，票据本身即
鉴权（internal_auth 豁免，见 util/internal_auth）；其余端点
（verify/artifact/delete/move/reconcile/skills）是 Java 内网
调用，走全局 HMAC。旧 sessionId 公开 URL 不在此复活。
"""
from __future__ import annotations

import mimetypes
from typing import Any, Optional
from urllib.parse import quote

from fastapi import APIRouter, Request
from fastapi.responses import FileResponse, JSONResponse, Response
from loguru import logger
from pydantic import BaseModel, ConfigDict, Field

from cute_tool.home import HomeError
from cute_tool.home.transfer import HomeTransferService, verify_ticket

router = APIRouter(tags=["home-transfer"])


def _ok(data: Any) -> dict[str, Any]:
    return {"code": 200, "data": data}


def _error(error: HomeError) -> JSONResponse:
    content: dict[str, Any] = {
        "code": error.status_code, "message": error.message,
        "errorCode": error.error_code,
    }
    if getattr(error, "details", None):
        content["details"] = error.details
    return JSONResponse(status_code=error.status_code, content=content)


def _run(action) -> Any:
    service = HomeTransferService.from_env()
    try:
        return action(service)
    except HomeError as error:
        return _error(error)
    except Exception:
        logger.exception("[home-transfer] request failed")
        return JSONResponse(status_code=500, content={
            "code": 500, "message": "internal error",
            "errorCode": "HOME_INTERNAL"})
    finally:
        service.close()


async def _chunks(request: Request):
    async for chunk in request.stream():
        yield chunk


async def _collect(request: Request) -> list[bytes]:
    return [chunk async for chunk in request.stream() if chunk]


@router.put("/transfer/upload")
async def transfer_upload(request: Request, ticket: str = ""):
    try:
        claims = verify_ticket(ticket, kind="upload")
    except HomeError as error:
        return _error(error)
    chunks = await _collect(request)
    return _run(lambda svc: _ok(svc.accept_upload(claims, chunks)))


def _preview_etag(path, file_hash: Optional[str]) -> str:
    """内容哈希优先；索引无哈希（外部写未记账）退 mtime+size，
    与 file_manage 的 ETag 口径一致，文件一改 ETag 必变。"""
    if file_hash:
        return f'"{file_hash}"'
    stat = path.stat()
    return f'"{stat.st_mtime_ns:x}-{stat.st_size:x}"'


def _etag_matches(if_none_match: Optional[str], etag: str) -> bool:
    if not if_none_match:
        return False
    for candidate in if_none_match.split(","):
        value = candidate.strip()
        if value.startswith("W/"):
            value = value[2:].strip()
        if value == "*" or value == etag:
            return True
    return False


@router.get("/transfer/preview")
def transfer_preview(request: Request, ticket: str = ""):
    try:
        claims = verify_ticket(ticket, kind="preview")
    except HomeError as error:
        return _error(error)
    service = HomeTransferService.from_env()
    try:
        path, logical, file_hash = service.preview_target(claims)
    except HomeError as error:
        return _error(error)
    finally:
        service.close()
    media = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
    # 阶段5：签名 URL 带文件版本作缓存键，这里再以 ETag + no-cache
    # 复核——浏览器每次复用前回来校验，文件改了必拿新内容不看旧版。
    etag = _preview_etag(path, file_hash)
    headers = {
        "X-Content-Type-Options": "nosniff",
        "Content-Disposition": f"inline; filename*=UTF-8''{quote(path.name)}",
        "ETag": etag,
        "Cache-Control": "private, no-cache",
    }
    if media.startswith("text/html"):
        headers["Content-Security-Policy"] = "sandbox"
    if _etag_matches(request.headers.get("if-none-match"), etag):
        return Response(status_code=304, headers=headers)
    return FileResponse(path, media_type=media, headers=headers)


class VerifyRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)
    owner_id: str = Field(alias="ownerId")
    home_path: str = Field(alias="homePath")
    hash: Optional[str] = None


@router.post("/transfer/verify")
def transfer_verify(body: VerifyRequest):
    return _run(lambda svc: _ok(svc.verify(body.owner_id, body.home_path, body.hash)))


@router.post("/transfer/artifact")
async def transfer_artifact(request: Request, ownerId: str, homePath: str,
                            captureId: str, sessionId: Optional[str] = None,
                            hash: Optional[str] = None):
    chunks = await _collect(request)
    return _run(lambda svc: _ok(svc.register_artifact(
        ownerId, homePath, chunks, capture_id=captureId,
        session_id=sessionId, expected_hash=hash)))


@router.post("/transfer/parse-skill")
async def transfer_parse_skill(request: Request, ownerId: str):
    chunks = await _collect(request)
    return _run(lambda svc: _ok(svc.parse_skill_package(ownerId, chunks)))


class MoveRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)
    owner_id: str = Field(alias="ownerId")
    home_path: str = Field(alias="homePath")
    dest_path: Optional[str] = Field(default=None, alias="destPath")
    session_id: Optional[str] = Field(default=None, alias="sessionId")


@router.post("/delete")
def home_delete(body: MoveRequest):
    return _run(lambda svc: _ok(svc.delete(body.owner_id, body.home_path, body.session_id)))


@router.post("/move")
def home_move(body: MoveRequest):
    return _run(lambda svc: _ok(svc.move(
        body.owner_id, body.home_path, body.dest_path or "", body.session_id)))


class OwnerRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)
    owner_id: str = Field(alias="ownerId")
    session_id: Optional[str] = Field(default=None, alias="sessionId")


@router.post("/reconcile")
def home_reconcile(body: OwnerRequest):
    return _run(lambda svc: _ok(svc.reconcile(body.owner_id, body.session_id)))


@router.post("/transfer/cleanup-staging")
def transfer_cleanup(body: OwnerRequest):
    return _run(lambda svc: _ok({"removed": svc.cleanup_staging(body.owner_id)}))


@router.post("/skills/list")
def skills_list(body: OwnerRequest):
    return _run(lambda svc: _ok({"skills": svc.list_skills(body.owner_id)}))


class SkillReadRequest(OwnerRequest):
    name: str


@router.post("/skills/read")
def skills_read(body: SkillReadRequest):
    return _run(lambda svc: _ok(svc.read_skill(body.owner_id, body.name)))


class ParseCsvRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)
    owner_id: str = Field(alias="ownerId")
    home_path: str = Field(alias="homePath")
    cwd: Optional[str] = None
    delimiter: Optional[str] = None
    max_rows: int = Field(default=100000, alias="maxRows")
    max_columns: int = Field(default=1000, alias="maxColumns")


@router.post("/parse-csv")
def home_parse_csv(body: ParseCsvRequest):
    return _run(lambda svc: _ok(svc.parse_csv(
        body.owner_id, body.home_path, body.cwd,
        body.delimiter or ",", body.max_rows, body.max_columns)))
