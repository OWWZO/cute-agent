# -*- coding: utf-8 -*-
"""共享搜索契约。

SearchBase 与 Doc 是 DeepSearch、/web_search 和新 provider 的唯一模型；
这里只做稳定导出，避免调用方直接依赖 search_engine 的内部实现。
"""

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.search_engine import SearchBase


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


__all__ = ["Doc", "SearchBase", "SearchProviderError"]
