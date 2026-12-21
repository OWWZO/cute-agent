# -*- coding: utf-8 -*-
"""Brave Web Search API。"""

import os
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    extract_image_urls,
    normalize_doc,
    request_json,
)
from cute_tool.tool.search_component.time_filter import (
    append_query_date_hint,
    build_image_result,
    build_time_filter,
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
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        query_text = apply_domain_filters(query, allowed, blocked)
        params: dict[str, Any] = {
            "q": query_text,
            "count": self._resolve_count(limit),
        }
        if start_date and end_date:
            params["freshness"] = f"{start_date}to{end_date}"
            time_filter = build_time_filter(self._engine, start_date, end_date)
        elif start_date or end_date:
            params["q"] = append_query_date_hint(
                query_text, start_date, end_date
            )
            time_filter = build_time_filter(
                self._engine,
                start_date,
                end_date,
                mode="query",
                reason="single-sided date range is added to query",
            )
        else:
            time_filter = None
        data = await request_json(
            self._engine,
            "GET",
            self._url,
            headers={"X-Subscription-Token": self._api_key},
            params=params,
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
                extra={
                    "faviconUrl": (
                        item.get("meta_url", {}).get("favicon")
                        if isinstance(item.get("meta_url"), dict)
                        else None
                    ),
                    "publishedDate": item.get("page_age") or item.get("age"),
                    "author": item.get("author"),
                    "canonicalUrl": item.get("canonical_url"),
                    "images": extract_image_urls(item.get("images")),
                    "timeFilter": time_filter,
                    "imageResult": build_image_result(
                        self._engine, include_images
                    ),
                },
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["BraveSearchProvider"]
