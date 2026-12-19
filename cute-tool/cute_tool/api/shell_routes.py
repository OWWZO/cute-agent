# -*- coding: utf-8 -*-
"""Codex 式 shell 会话 HTTP 控制面。"""

from __future__ import annotations

from fastapi import APIRouter, Query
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
    get_shell_session_registry,
    get_shell_session_service,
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
    return JSONResponse(
        status_code=status,
        content={"code": status, "message": str(exc), "errorCode": code},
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


@router.get("/completions")
async def list_completions(since: int = 0):
    try:
        return get_shell_session_registry().completions(since)
    except Exception as exc:
        return _error(exc)


@router.get("/completions/pending")
async def list_pending_completions(limit: int = 100):
    try:
        return get_shell_session_registry().pending_completions(limit)
    except Exception as exc:
        return _error(exc)


@router.post("/completions/{seq}/ack")
async def ack_completion(seq: int):
    try:
        ok = get_shell_session_registry().ack_completion(seq)
        return {"ok": ok}
    except Exception as exc:
        return _error(exc)


@router.post("/completions/{seq}/requeue")
async def requeue_completion(seq: int):
    try:
        ok = get_shell_session_registry().requeue_completion(seq)
        return {"ok": ok}
    except Exception as exc:
        return _error(exc)
