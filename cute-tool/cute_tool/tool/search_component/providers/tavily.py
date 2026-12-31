# -*- coding: utf-8 -*-
"""Tavily 搜索：Key 与官方 keyless 共用一套请求与解析。"""

import os
import re
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase
from cute_tool.tool.search_component.providers.common import (
    extract_image_urls,
    normalize_doc,
    request_json,
)
from cute_tool.tool.search_component.time_filter import (
    build_image_result,
    build_time_filter,
)


class TavilySearchProvider(SearchBase):
    def __init__(self, api_key: str | None = None, name: str = "tavily"):
        super().__init__()
        self._engine = name
        self._api_key = (
            api_key if api_key is not None else os.getenv("TAVILY_API_KEY", "")
        ).strip()
        self._url = (
            os.getenv("TAVILY_SEARCH_URL") or "https://api.tavily.com/search"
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
            "query": query,
            "max_results": self._resolve_count(limit),
            "search_depth": "basic",
            "include_answer": False,
            "include_favicon": True,
            "include_images": include_images,
        }
        # 中文 query 优先中国来源；country 仅 topic=general 时可用
        # （Tavily 官方参数：country 为小写英文国名，language 为 ISO 代码）。
        if re.search(r"[\u4e00-\u9fff]", query or ""):
            body["topic"] = "general"
            body["country"] = "china"
            body["language"] = "zh"
        if start_date:
            body["start_date"] = start_date
        if end_date:
            body["end_date"] = end_date
        if allowed:
            body["include_domains"] = allowed
        if blocked:
            body["exclude_domains"] = blocked

        headers = {"Content-Type": "application/json"}
        if self._api_key:
            headers["Authorization"] = f"Bearer {self._api_key}"
        else:
            headers["X-Tavily-Access-Mode"] = "keyless"

        data = await request_json(
            self._engine,
            "POST",
            self._url,
            headers=headers,
            json_body=body,
        )
        time_filter = build_time_filter(self._engine, start_date, end_date)
        image_result = build_image_result(self._engine, include_images)
        shared_images = extract_image_urls(data.get("images"))
        docs = []
        for index, item in enumerate(data.get("results") or []):
            if not isinstance(item, dict):
                continue
            images = extract_image_urls(item.get("images"))
            if index == 0 and not images:
                images = list(shared_images)
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                item.get("content"),
                self._engine,
                extra={
                    "score": item.get("score"),
                    "faviconUrl": item.get("favicon"),
                    "publishedDate": item.get("published_date")
                    or item.get("publishedDate"),
                    "author": item.get("author"),
                    "canonicalUrl": item.get("canonical_url")
                    or item.get("canonicalUrl"),
                    "images": images,
                    "timeFilter": time_filter,
                    "imageResult": image_result,
                },
            )
            if doc is not None:
                docs.append(doc)
        return docs


__all__ = ["TavilySearchProvider"]
