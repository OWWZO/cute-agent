# -*- coding: utf-8 -*-
"""WebFetch 文档路由与第三方读取器。"""

from cute_tool.tool.document_fetch.anysearch_extract import AnySearchExtractFetcher
from cute_tool.tool.document_fetch.diffbot_extract import DiffbotExtractFetcher
from cute_tool.tool.document_fetch.exa_contents import ExaContentsFetcher
from cute_tool.tool.document_fetch.firecrawl_scrape import FirecrawlScrapeFetcher
from cute_tool.tool.document_fetch.jina_reader import JinaReaderFetcher
from cute_tool.tool.document_fetch.keenable_extract import (
    KeenableExtractFetcher,
)
from cute_tool.tool.document_fetch.mcp_fetch import (
    ExaMcpFetchFetcher,
    ParallelMcpFetchFetcher,
)
from cute_tool.tool.document_fetch.tavily_extract import TavilyExtractFetcher
from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
)
from cute_tool.tool.document_fetch.url_router import (
    DocumentRoute,
    classify_document_url,
    detected_type_for_url,
)

__all__ = [
    "AnySearchExtractFetcher",
    "DiffbotExtractFetcher",
    "DocumentProviderContent",
    "DocumentProviderError",
    "DocumentRoute",
    "ExaContentsFetcher",
    "ExaMcpFetchFetcher",
    "FirecrawlScrapeFetcher",
    "JinaReaderFetcher",
    "KeenableExtractFetcher",
    "ParallelMcpFetchFetcher",
    "TavilyExtractFetcher",
    "classify_document_url",
    "detected_type_for_url",
]
