# -*- coding: utf-8 -*-
"""Jina Reader 文档读取器。"""

import asyncio
import os
from typing import Any

import aiohttp

from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
)


DEFAULT_READER_URL = "https://r.jina.ai/"


class JinaReaderFetcher:
    """调用 Jina Reader，返回 DOCX/XLSX/PPTX 的正文。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.api_key = (os.getenv("JINA_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("JINA_READER_URL") or "").strip()
            or DEFAULT_READER_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        headers = {
            "Content-Type": "application/json",
            "X-Return-Format": "text",
            "X-Timeout": str(timeout_seconds or 30),
        }
        if self.api_key:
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
                    content = (await response.text(errors="ignore")).strip()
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
    lowered = url.lower()
    for suffix in (".docx", ".xlsx", ".pptx"):
        if lowered.endswith(suffix):
            return suffix[1:]
    return "office"
