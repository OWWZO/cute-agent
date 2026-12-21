# -*- coding: utf-8 -*-
"""Firecrawl 搜索：兼容 v2 的 data.web[] 和旧版 data[]。"""

import os
from datetime import datetime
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
    build_image_result,
    build_time_filter,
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
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        body: dict[str, Any] = {
            "query": apply_domain_filters(query, allowed, blocked),
            "limit": self._resolve_count(limit),
        }
        if start_date or end_date:
            parts = []
            if start_date:
                parts.append(
                    "cd_min:"
                    + datetime.fromisoformat(start_date).strftime("%m/%d/%Y")
                )
            if end_date:
                parts.append(
                    "cd_max:"
                    + datetime.fromisoformat(end_date).strftime("%m/%d/%Y")
                )
            body["tbs"] = "cdr:1," + ",".join(parts)
        if include_images:
            body["sources"] = ["web", "images"]
        headers = {"Content-Type": "application/json"}
        if self._api_key:
            headers["Authorization"] = f"Bearer {self._api_key}"

        image_result_applied = include_images
        try:
            data = await request_json(
                self._engine,
                "POST",
                self._url,
                headers=headers,
                json_body=body,
            )
        except Exception:
            if not include_images:
                raise
            body.pop("sources", None)
            image_result_applied = False
            data = await request_json(
                self._engine,
                "POST",
                self._url,
                headers=headers,
                json_body=body,
            )
        time_filter = build_time_filter(self._engine, start_date, end_date)
        image_result = build_image_result(
            self._engine,
            include_images,
            applied=image_result_applied,
        )
        rows = data.get("data")
        if isinstance(rows, dict):
            shared_images = extract_image_urls(rows.get("images"))
            rows = rows.get("web")
        else:
            shared_images = extract_image_urls(data.get("images"))
        if not isinstance(rows, list):
            return []

        docs = []
        for index, item in enumerate(rows):
            if not isinstance(item, dict):
                continue
            metadata = item.get("metadata")
            if not isinstance(metadata, dict):
                metadata = {}
            images = extract_image_urls(item.get("images"))
            if index == 0 and not images:
                images = list(shared_images)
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
                extra={
                    "faviconUrl": first_non_blank(
                        item.get("favicon"), metadata.get("favicon")
                    ),
                    "publishedDate": first_non_blank(
                        item.get("publishedDate"),
                        item.get("publishedTime"),
                        metadata.get("publishedDate"),
                        metadata.get("publishedTime"),
                    ),
                    "author": first_non_blank(
                        item.get("author"), metadata.get("author")
                    ),
                    "canonicalUrl": first_non_blank(
                        item.get("canonicalUrl"), metadata.get("sourceURL")
                    ),
                    "images": images,
                    "timeFilter": time_filter,
                    "imageResult": image_result,
                },
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["FirecrawlSearchProvider"]
