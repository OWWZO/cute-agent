# -*- coding: utf-8 -*-
"""LangSearch Web Search API。"""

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


class LangSearchSearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None):
        super().__init__()
        self._engine = "langsearch"
        self._api_key = (
            api_key if api_key is not None else os.getenv("LANGSEARCH_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("LANGSEARCH_SEARCH_URL")
            or "https://api.langsearch.com/v1/web-search"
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
            "count": self._resolve_count(limit),
            "freshness": "noLimit",
            "summary": False,
        }
        data = await request_json(
            self._engine,
            "POST",
            self._url,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self._api_key}",
            },
            json_body=body,
        )
        payload = data.get("data")
        pages = payload.get("webPages") if isinstance(payload, dict) else None
        rows = pages.get("value") if isinstance(pages, dict) else None
        if not isinstance(rows, list):
            return []

        docs = []
        for item in rows:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("name"),
                item.get("url"),
                first_non_blank(
                    item.get("snippet"),
                    item.get("summary"),
                    item.get("mainText"),
                ),
                self._engine,
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["LangSearchSearchProvider"]
