# -*- coding: utf-8 -*-
"""API 角色：把 shell session 控制面反代到 sandbox 单进程。"""

from __future__ import annotations

import httpx
from fastapi import APIRouter, Request, Response
from loguru import logger

from cute_tool.service_role import get_sandbox_base_url
from cute_tool.util.middleware_util import RequestHandlerRoute

router = APIRouter(route_class=RequestHandlerRoute)
# start 总预算 = bootstrap 两次 attempt(40s+等旧 worker 清理30s+40s=110s)
# + yield(<=30s) + settle 短等(2s) = 142s；Java start 超时 = yield+120s
# （最大 150s）。proxy read 给 160s 覆盖两者并留余量，保证 Python 先
# 返回带阶段名的结构化 SHELL_START_TIMEOUT，而不是 proxy 先掐断；
# 不再用 660s 把假活拖到 11 分钟。
_TIMEOUT = httpx.Timeout(connect=60.0, read=160.0, write=60.0, pool=60.0)


@router.api_route("/{path:path}", methods=["GET", "POST"])
async def proxy_shell(path: str, request: Request) -> Response:
    target = f"{get_sandbox_base_url()}/v1/shell/{path}"
    body = await request.body()
    headers = {
        "content-type": request.headers.get("content-type") or "application/json"
    }
    # 内部签名头必须原样透传，否则 API 角色会把带签名的控制面请求降级成匿名请求。
    for name in (
        "x-cute-timestamp", "x-cute-nonce", "x-cute-signature", "x-cute-body-mode",
    ):
        value = request.headers.get(name)
        if value:
            headers[name] = value
    try:
        async with httpx.AsyncClient(timeout=_TIMEOUT, trust_env=False) as client:
            upstream = await client.request(
                request.method, target, content=body, headers=headers,
                params=dict(request.query_params),
            )
    except httpx.RequestError:
        logger.exception("[shell-proxy] {} -> {} failed", path, target)
        return Response(
            status_code=502,
            media_type="application/json",
            content=b'{"code":502,"message":"shell proxy failed"}',
        )
    return Response(
        content=upstream.content,
        status_code=upstream.status_code,
        media_type=upstream.headers.get("content-type") or "application/json",
    )
