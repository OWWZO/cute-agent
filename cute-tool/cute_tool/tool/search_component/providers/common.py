# -*- coding: utf-8 -*-
"""新 provider 共用的 HTTP、域名过滤与结果归一化工具。"""

import json
import os
from typing import Any

import httpx

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.errors import SearchProviderError
from cute_tool.tool.search_component.domain_filters import apply_domain_filters
from cute_tool.tool.search_component.source_ledger import normalize_url
from cute_tool.tool.search_component.time_filter import (
    normalize_published_date,
)


def first_non_blank(*values: Any) -> str:
    for value in values:
        if value is None:
            continue
        text = str(value).strip()
        if text:
            return text
    return ""


def extract_image_urls(value: Any) -> list[str]:
    """从 provider 的 images/imageLinks 字段提取去重后的 http(s) 图片 URL。"""
    if not isinstance(value, list):
        return []
    urls: list[str] = []
    for item in value:
        raw = ""
        if isinstance(item, str):
            raw = item
        elif isinstance(item, dict):
            raw = first_non_blank(
                item.get("imageUrl"),
                item.get("image_url"),
                item.get("url"),
                item.get("src"),
            )
        raw = raw.strip()
        if not raw.startswith(("http://", "https://")):
            continue
        if raw not in urls:
            urls.append(raw)
        if len(urls) >= 6:
            break
    return urls


def normalize_doc(
    title: Any,
    url: Any,
    snippet: Any,
    engine: str,
    *,
    truncate: int = 0,
    extra: dict[str, Any] | None = None,
) -> Doc | None:
    link = str(url or "").strip()
    if not link:
        return None
    content = str(snippet or "").strip()
    truncated = False
    if truncate > 0 and len(content) > truncate:
        content = content[:truncate]
        truncated = True
    data = {
        "search_engine": engine,
        "content_source": "provider",
        "publishedDate": "unknown",
        "author": "unknown",
        "faviconUrl": None,
        "canonicalUrl": None,
        "normalizedUrl": normalize_url(link),
        "images": [],
    }
    if truncated:
        data["content_truncated"] = True
    if extra:
        data.update(extra)
    data["publishedDate"] = normalize_published_date(
        data.get("publishedDate") or data.get("published_date")
    )
    author = str(data.get("author") or "").strip()
    data["author"] = author or "unknown"
    favicon = str(data.get("faviconUrl") or data.get("favicon") or "").strip()
    data["faviconUrl"] = favicon or None
    canonical = str(
        data.get("canonicalUrl") or data.get("canonical_url") or ""
    ).strip()
    data["canonicalUrl"] = normalize_url(canonical) if canonical else None
    images = data.get("images")
    data["images"] = images if isinstance(images, list) else []
    return Doc(
        doc_type="web_page",
        content=content,
        title=first_non_blank(title, link),
        link=link,
        data=data,
    )


def join_url(base_url: str, interface_url: str) -> str:
    base = (base_url or "").strip().rstrip("/")
    path = (interface_url or "").strip()
    if not path:
        return base
    base_lower = base.lower()
    path_lower = path.lower()
    if base_lower.endswith("/chat/completions") or base_lower.endswith("/responses"):
        return base
    if base_lower.endswith("/v1") and path_lower.startswith("/v1/"):
        path = path[3:]
    if not path.startswith("/"):
        path = "/" + path
    return base + path


def _error_kind(status_code: int) -> str:
    if status_code in (401, 403):
        return "auth"
    if status_code in (402, 429):
        return "quota"
    if status_code >= 500:
        return "network"
    return "http"


async def request_text(
    provider: str,
    method: str,
    url: str,
    *,
    headers: dict[str, str] | None = None,
    json_body: dict[str, Any] | None = None,
    params: dict[str, Any] | None = None,
) -> str:
    proxy = (os.getenv("PROXY") or "").strip() or None
    timeout = float(os.getenv("SEARCH_HTTP_TIMEOUT_SECONDS", "60"))
    request_headers = {"Accept": "application/json", **(headers or {})}
    try:
        async with httpx.AsyncClient(
            proxy=proxy,
            timeout=timeout,
            follow_redirects=True,
        ) as client:
            response = await client.request(
                method,
                url,
                headers=request_headers,
                json=json_body,
                params=params,
            )
    except httpx.HTTPError as exc:
        raise SearchProviderError(
            f"{provider} request failed: {exc}",
            provider=provider,
            kind="network",
        ) from exc

    if response.status_code >= 400:
        detail = " ".join((response.text or "").splitlines())[:200]
        raise SearchProviderError(
            f"{provider} HTTP {response.status_code}: {detail}",
            provider=provider,
            kind=_error_kind(response.status_code),
            retryable=response.status_code >= 500 or response.status_code == 429,
        )
    return response.text


async def request_json(
    provider: str,
    method: str,
    url: str,
    *,
    headers: dict[str, str] | None = None,
    json_body: dict[str, Any] | None = None,
    params: dict[str, Any] | None = None,
) -> dict[str, Any]:
    text = await request_text(
        provider,
        method,
        url,
        headers=headers,
        json_body=json_body,
        params=params,
    )
    try:
        data = json.loads(text)
    except ValueError as exc:
        raise SearchProviderError(
            f"{provider} invalid JSON: {text[:200]}",
            provider=provider,
            kind="parse",
            retryable=False,
        ) from exc
    if not isinstance(data, dict):
        raise SearchProviderError(
            f"{provider} unexpected JSON shape",
            provider=provider,
            kind="parse",
            retryable=False,
        )
    return data


__all__ = [
    "apply_domain_filters",
    "extract_image_urls",
    "first_non_blank",
    "join_url",
    "normalize_doc",
    "request_json",
    "request_text",
]
