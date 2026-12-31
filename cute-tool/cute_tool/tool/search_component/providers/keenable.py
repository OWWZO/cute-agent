# -*- coding: utf-8 -*-
"""Keenable 备用搜索：排在其他有 Key 后端之后、keyless 之前。

未知参数会被服务端以 400 拒绝，只发送官方文档列出的字段：
query / max_results / snippet_max_length / site / exclude_domains /
published_after / published_before。
"""

import os
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.domain_filters import apply_domain_filters
from cute_tool.tool.search_component.providers.common import (
    normalize_doc,
    request_json,
)
from cute_tool.tool.search_component.time_filter import (
    build_image_result,
    build_time_filter,
)


class KeenableSearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None):
        super().__init__()
        self._engine = "keenable"
        self._api_key = (
            api_key if api_key is not None else os.getenv("KEENABLE_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("KEENABLE_SEARCH_URL")
            or "https://api.keenable.ai/v1/search"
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
        effective_query = (
            apply_domain_filters(query, allowed, [])
            if len(allowed) > 1
            else query
        )
        body: dict[str, Any] = {
            "query": effective_query,
            # Keenable max_results 上限 50；SEARCH_COUNT 可能配得更大，夹住。
            "max_results": max(1, min(50, self._resolve_count(limit))),
            "snippet_max_length": 1000,
        }
        if len(allowed) == 1:
            body["site"] = allowed[0]
        if blocked:
            body["exclude_domains"] = blocked
        if start_date:
            body["published_after"] = start_date
        if end_date:
            body["published_before"] = end_date

        headers = {
            "Content-Type": "application/json",
            "X-API-Key": self._api_key,
        }
        data = await request_json(
            self._engine,
            "POST",
            self._url,
            headers=headers,
            json_body=body,
        )
        time_filter = build_time_filter(self._engine, start_date, end_date)
        image_result = build_image_result(self._engine, include_images)
        docs = []
        for item in data.get("results") or []:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                item.get("snippet"),
                self._engine,
                extra={
                    "score": item.get("score"),
                    "faviconUrl": item.get("favicon"),
                    "publishedDate": item.get("published_at")
                    or item.get("publishedDate"),
                    "author": item.get("author"),
                    "images": [],
                    "timeFilter": time_filter,
                    "imageResult": image_result,
                },
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["KeenableSearchProvider"]
