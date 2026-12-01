# -*- coding: utf-8 -*-
# =====================
#
# Author: liumin.423
# Date:   2025/7/7
# =====================
"""FastAPI 中间件与自定义路由。

- UnknownException: 未捕获异常转 500
- RequestHandlerRoute: POST 请求元数据日志
- HTTPProcessTimeMiddleware: 生成 request_id 并写入耗时响应头
"""

import time
import uuid
from typing import Callable

from fastapi.routing import APIRoute
from fastapi.responses import JSONResponse
from loguru import logger
from starlette.middleware.base import BaseHTTPMiddleware, RequestResponseEndpoint
from starlette.requests import Request
from starlette.responses import Response

from cute_tool.model.context import RequestIdCtx


class UnknownException(BaseHTTPMiddleware):
    """兜底异常中间件：打印堆栈并返回统一 JSON 500。"""

    async def dispatch(
        self, request: Request, call_next: RequestResponseEndpoint
    ) -> Response:
        try:
            return await call_next(request)
        except Exception:
            # 完整堆栈只进日志；HTTP 响应保持统一 JSON，避免泄露实现细节。
            logger.exception(
                "{} {} {} failed",
                RequestIdCtx.request_id,
                request.method,
                request.url.path,
            )
            return JSONResponse(
                status_code=500,
                content={
                    "code": 500,
                    "message": "Internal server error",
                    "requestId": RequestIdCtx.request_id,
                },
            )


class RequestHandlerRoute(APIRoute):
    """自定义路由：只记录请求元数据，避免把正文写入日志。"""

    def get_route_handler(self) -> Callable:
        original_route_handler = super().get_route_handler()

        async def custom_route_handler(request: Request) -> Response:
            try:
                content_type = request.headers.get("content-type", "")
                content_length = request.headers.get("content-length", "unknown")
                if request.method == "POST" and not content_type.startswith(
                    "multipart/form-data"
                ):
                    logger.debug(
                        f"{RequestIdCtx.request_id} {request.method} {request.url.path} "
                        f"content_type={content_type} content_length={content_length}"
                    )
            except Exception as e:
                logger.warning(
                    f"{RequestIdCtx.request_id} {request.method} {request.url.path} failed. error={e}"
                )

            return await original_route_handler(request)

        return custom_route_handler


class HTTPProcessTimeMiddleware(BaseHTTPMiddleware):
    """每个请求生成 UUID 作为 request_id，并在响应头返回 X-Process-Time(ms)。

    进入/离开各打一条 info 日志：只靠阶段日志无法区分「请求还没到」和
    「请求到了但一直没被处理」，到达时刻必须自己留痕。
    """

    async def dispatch(self, request, call_next):
        # request_id 在进入业务链路前建立，使路由日志、异常日志和下游工具共享同一关联标识。
        RequestIdCtx.request_id = str(uuid.uuid4())
        started = time.time()
        logger.info(
            "[http] recv {} {} request_id={}",
            request.method,
            request.url.path,
            RequestIdCtx.request_id,
        )
        response = await call_next(request)
        # 计时必须包住 call_next，响应头在拿到下游响应后写入，确保记录完整请求耗时。
        process_time = int((time.time() - started) * 1000)
        response.headers["X-Process-Time"] = str(process_time)
        logger.info(
            "[http] done {} {} request_id={} status={} elapsed_ms={}",
            request.method,
            request.url.path,
            RequestIdCtx.request_id,
            response.status_code,
            process_time,
        )
        return response
