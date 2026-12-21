# -*- coding: utf-8 -*-
"""文档读取路由的共享类型。"""

import os
from dataclasses import dataclass, field
from typing import Any

DEFAULT_MAX_RESPONSE_BYTES = 2_000_000
_READ_CHUNK_BYTES = 64 * 1024


@dataclass
class DocumentProviderContent:
    """第三方文档读取器返回的正文。"""

    title: str
    final_url: str
    content: str
    content_format: str
    content_source: str
    metadata: dict[str, Any] = field(default_factory=dict)


class DocumentProviderError(RuntimeError):
    """带稳定错误码和路由诊断的文档读取失败。"""

    def __init__(
        self,
        message: str,
        *,
        error_code: str,
        provider: str,
        detected_type: str,
        status_code: int = 502,
        upstream_status: int | None = None,
        details: dict[str, Any] | None = None,
    ):
        super().__init__(message)
        self.error_code = error_code
        self.provider = provider
        self.detected_type = detected_type
        self.status_code = status_code
        self.upstream_status = upstream_status
        self.details = details or {}


def max_response_bytes() -> int:
    """文档读取 provider 的响应体上限；与 web_fetch 共用同一个环境变量。"""
    raw = os.getenv(
        "DOCUMENT_FETCH_MAX_RESPONSE_BYTES",
        os.getenv("WEB_FETCH_MAX_RESPONSE_BYTES", str(DEFAULT_MAX_RESPONSE_BYTES)),
    )
    try:
        return max(1, int(raw))
    except (TypeError, ValueError):
        return DEFAULT_MAX_RESPONSE_BYTES


async def read_limited_text(
    response,
    *,
    provider: str,
    detected_type: str,
    display_name: str,
) -> str:
    """有界读取响应体。

    先看 Content-Length 快速拒绝，再流式读到上限即中止：上游或被劫持的
    endpoint 返回超大响应时，不能先整段读进内存再解析。
    """
    limit = max_response_bytes()
    headers = getattr(response, "headers", None) or {}
    content_length = (headers.get("Content-Length") or "").strip()
    if content_length.isdigit() and int(content_length) > limit:
        raise _too_large(provider, detected_type, display_name, limit)

    content = getattr(response, "content", None)
    if content is None or not hasattr(content, "read"):
        return await response.text(errors="ignore")

    chunks: list[bytes] = []
    total = 0
    while True:
        chunk = await content.read(min(_READ_CHUNK_BYTES, limit + 1 - total))
        if not chunk:
            break
        total += len(chunk)
        if total > limit:
            raise _too_large(provider, detected_type, display_name, limit)
        chunks.append(chunk)
    raw = b"".join(chunks)
    encoding = getattr(response, "charset", None) or "utf-8"
    try:
        return raw.decode(encoding, errors="ignore")
    except LookupError:
        return raw.decode("utf-8", errors="ignore")


def _too_large(
    provider: str, detected_type: str, display_name: str, limit: int
) -> DocumentProviderError:
    return DocumentProviderError(
        f"{display_name} 响应体超过大小限制",
        error_code="RESPONSE_TOO_LARGE",
        provider=provider,
        detected_type=detected_type,
        status_code=413,
        details={"maxResponseBytes": limit},
    )
