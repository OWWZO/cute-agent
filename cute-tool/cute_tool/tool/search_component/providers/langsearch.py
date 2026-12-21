# -*- coding: utf-8 -*-
"""LangSearch Web Search API。"""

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
    relative_window,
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
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        query_text = apply_domain_filters(query, allowed, blocked)
        freshness = "noLimit"
        window = relative_window(start_date, end_date)
        if window:
            freshness = {
                "day": "oneDay",
                "week": "oneWeek",
                "month": "oneMonth",
                "year": "oneYear",
            }[window]
            time_filter = build_time_filter(
                self._engine, start_date, end_date
            )
        elif start_date or end_date:
            query_text = append_query_date_hint(
                query_text, start_date, end_date
            )
            time_filter = build_time_filter(
                self._engine,
                start_date,
                end_date,
                mode="query",
                reason="LangSearch freshness has no exact date range",
            )
        else:
            time_filter = None
        body: dict[str, Any] = {
            "query": query_text,
            "count": self._resolve_count(limit),
            "freshness": freshness,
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
                extra={
                    "faviconUrl": first_non_blank(
                        item.get("favicon"), item.get("icon")
                    ),
                    "publishedDate": first_non_blank(
                        item.get("publishedDate"), item.get("datePublished")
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


__all__ = ["LangSearchSearchProvider"]
