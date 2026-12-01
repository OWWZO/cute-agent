# -*- coding: utf-8 -*-
"""搜索内核：provider 契约、注册表与统一调度。"""

from cute_tool.tool.search_component.core.base import (
    Doc,
    SearchBase,
    SearchProviderError,
)
from cute_tool.tool.search_component.core.registry import (
    AUTO_PROVIDER_ORDER,
    DEFAULT_ORDER,
    SearchRegistry,
    get_default_registry,
)
from cute_tool.tool.search_component.core.router import (
    SearchAttempt,
    SearchResult,
    SearchRouter,
)

__all__ = [
    "AUTO_PROVIDER_ORDER",
    "DEFAULT_ORDER",
    "Doc",
    "SearchAttempt",
    "SearchBase",
    "SearchProviderError",
    "SearchRegistry",
    "SearchResult",
    "SearchRouter",
    "get_default_registry",
]
