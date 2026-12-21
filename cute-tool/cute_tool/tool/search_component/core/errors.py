# -*- coding: utf-8 -*-
"""搜索组件共享错误类型，避免 base 与 provider 公共工具循环依赖。"""


class SearchProviderError(RuntimeError):
    """单个或多个 provider 失败时抛出的统一错误。"""

    def __init__(
        self,
        message: str,
        *,
        provider: str = "",
        kind: str = "error",
        retryable: bool = True,
        attempts: list | None = None,
    ):
        super().__init__(message)
        self.provider = provider
        self.kind = kind
        self.retryable = retryable
        self.attempts = attempts or []


__all__ = ["SearchProviderError"]
