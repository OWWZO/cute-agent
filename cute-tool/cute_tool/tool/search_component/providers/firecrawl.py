# -*- coding: utf-8 -*-
"""Firecrawl 搜索：兼容 v2 的 data.web[] 和旧版 data[]。"""

import os
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    first_non_blank,
    normalize_doc,
    request_json,
)


class FirecrawlSearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None):
        super().__init__()
        self._engine = "firecrawl"
        self._api_key = (
            api_key if api_key is not None else os.getenv("FIRECRAWL_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("FIRECRAWL_SEARCH_URL") or "https://api.firecrawl.dev/v2/search"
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
            "query": apply_domain_filters(query, allowed, blocked),
            "limit": self._resolve_count(limit),
        }
        headers = {"Content-Type": "application/json"}
        if self._api_key:
            headers["Authorization"] = f"Bearer {self._api_key}"

        data = await request_json(
            self._engine,
            "POST",
            self._url,
            headers=headers,
            json_body=body,
        )
        rows = data.get("data")
        if isinstance(rows, dict):
            rows = rows.get("web")
        if not isinstance(rows, list):
            return []

        docs = []
        for item in rows:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                first_non_blank(
                    item.get("description"),
                    item.get("snippet"),
                    item.get("markdown"),
                ),
                self._engine,
                truncate=500,
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["FirecrawlSearchProvider"]
