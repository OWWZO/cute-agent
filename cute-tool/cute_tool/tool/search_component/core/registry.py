# -*- coding: utf-8 -*-
"""搜索 provider 注册表。

auto 顺序与 Java WebSearchTool 保持一致；工厂按需导入具体模块，避免
search_engine → core → search_engine 的循环依赖。
"""

import importlib.util
import os
from dataclasses import dataclass
from typing import Callable

from cute_tool.tool.search_component.core.base import SearchBase


AUTO_PROVIDER_ORDER = (
    "exa",
    "tavily",
    "firecrawl",
    "anysearch",
    "langsearch",
    "diffbot",
    "keenable",
    "tavily-keyless",
    "ddg",
    "exa-mcp",
    "parallel-mcp",
    "brave",
    "grok",
    "gpt",
)

# 兼容旧计划文档里的命名；新代码使用 AUTO_PROVIDER_ORDER。
DEFAULT_ORDER = AUTO_PROVIDER_ORDER

MODE_ALIASES = {
    "xai": "grok",
    "openai": "gpt",
    "tavily_keyless": "tavily-keyless",
    "ddgs": "ddg",
}


def _env_ready(*names: str) -> bool:
    return all((os.getenv(name) or "").strip() for name in names)


def _env_flag(name: str, default: bool = True) -> bool:
    raw = os.getenv(name)
    if raw is None or not raw.strip():
        return default
    return raw.strip().lower() in {"1", "true", "yes", "on"}


def _ddg_factory() -> SearchBase:
    from cute_tool.tool.search_component.search_engine import DDGSearch

    return DDGSearch()


def _bing_factory() -> SearchBase:
    from cute_tool.tool.search_component.search_engine import BingSearch

    return BingSearch()


def _jina_factory() -> SearchBase:
    from cute_tool.tool.search_component.search_engine import JinaSearch

    return JinaSearch()


def _sogou_factory() -> SearchBase:
    from cute_tool.tool.search_component.search_engine import SogouSearch

    return SogouSearch()


def _serper_factory() -> SearchBase:
    from cute_tool.tool.search_component.search_engine import SerperSearch

    return SerperSearch()


def _exa_factory() -> SearchBase:
    from cute_tool.tool.search_component.search_engine import ExaSearch

    return ExaSearch()


def _tavily_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.tavily import (
        TavilySearchProvider,
    )

    return TavilySearchProvider()


def _tavily_keyless_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.tavily import (
        TavilySearchProvider,
    )

    return TavilySearchProvider(api_key="", name="tavily-keyless")


def _firecrawl_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.firecrawl import (
        FirecrawlSearchProvider,
    )

    return FirecrawlSearchProvider()


def _anysearch_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.anysearch import (
        AnySearchSearchProvider,
    )

    return AnySearchSearchProvider()


def _langsearch_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.langsearch import (
        LangSearchSearchProvider,
    )

    return LangSearchSearchProvider()


def _diffbot_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.diffbot import (
        DiffbotSearchProvider,
    )

    return DiffbotSearchProvider()


def _keenable_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.keenable import (
        KeenableSearchProvider,
    )

    return KeenableSearchProvider()


def _brave_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.brave import (
        BraveSearchProvider,
    )

    return BraveSearchProvider()


def _exa_mcp_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.mcp import (
        KeylessMcpSearchProvider,
    )

    return KeylessMcpSearchProvider(
        "exa-mcp",
        "web_search_exa",
        "https://mcp.exa.ai/mcp",
        "EXA_MCP_URL",
    )


def _parallel_mcp_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.mcp import (
        KeylessMcpSearchProvider,
    )

    return KeylessMcpSearchProvider(
        "parallel-mcp",
        "web_search",
        "https://search.parallel.ai/mcp",
        "PARALLEL_MCP_URL",
    )


def _grok_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.grok import GrokSearchProvider

    return GrokSearchProvider()


def _gpt_factory() -> SearchBase:
    from cute_tool.tool.search_component.providers.gpt import GptSearchProvider

    return GptSearchProvider()


@dataclass(frozen=True)
class ProviderSpec:
    factory: Callable[[], SearchBase]
    requires_env: tuple[str, ...] = ()
    requires_package: str = ""
    keyless: bool = False


