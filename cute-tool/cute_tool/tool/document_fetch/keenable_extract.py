# -*- coding: utf-8 -*-
"""Keenable Fetch 文档读取器（备用抓取链，排在 Diffbot 后、keyless 前）。"""

import asyncio
import ipaddress
import json
import os
from typing import Any
from urllib.parse import urlsplit

import aiohttp

from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
    read_limited_text,
)
from cute_tool.tool.document_fetch.url_router import detected_type_for_url
from cute_tool.tool.search_component.time_filter import (
    normalize_published_date,
)


DEFAULT_FETCH_URL = "https://api.keenable.ai/v1/fetch"
# 与 Java WebFetchTool 的正文上限对齐，避免备用链返回超大正文。
MAX_CONTENT_CHARS = 100_000


class KeenableExtractFetcher:
    """调用 Keenable Fetch，把单个公开 URL 抓成 markdown 正文。"""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.provider = "keenable"
        self.display_name = "Keenable"
        self.api_key = (os.getenv("KEENABLE_API_KEY") or "").strip()
        self.endpoint = (
            (os.getenv("KEENABLE_FETCH_URL") or "").strip()
            or DEFAULT_FETCH_URL
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        if not self.api_key:
            raise DocumentProviderError(
                "Keenable 文档读取服务未配置",
                error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                provider=self.provider,
                detected_type=detected_type,
                status_code=503,
                details={"contentType": "application/octet-stream"},
            )
        self._reject_non_public_url(url, detected_type)

        body = {
            "urls": [url],
            "content": {"max_chars": MAX_CONTENT_CHARS},
        }
        headers = {
            "Accept": "application/json",
            "Content-Type": "application/json",
            "X-API-Key": self.api_key,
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
        result = (
            results[0]
            if isinstance(results, list) and results and isinstance(results[0], dict)
            else {}
        )
        content = str(result.get("content") or "").strip()
        if result.get("status") != "ok" or not content:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={
                    "resultStatus": str(result.get("status") or ""),
                    "resultError": str(result.get("error") or "")[:200],
                },
            )

        title = str(result.get("title") or "").strip()
        final_url = str(result.get("url") or url)
        return DocumentProviderContent(
            title=title,
            final_url=final_url,
            content=content,
            content_format="markdown",
            content_source=self.provider,
            metadata={
                "provider": self.provider,
                "url": final_url,
                "title": title,
                "author": "",
                "publishedDate": normalize_published_date(
                    result.get("published_at")
                    or result.get("publishedDate")
                    or result.get("date")
                ),
                "faviconUrl": result.get("favicon"),
                "truncated": bool(result.get("truncated")),
                "totalChars": result.get("total_chars"),
            },
        )

    def _reject_non_public_url(self, url: str, detected_type: str) -> None:
        """服务端抓取前再挡一层：本机/内网/带凭据 URL 不发给第三方。

        上层 WebFetcher 对 DeepSearch 已做 UrlSafetyValidator 校验，
        Java web_fetch 路径只有基础 URL 校验；这里补上字面量层面的拦截，
        域名解析层面的校验仍由上层负责。
        """
        parsed = urlsplit((url or "").strip())
        host = (parsed.hostname or "").strip().lower()
        reason = ""
        if parsed.scheme.lower() not in {"http", "https"} or not host:
            reason = "unsupported_scheme"
        elif parsed.username or parsed.password:
            reason = "url_credentials"
        elif host == "localhost" or host.endswith((".localhost", ".local")):
            reason = "local_host"
        else:
            try:
                address = ipaddress.ip_address(host.strip("[]"))
            except ValueError:
                address = None
            if address is not None and not address.is_global:
                reason = "non_public_ip"
        if reason:
            raise DocumentProviderError(
                "Keenable 不抓取非公开 URL",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={"reason": reason},
            )
