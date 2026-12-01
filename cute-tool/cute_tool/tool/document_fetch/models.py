# -*- coding: utf-8 -*-
"""文档读取路由的共享类型。"""

from dataclasses import dataclass, field
from typing import Any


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
