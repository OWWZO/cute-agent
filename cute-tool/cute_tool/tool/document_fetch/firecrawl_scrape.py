# -*- coding: utf-8 -*-
"""Firecrawl Scrape 文档读取器。"""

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


DEFAULT_SCRAPE_URL = "https://api.firecrawl.dev/v2/scrape"


class FirecrawlScrapeFetcher:
    """调用 Firecrawl Scrape，读取 PDF/Office/CSV 等公开文档 URL。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.api_key = (os.getenv("FIRECRAWL_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("FIRECRAWL_SCRAPE_URL") or "").strip()
            or DEFAULT_SCRAPE_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        if not self.api_key:
            raise DocumentProviderError(
                "Firecrawl 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider="firecrawl",
                detected_type=detected_type,
                status_code=503,
                details={"contentType": "application/octet-stream"},
            )

        body = {
            "url": url,
            "formats": ["markdown"],
            "onlyMainContent": True,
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
                    response_text = await read_limited_text(
                        response,
                        provider="firecrawl",
                        detected_type=detected_type,
                        display_name="Firecrawl",
                    )
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            "Firecrawl 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider="firecrawl",
                            detected_type=detected_type,
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                "Firecrawl 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="firecrawl",
                detected_type=detected_type,
                details={"contentType": "application/octet-stream"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                "Firecrawl 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="firecrawl",
                detected_type=detected_type,
                details={"exceptionType": type(exc).__name__},
            ) from exc

        try:
            payload = json.loads(response_text or "{}")
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                "Firecrawl 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="firecrawl",
                detected_type=detected_type,
            ) from exc

        if not isinstance(payload, dict):
            raise DocumentProviderError(
                "Firecrawl 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="firecrawl",
                detected_type=detected_type,
            )
        if payload.get("success") is False:
            raise DocumentProviderError(
                "Firecrawl 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="firecrawl",
                detected_type=detected_type,
            )

        data = payload.get("data")
        if isinstance(data, list):
            data = data[0] if data else {}
        if not isinstance(data, dict):
            data = {}

        content = str(
            data.get("markdown") or data.get("content") or data.get("text") or ""
        ).strip()
        if not content:
            raise DocumentProviderError(
                "Firecrawl 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="firecrawl",
                detected_type=detected_type,
            )

        metadata = data.get("metadata")
        if not isinstance(metadata, dict):
            metadata = {}
        title = str(metadata.get("title") or data.get("title") or "").strip()
        final_url = str(
            metadata.get("sourceURL")
            or metadata.get("url")
            or data.get("url")
            or url
        )
        return DocumentProviderContent(
            title=title,
            final_url=final_url,
            content=content,
            content_format="markdown",
            content_source="firecrawl",
            metadata={
                "provider": "firecrawl",
                "url": final_url,
                "title": title,
                "author": str(metadata.get("author") or "").strip(),
                "publishedDate": normalize_published_date(
                    metadata.get("publishedDate")
                    or metadata.get("publishedTime")
                    or metadata.get("pubDate")
                    or metadata.get("date")
                ),
                "faviconUrl": metadata.get("favicon"),
            },
        )
