# -*- coding: utf-8 -*-
"""Exa Contents API 文档读取器。"""

import asyncio
import json
import os
from typing import Any

import aiohttp

from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
)


DEFAULT_CONTENTS_URL = "https://api.exa.ai/contents"
DEFAULT_MAX_CHARACTERS = 100_000


class ExaContentsFetcher:
    """调用 Exa Contents，返回 PDF 等已知 URL 的正文。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.api_key = (os.getenv("EXA_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("EXA_CONTENTS_URL") or "").strip()
            or DEFAULT_CONTENTS_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        if not self.api_key:
            raise DocumentProviderError(
                "Exa 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider="exa",
                detected_type="pdf",
                status_code=503,
                details={"contentType": "application/pdf"},
            )

        body = {
            "urls": [url],
            "text": {"maxCharacters": DEFAULT_MAX_CHARACTERS},
        }
        headers = {
            "Accept": "application/json",
            "Content-Type": "application/json",
            "x-api-key": self.api_key,
        }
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
                    self.endpoint, json=body, **request_kwargs
                ) as response:
                    response_text = await response.text(errors="ignore")
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            "Exa 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider="exa",
                            detected_type="pdf",
                            upstream_status=response.status,
                            details={
                                "contentType": "application/pdf",
                                "responseStatus": response.status,
                            },
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                "Exa 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="exa",
                detected_type="pdf",
                details={"contentType": "application/pdf"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                "Exa 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="exa",
                detected_type="pdf",
                details={
                    "contentType": "application/pdf",
                    "exceptionType": type(exc).__name__,
                },
            ) from exc

        try:
            payload = json.loads(response_text or "{}")
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                "Exa 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="exa",
                detected_type="pdf",
                details={"contentType": "application/pdf"},
            ) from exc

        results = payload.get("results") if isinstance(payload, dict) else None
        if not results:
            raise DocumentProviderError(
                "Exa 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="exa",
                detected_type="pdf",
                details={"contentType": "application/pdf"},
            )

        result = results[0] if isinstance(results[0], dict) else {}
        content = str(result.get("text") or result.get("content") or "").strip()
        if not content:
            raise DocumentProviderError(
                "Exa 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider="exa",
                detected_type="pdf",
                details={"contentType": "application/pdf"},
            )

        metadata: dict[str, Any] = {
            "provider": "exa",
            "url": result.get("url") or url,
        }
        for key in ("author", "publishedDate"):
            if result.get(key):
                metadata[key] = result[key]
        return DocumentProviderContent(
            title=str(result.get("title") or "").strip(),
            final_url=str(result.get("url") or url),
            content=content,
            content_format="text",
            content_source="exa",
            metadata=metadata,
        )
