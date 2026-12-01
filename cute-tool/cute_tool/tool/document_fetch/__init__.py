# -*- coding: utf-8 -*-
"""WebFetch 文档路由与第三方读取器。"""

from cute_tool.tool.document_fetch.exa_contents import ExaContentsFetcher
from cute_tool.tool.document_fetch.jina_reader import JinaReaderFetcher
from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
)
from cute_tool.tool.document_fetch.url_router import (
    DocumentRoute,
    classify_document_url,
)

__all__ = [
    "DocumentProviderContent",
    "DocumentProviderError",
    "DocumentRoute",
    "ExaContentsFetcher",
    "JinaReaderFetcher",
    "classify_document_url",
]
