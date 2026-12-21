# -*- coding: utf-8 -*-
"""Diffbot Extract（Article API）文档读取器。"""

import asyncio
import json
import os
from typing import Any
from urllib.parse import urlencode

import aiohttp
from bs4 import BeautifulSoup

from cute_tool.tool.search_component.time_filter import (
    normalize_published_date,
)
from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
    read_limited_text,
)
from cute_tool.tool.document_fetch.url_router import detected_type_for_url


DEFAULT_EXTRACT_URL = "https://api.diffbot.com/v3/article"


class DiffbotExtractFetcher:
    """调用 Diffbot Article API，读取 PDF 等公开文档 URL。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.api_key = (os.getenv("DIFFBOT_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("DIFFBOT_EXTRACT_URL") or "").strip()
            or DEFAULT_EXTRACT_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        if not self.api_key:
            raise DocumentProviderError(
                "Diffbot 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider="diffbot",
                detected_type=detected_type,
                status_code=503,
                details={"contentType": "application/octet-stream"},
            )

        separator = "&" if "?" in self.endpoint else "?"
        request_url = (
            self.endpoint
            + separator
            + urlencode({"token": self.api_key, "url": url})
        )
        headers = {"Accept": "application/json"}
        client_timeout = aiohttp.ClientTimeout(total=timeout_seconds or 30)
        request_kwargs: dict[str, Any] = {}
        if self.proxy:
            request_kwargs["proxy"] = self.proxy

        try:
            async with aiohttp.ClientSession(
                timeout=client_timeout, headers=headers
            ) as session:
                async with session.get(
                    request_url, **request_kwargs
                ) as response:
                    response_text = await read_limited_text(
                        response,
                        provider="diffbot",
                        detected_type=detected_type,
                        display_name="Diffbot",
                    )
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            "Diffbot 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider="diffbot",
                            detected_type=detected_type,
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                "Diffbot 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
                details={"contentType": "application/octet-stream"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                "Diffbot 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
                details={"exceptionType": type(exc).__name__},
            ) from exc

        try:
            payload = json.loads(response_text or "{}")
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                "Diffbot 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
            ) from exc

        if not isinstance(payload, dict):
            raise DocumentProviderError(
                "Diffbot 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
            )
        if payload.get("error"):
            raise DocumentProviderError(
                "Diffbot 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
                details={"errorCode": payload.get("errorCode")},
            )

        objects = payload.get("objects")
        if not isinstance(objects, list) or not objects:
            raise DocumentProviderError(
                "Diffbot 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
            )

        article = next(
            (item for item in objects if isinstance(item, dict)),
            {},
        )
        content = str(article.get("text") or "").strip()
        if not content and article.get("html"):
            content = BeautifulSoup(
                str(article["html"]), "html.parser"
            ).get_text("\n")
            content = "\n".join(
                line.strip() for line in content.splitlines() if line.strip()
            )
        if not content:
            raise DocumentProviderError(
                "Diffbot 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="diffbot",
                detected_type=detected_type,
            )

        final_url = str(article.get("url") or url)
        return DocumentProviderContent(
            title=str(article.get("title") or "").strip(),
            final_url=final_url,
            content=content,
            content_format="text",
            content_source="diffbot",
            metadata={
                "provider": "diffbot",
                "url": final_url,
                "title": str(article.get("title") or "").strip(),
                "author": str(article.get("author") or "").strip(),
                "publishedDate": normalize_published_date(
                    article.get("date") or article.get("publishedDate")
                ),
                "faviconUrl": article.get("favicon"),
            },
        )
