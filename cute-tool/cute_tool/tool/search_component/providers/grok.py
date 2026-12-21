# -*- coding: utf-8 -*-
"""Grok / xAI 原生搜索：优先 server tool，失败后降级 search_parameters。"""

import os
import re
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase, SearchProviderError
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    extract_image_urls,
    first_non_blank,
    join_url,
    normalize_doc,
    request_json,
)
from cute_tool.tool.search_component.time_filter import (
    append_query_date_hint,
    build_image_result,
    build_time_filter,
)

_MARKDOWN_LINK = re.compile(r"\[([^\]]+)]\((https?://[^)]+)\)")
_BARE_URL = re.compile(r"https?://[^\s)>\"]+")


class GrokSearchProvider(SearchBase):
    def __init__(self):
        super().__init__()
        self._engine = "grok"
        self._api_key = (os.getenv("GROK_API_KEY") or "").strip()
        self._base_url = (os.getenv("GROK_BASE_URL") or "").strip()
        self._model = (os.getenv("GROK_MODEL") or "grok-4.5").strip()
        self._interface_url = (
            os.getenv("GROK_INTERFACE_URL") or "/v1/chat/completions"
        ).strip()

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> list[Doc]:
        endpoint = join_url(self._base_url, self._interface_url)
        filtered = apply_domain_filters(
            query,
            kwargs.get("allowed_domains") or [],
            kwargs.get("blocked_domains") or [],
        )
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        if start_date or end_date:
            filtered = append_query_date_hint(
                filtered, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)
        count = self._resolve_count(limit)
        try:
            data = await self._post(
                endpoint,
                self._server_tool_body(filtered),
            )
            return self._parse_chat(
                data, count, time_filter, image_result
            )
        except Exception as first_error:
            try:
                data = await self._post(
                    endpoint,
                    self._search_parameters_body(filtered, count),
                )
                return self._parse_chat(
                    data, count, time_filter, image_result
                )
            except Exception as second_error:
                raise SearchProviderError(
                    "Grok native search failed: "
                    f"server_tool={first_error}; "
                    f"search_parameters={second_error}",
                    provider=self._engine,
                    kind="http",
                ) from second_error

    async def _post(self, endpoint: str, body: dict[str, Any]) -> dict[str, Any]:
        return await request_json(
            self._engine,
            "POST",
            endpoint,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self._api_key}",
            },
            json_body=body,
        )

    def _server_tool_body(self, query: str) -> dict[str, Any]:
        body = self._base_body(query)
        body["tools"] = [{"type": "web_search"}]
        body["tool_choice"] = "auto"
        return body

    def _search_parameters_body(self, query: str, count: int) -> dict[str, Any]:
        body = self._base_body(query)
        body["search_parameters"] = {
            "mode": "on",
            "return_citations": True,
            "max_search_results": count,
        }
        return body

    def _base_body(self, query: str) -> dict[str, Any]:
        return {
            "model": self._model,
            "temperature": 0,
            "stream": False,
            "messages": [
                {
                    "role": "system",
                    "content": (
                        "You are a web search assistant. Use live web search. "
                        "Return concise findings with source titles and URLs "
                        "as markdown links."
                    ),
                },
                {
                    "role": "user",
                    "content": "Search the web and summarize results for: "
                    + query,
                },
            ],
        }

    def _parse_chat(
        self,
        root: dict[str, Any],
        count: int,
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> list[Doc]:
        if root.get("error"):
            raise SearchProviderError(
                f"grok error: {root.get('error')}",
                provider=self._engine,
                kind="http",
            )
        content = self._assistant_content(root)
        docs: list[Doc] = []
        seen: set[str] = set()
        self._collect_citations(
            root.get("citations"), docs, seen, time_filter, image_result
        )
        choices = root.get("choices")
        if isinstance(choices, list) and choices:
            first = choices[0]
            if isinstance(first, dict):
                self._collect_citations(
                    first.get("citations"), docs, seen,
                    time_filter, image_result,
                )
                message = first.get("message")
                if isinstance(message, dict):
                    self._collect_citations(
                        message.get("citations"), docs, seen,
                        time_filter, image_result,
                    )
                    self._collect_annotations(
                        message.get("annotations"), docs, seen,
                        time_filter, image_result,
                    )
        if not docs and content:
            for title, url in _MARKDOWN_LINK.findall(content):
                self._add_doc(
                    docs, seen, title, url, "",
                    {}, time_filter, image_result,
                )
                if len(docs) >= count:
                    break
        if not docs and content:
            for url in _BARE_URL.findall(content):
                self._add_doc(
                    docs, seen, url, url, "",
                    {}, time_filter, image_result,
                )
                if len(docs) >= count:
                    break
        return docs[:count]

    @staticmethod
    def _assistant_content(root: dict[str, Any]) -> str:
        choices = root.get("choices")
        if not isinstance(choices, list) or not choices:
            return ""
        first = choices[0]
        if not isinstance(first, dict):
            return ""
        message = first.get("message")
        if not isinstance(message, dict):
            return str(first.get("text") or "").strip()
        content = message.get("content")
        if isinstance(content, str):
            return content.strip()
        if isinstance(content, list):
            parts = []
            for part in content:
                if isinstance(part, str):
                    parts.append(part)
                elif isinstance(part, dict) and part.get("text"):
                    parts.append(str(part["text"]))
            return " ".join(parts).strip()
        return str(content or "").strip()

    def _collect_citations(
        self,
        citations: Any,
        docs: list[Doc],
        seen: set[str],
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> None:
        if not isinstance(citations, list):
            return
        for item in citations:
            if isinstance(item, str):
                self._add_doc(
                    docs, seen, item, item, "",
                    {}, time_filter, image_result,
                )
                continue
            if not isinstance(item, dict):
                continue
            url = first_non_blank(
                item.get("url"),
                item.get("source_url"),
                item.get("link"),
            )
            title = first_non_blank(item.get("title"), item.get("name"), url)
            snippet = first_non_blank(
                item.get("snippet"),
                item.get("text"),
                item.get("description"),
            )
            self._add_doc(
                docs, seen, title, url, snippet, item,
                time_filter, image_result,
            )

    def _collect_annotations(
        self,
        annotations: Any,
        docs: list[Doc],
        seen: set[str],
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> None:
        if not isinstance(annotations, list):
            return
        for item in annotations:
            if not isinstance(item, dict):
                continue
            url = first_non_blank(item.get("url"), item.get("source_url"))
            title = first_non_blank(item.get("title"), item.get("name"), url)
            self._add_doc(
                docs,
                seen,
                title,
                url,
                str(item.get("snippet") or ""),
                item,
                time_filter,
                image_result,
            )

    def _add_doc(
        self,
        docs: list[Doc],
        seen: set[str],
        title: Any,
        url: Any,
        snippet: Any,
        metadata: dict[str, Any] | None = None,
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> None:
        item = metadata if isinstance(metadata, dict) else {}
        doc = normalize_doc(
            title,
            url,
            snippet,
            self._engine,
            extra={
                "faviconUrl": first_non_blank(
                    item.get("favicon"), item.get("faviconUrl")
                ),
                "publishedDate": first_non_blank(
                    item.get("publishedDate"),
                    item.get("published_date"),
                ),
                "author": item.get("author"),
                "canonicalUrl": item.get("canonicalUrl"),
                "images": extract_image_urls(item.get("images")),
                "timeFilter": time_filter,
                "imageResult": image_result,
            },
        )
        if doc is None or doc.link in seen:
            return
        seen.add(doc.link)
        docs.append(doc)


__all__ = ["GrokSearchProvider"]
