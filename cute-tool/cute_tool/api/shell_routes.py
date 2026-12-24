# -*- coding: utf-8 -*-
"""Codex 式 shell 会话 HTTP 控制面。"""

from __future__ import annotations

from fastapi import APIRouter, Query, Request
from fastapi.responses import JSONResponse
from loguru import logger
from starlette.concurrency import run_in_threadpool

from cute_tool.model.protocal import (
    ShellInputRequest,
    ShellStartRequest,
    ShellTerminateRequest,
)
from cute_tool.tool.shell_session import (
    ShellSessionError,
    require_valid_session_id,
    get_shell_session_registry,
    get_shell_session_service,
)
from cute_tool.util.internal_auth import (
    InternalAuthError,
    get_internal_secret,
    get_timestamp_window_seconds,
    require_internal_signature,
)
from cute_tool.tool.user_sandbox_manager import (
    SandboxBindingLostError,
    SandboxBindingUnavailableError,
)
from cute_tool.util.middleware_util import RequestHandlerRoute

router = APIRouter(route_class=RequestHandlerRoute)


def _error(
    exc: Exception, *, error_code: str | None = None, status_code: int = 500
) -> JSONResponse:
    code = error_code or getattr(exc, "error_code", None) or "SHELL_SESSION_FAILED"
    status = getattr(exc, "status_code", None) or status_code
    logger.warning("[shell] error_code={} failed: {}", code, exc)
    content = {"code": status, "message": str(exc), "errorCode": code}
    # bootstrap 超时带卡住的阶段名与 attempt，调用方不用解析文案。
    stage = getattr(exc, "stage", None)
    if stage:
        content["stage"] = stage
    attempt = getattr(exc, "attempt", None)
    if attempt:
        content["attempt"] = attempt
    return JSONResponse(status_code=status, content=content)


def _auth_error(exc: InternalAuthError) -> JSONResponse:
    logger.warning("[shell] internal auth failed error_code={}", exc.error_code)
    return JSONResponse(
        status_code=exc.status_code,
        content={
            "code": exc.status_code,
            "message": str(exc),
            "errorCode": exc.error_code,
        },
    )


async def _require_internal(request: Request) -> None:
    # 全局鉴权中间件已验签时跳过二次校验，否则同一 nonce 会被判重放。
    # 无中间件的装配（如单测直挂 router）仍走这里的独立校验。
    if request.scope.get("cute_tool_auth_verified"):
        return
    body = await request.body()
    require_internal_signature(
        request,
        body,
        secret=get_internal_secret(),
        window_seconds=get_timestamp_window_seconds(),
    )


@router.post("/sessions")
async def start_session(body: ShellStartRequest):
    try:
        response = await run_in_threadpool(get_shell_session_service().start, body)
        return response.model_dump(by_alias=True)
    except (SandboxBindingLostError, SandboxBindingUnavailableError) as exc:
        return _error(exc)
    except ShellSessionError as exc:
        return _error(exc)
    except Exception as exc:
        return _error(exc)


@router.post("/sessions/{session_id}/input")
async def input_session(session_id: str, body: ShellInputRequest):
    try:
        require_valid_session_id(session_id)
        response = await run_in_threadpool(
            get_shell_session_service().input, session_id, body
        )
        return response.model_dump(by_alias=True)
    except ShellSessionError as exc:
        return _error(exc)
    except Exception as exc:
        return _error(exc)


@router.post("/sessions/{session_id}/terminate")
async def terminate_session(session_id: str, body: ShellTerminateRequest):
    try:
        require_valid_session_id(session_id)
        response = await run_in_threadpool(
            get_shell_session_service().terminate, session_id, body
        )
        return response.model_dump(by_alias=True)
    except ShellSessionError as exc:
        return _error(exc)
    except Exception as exc:
        return _error(exc)


@router.get("/sessions/{session_id}")
async def describe_session(
    session_id: str,
    owner_key: str = Query(alias="ownerKey"),
    scope_id: str = Query(alias="scopeId"),
):
    try:
        require_valid_session_id(session_id)
        response = await run_in_threadpool(
            get_shell_session_service().describe, session_id, owner_key, scope_id
        )
        return response.model_dump(by_alias=True)
    except ShellSessionError as exc:
        return _error(exc)
    except Exception as exc:
        return _error(exc)


@router.get("/sessions")
async def list_sessions(
    owner_key: str = Query(alias="ownerKey"),
    scope_id: str = Query(alias="scopeId"),
):
    try:
        items = await run_in_threadpool(
            get_shell_session_service().list, owner_key, scope_id
        )
        return [item.model_dump(by_alias=True) for item in items]
    except Exception as exc:
        return _error(exc)


@router.get("/completions/pending")
async def list_pending_completions(request: Request, limit: int = 100):
    try:
        await _require_internal(request)
        return get_shell_session_registry().pending_completions(limit)
    except InternalAuthError as exc:
        return _auth_error(exc)
    except Exception as exc:
        return _error(exc)


@router.post("/completions/{seq}/ack")
async def ack_completion(seq: int, request: Request):
    try:
        await _require_internal(request)
        ok = get_shell_session_registry().ack_completion(seq)
        return {"ok": ok}
    except InternalAuthError as exc:
        return _auth_error(exc)
    except Exception as exc:
        return _error(exc)


@router.post("/completions/{seq}/requeue")
async def requeue_completion(seq: int, request: Request):
    try:
        await _require_internal(request)
        ok = get_shell_session_registry().requeue_completion(seq)
        return {"ok": ok}
    except InternalAuthError as exc:
        return _auth_error(exc)
    except Exception as exc:
        return _error(exc)


@router.get("/completions/stats")
async def completion_stats(request: Request):
    try:
        await _require_internal(request)
        return get_shell_session_registry().completion_stats()
    except InternalAuthError as exc:
        return _auth_error(exc)
    except Exception as exc:
        return _error(exc)
