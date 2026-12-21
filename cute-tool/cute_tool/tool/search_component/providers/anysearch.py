# -*- coding: utf-8 -*-
"""AnySearch 搜索：Bearer token + data.results[]。"""

import os
from typing import Any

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


class AnySearchSearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None):
        super().__init__()
        self._engine = "anysearch"
        self._api_key = (
            api_key if api_key is not None else os.getenv("ANYSEARCH_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("ANYSEARCH_SEARCH_URL")
            or "https://api.anysearch.com/v1/search"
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
        body: dict[str, Any] = {
            "query": query_text,
            "max_results": self._resolve_count(limit),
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
        rows = payload.get("results") if isinstance(payload, dict) else None
        if not isinstance(rows, list):
            return []

        docs = []
        for item in rows:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                first_non_blank(item.get("snippet"), item.get("content")),
                self._engine,
                truncate=500,
                extra={
                    "faviconUrl": item.get("faviconUrl"),
                    "publishedDate": first_non_blank(
                        item.get("publishedDate"),
                        item.get("published_date"),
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


__all__ = ["AnySearchSearchProvider"]