PROVIDER_SPECS: dict[str, ProviderSpec] = {
    "exa": ProviderSpec(_exa_factory, requires_env=("EXA_API_KEY",)),
    "tavily": ProviderSpec(_tavily_factory, requires_env=("TAVILY_API_KEY",)),
    "firecrawl": ProviderSpec(
        _firecrawl_factory,
        requires_env=("FIRECRAWL_API_KEY",),
    ),
    "anysearch": ProviderSpec(
        _anysearch_factory,
        requires_env=("ANYSEARCH_API_KEY",),
    ),
    "langsearch": ProviderSpec(
        _langsearch_factory,
        requires_env=("LANGSEARCH_API_KEY",),
    ),
    "diffbot": ProviderSpec(
        _diffbot_factory,
        requires_env=("DIFFBOT_API_KEY",),
    ),
    "keenable": ProviderSpec(
        _keenable_factory,
        requires_env=("KEENABLE_API_KEY",),
    ),
    "tavily-keyless": ProviderSpec(_tavily_keyless_factory, keyless=True),
    "ddg": ProviderSpec(
        _ddg_factory,
        requires_package="ddgs",
        keyless=True,
    ),
    "exa-mcp": ProviderSpec(_exa_mcp_factory, keyless=True),
    "parallel-mcp": ProviderSpec(_parallel_mcp_factory, keyless=True),
    "brave": ProviderSpec(_brave_factory, requires_env=("BRAVE_SEARCH_API_KEY",)),
    "grok": ProviderSpec(
        _grok_factory,
        requires_env=("GROK_API_KEY", "GROK_BASE_URL"),
    ),
    "gpt": ProviderSpec(_gpt_factory, requires_env=("GPT_API_KEY",)),
    # 保留现有显式引擎，不进入 auto；供旧调用方和排障使用。
    "bing": ProviderSpec(
        _bing_factory,
        requires_env=("BING_SEARCH_URL", "BING_SEARCH_API_KEY"),
    ),
    "jina": ProviderSpec(
        _jina_factory,
        requires_env=("JINA_SEARCH_URL", "JINA_SEARCH_API_KEY"),
    ),
    "sogou": ProviderSpec(
        _sogou_factory,
        requires_env=("SOGOU_SEARCH_URL", "SOGOU_SEARCH_API_KEY"),
    ),
    "serp": ProviderSpec(
        _serper_factory,
        requires_env=("SERPER_SEARCH_URL", "SERPER_SEARCH_API_KEY"),
    ),
}


class SearchRegistry:
    """按名称创建 provider，并提供配置与 auto 可用性判断。"""

    def __init__(self, specs: dict[str, ProviderSpec] | None = None):
        self._specs = dict(specs or PROVIDER_SPECS)

    @property
    def names(self) -> tuple[str, ...]:
        return tuple(self._specs)

    def has(self, name: str) -> bool:
        return (name or "").strip().lower() in self._specs

    def create(self, name: str) -> SearchBase:
        key = (name or "").strip().lower()
        spec = self._specs.get(key)
        if spec is None:
            raise KeyError(f"unknown search provider: {name}")
        return spec.factory()

    def is_configured(self, name: str) -> bool:
        key = (name or "").strip().lower()
        spec = self._specs.get(key)
        if spec is None:
            return False
        if spec.requires_package and importlib.util.find_spec(
            spec.requires_package
        ) is None:
            return False
        return _env_ready(*spec.requires_env)

    def is_available(self, name: str) -> bool:
        """auto 模式是否应加入该 provider；显式 mode 用 is_configured。"""
        key = (name or "").strip().lower()
        spec = self._specs.get(key)
        if spec is None or not self.is_configured(key):
            return False
        if spec.keyless and not _env_flag("KEYLESS_FALLBACK_ENABLED", True):
            return False
        if key == "tavily-keyless" and not _env_flag(
            "TAVILY_KEYLESS_ENABLED", True
        ):
            return False
        return True

    def auto_order(self) -> list[str]:
        return [name for name in AUTO_PROVIDER_ORDER if self.is_available(name)]

    def resolve_mode(self, mode: str | None) -> list[str]:
        normalized = (mode or "auto").strip().lower()
        if normalized == "auto":
            return self.auto_order()
        if normalized == "disabled":
            return []
        normalized = MODE_ALIASES.get(normalized, normalized)
        if not self.has(normalized):
            raise KeyError(f"unknown search mode: {mode}")
        if not self.is_configured(normalized):
            return []
        return [normalized]


_default_registry: SearchRegistry | None = None


def get_default_registry() -> SearchRegistry:
    global _default_registry
    if _default_registry is None:
        _default_registry = SearchRegistry()
    return _default_registry


__all__ = [
    "AUTO_PROVIDER_ORDER",
    "DEFAULT_ORDER",
    "MODE_ALIASES",
    "PROVIDER_SPECS",
    "ProviderSpec",
    "SearchRegistry",
    "get_default_registry",
]
