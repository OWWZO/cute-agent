# -*- coding: utf-8 -*-
"""Tavily 搜索：Key 与官方 keyless 共用一套请求与解析。"""

import os
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    normalize_doc,
    request_json,
)


class TavilySearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None, name: str = "tavily"):
        super().__init__()
        self._engine = name
        self._api_key = (
            api_key if api_key is not None else os.getenv("TAVILY_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("TAVILY_SEARCH_URL") or "https://api.tavily.com/search"
        ).strip()

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> list[Doc]:
        allowed = kwargs.get("allowed_domains") or []
        blocked = kwargs.get("blocked_domains") or []
        body: dict[str, Any] = {
            "query": query,
            "max_results": self._resolve_count(limit),
            "search_depth": "basic",
            "include_answer": False,
        }
        if allowed:
            body["include_domains"] = allowed
        if blocked:
            body["exclude_domains"] = blocked

        headers = {"Content-Type": "application/json"}
        if self._api_key:
            headers["Authorization"] = f"Bearer {self._api_key}"
        else:
            headers["X-Tavily-Access-Mode"] = "keyless"

        data = await request_json(
            self._engine,
            "POST",
            self._url,
            headers=headers,
            json_body=body,
        )
        docs = []
        for item in data.get("results") or []:
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                item.get("content"),
                self._engine,
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["TavilySearchProvider"]
