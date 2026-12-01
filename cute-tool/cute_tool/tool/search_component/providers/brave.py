# -*- coding: utf-8 -*-
"""Brave Web Search API。"""

import os

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    normalize_doc,
    request_json,
)


class BraveSearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None):
        super().__init__()
        self._engine = "brave"
        self._api_key = (
            api_key if api_key is not None else os.getenv("BRAVE_SEARCH_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("BRAVE_SEARCH_URL")
            or "https://api.search.brave.com/res/v1/web/search"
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
        data = await request_json(
            self._engine,
            "GET",
            self._url,
            headers={"X-Subscription-Token": self._api_key},
            params={
                "q": apply_domain_filters(query, allowed, blocked),
                "count": self._resolve_count(limit),
            },
        )
        web = data.get("web")
        rows = web.get("results") if isinstance(web, dict) else None
        if not isinstance(rows, list):
            return []

        docs = []
        for item in rows:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                item.get("description"),
                self._engine,
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["BraveSearchProvider"]
