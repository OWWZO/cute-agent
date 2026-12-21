# -*- coding: utf-8 -*-
"""Tavily Extract 文档读取器。"""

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


DEFAULT_EXTRACT_URL = "https://api.tavily.com/extract"


class TavilyExtractFetcher:
    """调用 Tavily Extract，读取 PDF 或其他公开文档 URL。"""

    def __init__(self, proxy: str = "", *, use_keyless: bool = False):
        self.proxy = proxy
        self.use_keyless = use_keyless
        self.provider = "tavily-keyless" if use_keyless else "tavily"
        self.display_name = "Tavily keyless" if use_keyless else "Tavily"
        self.api_key = (
            "" if use_keyless else (os.getenv("TAVILY_API_KEY") or "").strip()
        )
        self.endpoint = (
            (os.getenv("TAVILY_EXTRACT_URL") or "").strip()
            or DEFAULT_EXTRACT_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        if not self.use_keyless and not self.api_key:
            raise DocumentProviderError(
                "Tavily 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider=self.provider,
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
        }
        if self.use_keyless:
            headers["X-Tavily-Access-Mode"] = "keyless"
        else:
            headers["Authorization"] = f"Bearer {self.api_key}"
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
                    response_text = await read_limited_text(
                        response,
                        provider=self.provider,
                        detected_type=detected_type,
                        display_name=self.display_name,
                    )
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            f"{self.display_name} 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider=self.provider,
                            detected_type=detected_type,
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={"contentType": "application/octet-stream"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={"exceptionType": type(exc).__name__},
            ) from exc

        try:
            payload = json.loads(response_text or "{}")
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            ) from exc

        if not isinstance(payload, dict):
            raise DocumentProviderError(
                f"{self.display_name} 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )

        results = payload.get("results")
        if not results:
            failed = payload.get("failed_results")
            details = {"failedResults": failed} if failed else {}
            raise DocumentProviderError(
                f"{self.display_name} 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details=details,
            )

        result = results[0] if isinstance(results[0], dict) else {}
        content = str(
            result.get("raw_content") or result.get("content") or ""
        ).strip()
        if not content:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )

        return DocumentProviderContent(
            title=str(result.get("title") or "").strip(),
            final_url=str(result.get("url") or url),
            content=content,
            content_format="markdown",
            content_source=self.provider,
            metadata={
                "provider": self.provider,
                "url": result.get("url") or url,
                "title": str(result.get("title") or "").strip(),
                "author": str(result.get("author") or "").strip(),
                "publishedDate": normalize_published_date(
                    result.get("published_date")
                    or result.get("publishedDate")
                    or result.get("date")
                ),
                "faviconUrl": result.get("favicon"),
            },
        )
