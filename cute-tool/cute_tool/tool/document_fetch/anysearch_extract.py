# -*- coding: utf-8 -*-
"""AnySearch Extract 文档读取器。"""

import asyncio
import json
import os
from typing import Any

import aiohttp

from cute_tool.tool.search_component.time_filter import (
    normalize_published_date,
)
from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
    read_limited_text,
)
from cute_tool.tool.document_fetch.url_router import detected_type_for_url


DEFAULT_EXTRACT_URL = "https://api.anysearch.com/v1/extract"


class AnySearchExtractFetcher:
    """调用 AnySearch Extract，读取 HTML、PDF 等公开 URL 正文。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.api_key = (os.getenv("ANYSEARCH_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("ANYSEARCH_EXTRACT_URL") or "").strip()
            or DEFAULT_EXTRACT_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        if not self.api_key:
            raise DocumentProviderError(
                "AnySearch 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider="anysearch",
                detected_type=detected_type,
                status_code=503,
                details={"contentType": "application/octet-stream"},
            )

        headers = {
            "Accept": "application/json",
            "Content-Type": "application/json",
            "Authorization": f"Bearer {self.api_key}",
        }
        client_timeout = aiohttp.ClientTimeout(total=timeout_seconds or 30)
        request_kwargs: dict[str, Any] = {}
        if self.proxy:
            request_kwargs["proxy"] = self.proxy

        try:
            async with aiohttp.ClientSession(
                timeout=client_timeout, headers=headers
            ) as session:
                async with session.post(
                    self.endpoint,
                    json={"url": url},
                    **request_kwargs,
                ) as response:
                    response_text = await read_limited_text(
                        response,
                        provider="anysearch",
                        detected_type=detected_type,
                        display_name="AnySearch",
                    )
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            "AnySearch 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider="anysearch",
                            detected_type=detected_type,
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                "AnySearch 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
                details={"contentType": "application/octet-stream"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                "AnySearch 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
                details={"exceptionType": type(exc).__name__},
            ) from exc

        try:
            payload = json.loads(response_text or "{}")
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                "AnySearch 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
            ) from exc

        if not isinstance(payload, dict):
            raise DocumentProviderError(
                "AnySearch 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
            )
        if payload.get("code") not in (0, "0", None):
            raise DocumentProviderError(
                "AnySearch 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
                details={
                    "code": payload.get("code"),
                    "message": payload.get("message"),
                },
            )

        data = payload.get("data")
        if not isinstance(data, dict):
            raise DocumentProviderError(
                "AnySearch 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
            )

        content = str(data.get("content") or "").strip()
        if not content:
            raise DocumentProviderError(
                "AnySearch 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="anysearch",
                detected_type=detected_type,
            )

        final_url = str(data.get("url") or url)
        return DocumentProviderContent(
            title=str(data.get("title") or "").strip(),
            final_url=final_url,
            content=content,
            content_format="text",
            content_source="anysearch",
            metadata={
                "provider": "anysearch",
                "url": final_url,
                "title": str(data.get("title") or "").strip(),
                "author": str(data.get("author") or "").strip(),
                "publishedDate": normalize_published_date(
                    data.get("publishedDate") or data.get("published_date")
                ),
                "faviconUrl": data.get("faviconUrl"),
            },
        )
