# -*- coding: utf-8 -*-
"""Diffbot LLM Web Search API。"""

import os

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    first_non_blank,
    normalize_doc,
    request_json,
)


class DiffbotSearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None):
        super().__init__()
        self._engine = "diffbot"
        self._api_key = (
            api_key if api_key is not None else os.getenv("DIFFBOT_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("DIFFBOT_SEARCH_URL")
            or "https://llm.diffbot.com/api/v1/web_search"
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
            headers={"Authorization": f"Bearer {self._api_key}"},
            params={
                "text": apply_domain_filters(query, allowed, blocked),
                "size": self._resolve_count(limit),
            },
        )
        rows = data.get("search_results")
        if not isinstance(rows, list):
            return []

        docs = []
        for item in rows:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("title"),
                item.get("pageUrl"),
                first_non_blank(item.get("content"), item.get("summary")),
                self._engine,
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["DiffbotSearchProvider"]
