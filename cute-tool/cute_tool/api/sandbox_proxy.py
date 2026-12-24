# -*- coding: utf-8 -*-
"""API 角色：把 code_execution / desktop_session 反代到 sandbox 单进程（shell 反代在 shell_proxy）。"""

from __future__ import annotations

import httpx
from fastapi import APIRouter, Request, Response
from loguru import logger

from cute_tool.service_role import get_sandbox_base_url
from cute_tool.util.middleware_util import RequestHandlerRoute

router = APIRouter(route_class=RequestHandlerRoute)

_PROXY_PATHS = frozenset(
    {"code_execution", "desktop_session/open", "desktop_session/close"}
)
# 覆盖冷启动 + 长命令；与 Java BashTool readTimeout 同量级
_TIMEOUT = httpx.Timeout(connect=60.0, read=660.0, write=60.0, pool=60.0)
_DESKTOP_TIMEOUT = httpx.Timeout(connect=60.0, read=60.0, write=60.0, pool=60.0)


def proxy_path_name(path: str) -> str:
    marker = "/tool/"
    idx = path.find(marker)
    if idx < 0:
        return path.rstrip("/").split("/")[-1]
    return path[idx + len(marker) :].rstrip("/")


@router.post("/code_execution")
@router.post("/desktop_session/open")
@router.post("/desktop_session/close")
async def proxy_sandbox_tool(request: Request) -> Response:
    name = proxy_path_name(request.url.path)
    # 装饰器已限制可代理路径；这里保留二级校验，防止路由扩展时意外转发未登记路径。
    if name not in _PROXY_PATHS:
        return Response(status_code=404, content=b'{"message":"unknown sandbox route"}')

    base = get_sandbox_base_url()
    target = f"{base}/v1/tool/{name}"
    body = await request.body()
    headers = {
        "content-type": request.headers.get("content-type") or "application/json",
    }
    # 签名头原样透传：sandbox 进程用同一共享密钥独立验签（路径/body 不变），
    # 不透传会把已验签请求降级成匿名请求被 sandbox 拒绝。
    for key in (
        "x-cute-timestamp", "x-cute-nonce", "x-cute-signature", "x-cute-body-mode",
    ):
        if key in request.headers:
            headers[key] = request.headers[key]
    # 透传可选追踪头
    for key in ("x-request-id", "x-session-id"):
        if key in request.headers:
            headers[key] = request.headers[key]

    timeout = _DESKTOP_TIMEOUT if name.startswith("desktop_session/") else _TIMEOUT
    try:
        async with httpx.AsyncClient(timeout=timeout, trust_env=False) as client:
            upstream = await client.post(target, content=body, headers=headers)
    except httpx.RequestError:
        logger.exception("[sandbox-proxy] {} -> {} failed", name, target)
        return Response(
            status_code=502,
            media_type="application/json",
            content=b'{"code":502,"message":"sandbox proxy failed"}',
        )

    media = upstream.headers.get("content-type") or "application/json"
    return Response(
        content=upstream.content, status_code=upstream.status_code, media_type=media
    )
