# -*- coding: utf-8 -*-
"""Jina Reader 文档读取器。"""

import asyncio
import os
from typing import Any

import aiohttp

from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
    read_limited_text,
)
from cute_tool.tool.document_fetch.url_router import detected_type_for_url


DEFAULT_READER_URL = "https://r.jina.ai/"


class JinaReaderFetcher:
    """调用 Jina Reader，返回 PDF/Office 等文档的正文。"""

    def __init__(self, proxy: str = "", *, use_api_key: bool | None = None):
        self.proxy = proxy
        self.api_key = (os.getenv("JINA_API_KEY") or "").strip()
        self.use_api_key = use_api_key
        self.endpoint = (
            (os.getenv("JINA_READER_URL") or "").strip()
            or DEFAULT_READER_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        if self.use_api_key is True and not self.api_key:
            raise DocumentProviderError(
                "Jina 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider="jina",
                detected_type=_detected_type(url),
                status_code=503,
            )

        headers = {
            "Content-Type": "application/json",
            "X-Return-Format": "text",
            "X-Timeout": str(timeout_seconds or 30),
        }
        if self.api_key and self.use_api_key is not False:
            headers["Authorization"] = f"Bearer {self.api_key}"

        client_timeout = aiohttp.ClientTimeout(
            total=timeout_seconds or 30
        )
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
                    content = (await read_limited_text(
                        response,
                        provider="jina",
                        detected_type=_detected_type(url),
                        display_name="Jina",
                    )).strip()
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            "Jina 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider="jina",
                            detected_type=_detected_type(url),
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                "Jina 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="jina",
                detected_type=_detected_type(url),
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                "Jina 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="jina",
                detected_type=_detected_type(url),
                details={"exceptionType": type(exc).__name__},
            ) from exc

        if not content:
            raise DocumentProviderError(
                "Jina 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="jina",
                detected_type=_detected_type(url),
            )

        return DocumentProviderContent(
            title="",
            final_url=url,
            content=content,
            content_format="markdown",
            content_source="jina",
            metadata={"provider": "jina", "url": url},
        )


def _detected_type(url: str) -> str:
    detected = detected_type_for_url(url)
    return detected if detected != "document" else "office"
