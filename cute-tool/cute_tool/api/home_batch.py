# -*- coding: utf-8 -*-
"""Home 批量读入口：POST /v1/home/read-batch（CodeMode readMany）。

一次 HTTP 读多文件，逐项回结果：单项不存在/非法只标该项
exists=false + errorCode，不整批失败。内部接口走全局 HMAC，
与 /v1/home/read 同口径；不碰 transfer 票据逻辑。
"""
from __future__ import annotations

from typing import Any, Optional

from fastapi import APIRouter
from fastapi.responses import JSONResponse
from loguru import logger
from pydantic import BaseModel, ConfigDict, Field

from cute_tool.home import HomeError, HomeService

router = APIRouter(tags=["home-batch"])

MAX_BATCH_PATHS = 100
# 一次批量返回总内容上限：逐项整串驻留的护栏（与 Java readMany 同口径），
# 超限整批 413 显式报错，大文件逐个 readChunk 分片读。
MAX_BATCH_TOTAL_BYTES = 128 * 1024 * 1024


class ReadBatchRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)
    owner_id: str = Field(alias="ownerId")
    paths: list[str] = Field(default_factory=list)
    cwd: Optional[str] = None
    limit_bytes: Optional[int] = Field(default=None, alias="limitBytes", ge=1)


@router.post("/read-batch")
def home_read_batch(body: ReadBatchRequest):
    if len(body.paths) > MAX_BATCH_PATHS:
        return JSONResponse(status_code=422, content={
            "code": 422,
            "message": f"paths exceeds max {MAX_BATCH_PATHS}: {len(body.paths)}",
            "errorCode": "HOME_BATCH_TOO_LARGE"})
    service = HomeService.from_env()
    try:
        files: list[dict[str, Any]] = []
        total_bytes = 0
        for path in body.paths:
            try:
                item = service.read(
                    body.owner_id, path, body.cwd,
                    offset=0, limit_bytes=body.limit_bytes)
                total_bytes += int(item.get("bytesRead") or 0)
                if total_bytes > MAX_BATCH_TOTAL_BYTES:
                    return JSONResponse(status_code=413, content={
                        "code": 413,
                        "message": f"read-batch total bytes exceeds max "
                                   f"{MAX_BATCH_TOTAL_BYTES}",
                        "errorCode": "HOME_BATCH_TOO_LARGE"})
                files.append(item)
            except HomeError as error:
                files.append({
                    "ownerId": body.owner_id, "path": path, "exists": False,
                    "errorCode": error.error_code, "message": error.message,
                })
        return {"code": 200, "data": {"files": files, "count": len(files)}}
    except Exception:
        logger.exception("[home-batch] request failed")
        return JSONResponse(status_code=500, content={
            "code": 500, "message": "internal error",
            "errorCode": "HOME_INTERNAL"})
    finally:
        service.close()
