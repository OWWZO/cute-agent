# -*- coding: utf-8 -*-
"""Home API：POST /v1/home/{stat,list,tree,read,write,edit,glob,grep,mkdir,archive}。

阶段 1 只读四端点 + 阶段 2 子段 A 工具语义四端点（Java 工具
子段 B 才切过来，本子段先落地端点与契约）。write/edit 带
ifMatch 版本校验与 idempotencyKey，落盘同机记账推进
homeVersion；edit 冲突在 Python 侧重读重应用（CAS，见
home/tool_ops.py），write 冲突回 409 不盲重试。

内部接口，只走内网；全局 HMAC 中间件（util/internal_auth）自动
覆盖，不加豁免。成功 ``{code:200, data:{...}}``，错误
``{code, message, errorCode}``。tree 带 knownVersion 且未变时
回 304 + ETag（ETag 即 homeVersion）。
"""
from __future__ import annotations

from typing import Any, Optional

from fastapi import APIRouter
from fastapi.responses import JSONResponse, Response, StreamingResponse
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


class WriteRequest(_HomeRequest):
    content: Optional[str] = Field(default=None)
    if_match: Optional[int] = Field(
        default=None, validation_alias=AliasChoices("ifMatch", "if_match"), ge=0
    )
    idempotency_key: Optional[str] = Field(
        default=None,
        validation_alias=AliasChoices("idempotencyKey", "idempotency_key"),
    )
    session_id: Optional[str] = Field(
        default=None, validation_alias=AliasChoices("sessionId", "session_id")
    )


class EditRequest(_HomeRequest):
    old_string: Optional[str] = Field(
        default=None, validation_alias=AliasChoices("oldString", "old_string")
    )
    new_string: Optional[str] = Field(
        default=None, validation_alias=AliasChoices("newString", "new_string")
    )
    replace_all: bool = Field(
        default=False, validation_alias=AliasChoices("replaceAll", "replace_all")
    )
    if_match: Optional[int] = Field(
        default=None, validation_alias=AliasChoices("ifMatch", "if_match"), ge=0
    )
    idempotency_key: Optional[str] = Field(
        default=None,
        validation_alias=AliasChoices("idempotencyKey", "idempotency_key"),
    )
    session_id: Optional[str] = Field(
        default=None, validation_alias=AliasChoices("sessionId", "session_id")
    )


class GlobRequest(_HomeRequest):
    pattern: str = Field(default="")
    max_results: int = Field(
        default=100, validation_alias=AliasChoices("maxResults", "max_results"), ge=1, le=1000
    )


class GrepRequest(_HomeRequest):
    pattern: str = Field(default="")
    glob: Optional[str] = Field(default=None)
    output_mode: str = Field(
        default="files_with_matches",
        validation_alias=AliasChoices("outputMode", "output_mode"),
    )
    before_context: Optional[int] = Field(
        default=None,
        validation_alias=AliasChoices("beforeContext", "before_context", "-B"),
        ge=0,
    )
    after_context: Optional[int] = Field(
        default=None,
        validation_alias=AliasChoices("afterContext", "after_context", "-A"),
        ge=0,
    )
    context: Optional[int] = Field(
        default=None, validation_alias=AliasChoices("context", "-C"), ge=0
    )
    show_line_numbers: bool = Field(
        default=True,
        validation_alias=AliasChoices("showLineNumbers", "show_line_numbers", "-n"),
    )
    only_matching: bool = Field(
        default=False,
        validation_alias=AliasChoices("onlyMatching", "only_matching", "-o"),
    )
    ignore_case: bool = Field(
        default=False,
        validation_alias=AliasChoices("ignoreCase", "ignore_case", "-i"),
    )
    type: Optional[str] = Field(default=None)
    head_limit: Optional[int] = Field(
        default=None, validation_alias=AliasChoices("headLimit", "head_limit")
    )
    offset: Optional[int] = Field(default=None)
    multiline: bool = Field(default=False)
    timeout_ms: int = Field(
        default=30000, validation_alias=AliasChoices("timeoutMs", "timeout_ms"), ge=1
    )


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
    content: dict[str, Any] = {
        "code": error.status_code,
        "message": error.message,
        "errorCode": error.error_code,
    }
    if getattr(error, "details", None):
        content["details"] = error.details
    return JSONResponse(status_code=error.status_code, content=content)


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


@router.post("/write")
def home_write(body: WriteRequest):
    return _run(
        lambda svc: _ok(
            svc.write(
                body.owner_id,
                body.path,
                body.cwd,
                content=body.content,
                if_match=body.if_match,
                idempotency_key=body.idempotency_key,
                session_id=body.session_id,
            )
        )
    )


@router.post("/edit")
def home_edit(body: EditRequest):
    return _run(
        lambda svc: _ok(
            svc.edit(
                body.owner_id,
                body.path,
                body.cwd,
                old_string=body.old_string,
                new_string=body.new_string,
                replace_all=body.replace_all,
                if_match=body.if_match,
                idempotency_key=body.idempotency_key,
                session_id=body.session_id,
            )
        )
    )


@router.post("/glob")
def home_glob(body: GlobRequest):
    return _run(
        lambda svc: _ok(
            svc.glob(
                body.owner_id,
                body.pattern,
                body.path,
                body.cwd,
                max_results=body.max_results,
            )
        )
    )


@router.post("/grep")
def home_grep(body: GrepRequest):
    return _run(
        lambda svc: _ok(
            svc.grep(
                body.owner_id,
                body.pattern,
                body.path,
                body.cwd,
                glob=body.glob,
                output_mode=body.output_mode,
                before_context=body.before_context,
                after_context=body.after_context,
                context=body.context,
                show_line_numbers=body.show_line_numbers,
                only_matching=body.only_matching,
                ignore_case=body.ignore_case,
                type=body.type,
                head_limit=body.head_limit,
                offset=body.offset,
                multiline=body.multiline,
                timeout_ms=body.timeout_ms,
            )
        )
    )


class MkdirRequest(_HomeRequest):
    pass


class ArchiveRequest(_HomeRequest):
    pass


@router.post("/mkdir")
def home_mkdir(body: MkdirRequest):
    return _run(lambda svc: _ok(svc.mkdir(body.owner_id, body.path, body.cwd)))


@router.post("/archive")
def home_archive(body: ArchiveRequest):
    """整包下载流式 zip：清单走完才开流，路径错误回 JSON 不吐半截包。

    内部接口走 HMAC（Java 转发流给浏览器），不加票据豁免；
    黑名单口径与文件面板一致，见 HomeService.archive。
    """
    service = HomeService.from_env()
    try:
        stream = service.archive(body.owner_id, body.path, body.cwd)
    except HomeError as error:
        service.close()
        return _error(error)
    except Exception:
        service.close()
        logger.exception("[home] archive failed")
        return JSONResponse(
            status_code=500,
            content={
                "code": 500,
                "message": "internal error",
                "errorCode": "HOME_INTERNAL",
            },
        )

    def generate():
        try:
            yield from stream
        finally:
            service.close()

    return StreamingResponse(
        generate(),
        media_type="application/zip",
        headers={"Content-Disposition": 'attachment; filename="workspace.zip"'},
    )
