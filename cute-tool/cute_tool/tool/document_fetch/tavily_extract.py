# -*- coding: utf-8 -*-
"""Tavily Extract 文档读取器。"""

import asyncio
import json
import os
from typing import Any

import aiohttp

from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
)
from cute_tool.tool.document_fetch.url_router import detected_type_for_url


DEFAULT_EXTRACT_URL = "https://api.tavily.com/extract"


class TavilyExtractFetcher:
    """调用 Tavily Extract，读取 PDF 或其他公开文档 URL。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.api_key = (os.getenv("TAVILY_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("TAVILY_EXTRACT_URL") or "").strip()
            or DEFAULT_EXTRACT_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        if not self.api_key:
            raise DocumentProviderError(
                "Tavily 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider="tavily",
                detected_type=detected_type,
                status_code=503,
                details={"contentType": "application/octet-stream"},
            )

        body = {
            "urls": [url],
            "extract_depth": "basic",
            "include_images": False,
            "format": "markdown",
        }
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
                    self.endpoint, json=body, **request_kwargs
                ) as response:
                    response_text = await response.text(errors="ignore")
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            "Tavily 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider="tavily",
                            detected_type=detected_type,
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                "Tavily 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="tavily",
                detected_type=detected_type,
                details={"contentType": "application/octet-stream"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                "Tavily 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="tavily",
                detected_type=detected_type,
                details={"exceptionType": type(exc).__name__},
            ) from exc

        try:
            payload = json.loads(response_text or "{}")
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                "Tavily 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="tavily",
                detected_type=detected_type,
            ) from exc

        if not isinstance(payload, dict):
            raise DocumentProviderError(
                "Tavily 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="tavily",
                detected_type=detected_type,
            )

        results = payload.get("results")
        if not results:
            failed = payload.get("failed_results")
            details = {"failedResults": failed} if failed else {}
            raise DocumentProviderError(
                "Tavily 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="tavily",
                detected_type=detected_type,
                details=details,
            )

        result = results[0] if isinstance(results[0], dict) else {}
        content = str(
            result.get("raw_content") or result.get("content") or ""
        ).strip()
        if not content:
            raise DocumentProviderError(
                "Tavily 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="tavily",
                detected_type=detected_type,
            )

        return DocumentProviderContent(
            title=str(result.get("title") or "").strip(),
            final_url=str(result.get("url") or url),
            content=content,
            content_format="markdown",
            content_source="tavily",
            metadata={"provider": "tavily", "url": result.get("url") or url},
        )
