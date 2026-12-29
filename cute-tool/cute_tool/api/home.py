# -*- coding: utf-8 -*-
"""Home 只读 API：POST /v1/home/{stat,list,tree,read}（阶段 1）。

内部接口，只走内网；全局 HMAC 中间件（util/internal_auth）自动
覆盖，不加豁免。成功 ``{code:200, data:{...}}``，错误
``{code, message, errorCode}``。tree 带 knownVersion 且未变时
回 304 + ETag（ETag 即 homeVersion）。
"""
from __future__ import annotations

from typing import Any, Optional

from fastapi import APIRouter
from fastapi.responses import JSONResponse, Response
from loguru import logger
from pydantic import AliasChoices, BaseModel, ConfigDict, Field

from cute_tool.home import HomeError, HomeService

router = APIRouter(tags=["home"])


class _HomeRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    owner_id: str = Field(alias="ownerId")
    path: str = Field(default="")
    cwd: Optional[str] = Field(default=None)


class StatRequest(_HomeRequest):
    pass


class ListRequest(_HomeRequest):
    cursor: Optional[str] = Field(default=None)
    limit: int = Field(default=200, ge=1, le=1000)


class TreeRequest(_HomeRequest):
    max_depth: Optional[int] = Field(default=None, alias="maxDepth", ge=0)
    max_entries: int = Field(default=5000, alias="maxEntries", ge=1, le=20000)
    known_version: Optional[int] = Field(default=None, alias="knownVersion", ge=0)


class ReadRequest(_HomeRequest):
    offset: int = Field(default=0, ge=0)
    limit_bytes: Optional[int] = Field(default=None, alias="limitBytes", ge=1)
    offset_line: Optional[int] = Field(
        default=None,
        validation_alias=AliasChoices("offsetLine", "lineOffset", "startLine"),
        ge=1,
    )
    limit_lines: Optional[int] = Field(
        default=None,
        validation_alias=AliasChoices("limitLines", "lineLimit"),
        ge=1,
    )


def _ok(data: Any) -> dict[str, Any]:
    return {"code": 200, "data": data}


def _error(error: HomeError) -> JSONResponse:
    return JSONResponse(
        status_code=error.status_code,
        content={
            "code": error.status_code,
            "message": error.message,
            "errorCode": error.error_code,
        },
    )


def _run(action) -> Any:
    service = HomeService.from_env()
    try:
        return action(service)
    except HomeError as error:
        return _error(error)
    except Exception:
        logger.exception("[home] request failed")
        return JSONResponse(
            status_code=500,
            content={
                "code": 500,
                "message": "internal error",
                "errorCode": "HOME_INTERNAL",
            },
        )
    finally:
        service.close()


@router.post("/stat")
def home_stat(body: StatRequest):
    return _run(lambda svc: _ok(svc.stat(body.owner_id, body.path, body.cwd)))


@router.post("/list")
def home_list(body: ListRequest):
    return _run(
        lambda svc: _ok(
            svc.list(
                body.owner_id,
                body.path,
                body.cwd,
                cursor=body.cursor,
                limit=body.limit,
            )
        )
    )


@router.post("/tree")
def home_tree(body: TreeRequest):
    def action(svc: HomeService):
        result = svc.tree(
            body.owner_id,
            body.path,
            body.cwd,
            max_depth=body.max_depth,
            max_entries=body.max_entries,
            known_version=body.known_version,
        )
        if result is None:
            version = svc.home_version(body.owner_id)
            return Response(status_code=304, headers={"ETag": f'"{version}"'})
        return JSONResponse(
            content=_ok(result),
            headers={"ETag": f'"{result["homeVersion"]}"'},
        )

    return _run(action)


@router.post("/read")
def home_read(body: ReadRequest):
    return _run(
        lambda svc: _ok(
            svc.read(
                body.owner_id,
                body.path,
                body.cwd,
                offset=body.offset,
                limit_bytes=body.limit_bytes,
                offset_line=body.offset_line,
                limit_lines=body.limit_lines,
            )
        )
    )
