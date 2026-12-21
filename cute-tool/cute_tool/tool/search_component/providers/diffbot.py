# -*- coding: utf-8 -*-
"""Diffbot LLM Web Search API。"""

import os

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    extract_image_urls,
    first_non_blank,
    normalize_doc,
    request_json,
)
from cute_tool.tool.search_component.time_filter import (
    append_query_date_hint,
    build_image_result,
    build_time_filter,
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
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        query_text = apply_domain_filters(query, allowed, blocked)
        if start_date or end_date:
            query_text = append_query_date_hint(
                query_text, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        data = await request_json(
            self._engine,
            "GET",
            self._url,
            headers={"Authorization": f"Bearer {self._api_key}"},
            params={
                "text": query_text,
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
                extra={
                    "faviconUrl": item.get("favicon"),
                    "publishedDate": first_non_blank(
                        item.get("publishedDate"), item.get("date")
                    ),
                    "author": item.get("author"),
                    "canonicalUrl": item.get("canonicalUrl"),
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


__all__ = ["DiffbotSearchProvider"]
