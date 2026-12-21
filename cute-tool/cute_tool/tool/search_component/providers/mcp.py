# -*- coding: utf-8 -*-
"""Exa / Parallel 远程无 Key MCP JSON-RPC 搜索。"""

import json
import os
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase, SearchProviderError
from cute_tool.tool.search_component.providers.common import (
    apply_domain_filters,
    extract_image_urls,
    first_non_blank,
    normalize_doc,
    request_text,
)
from cute_tool.tool.search_component.time_filter import (
    append_query_date_hint,
    build_image_result,
    build_time_filter,
)


class KeylessMcpSearchProvider(SearchBase):
    def __init__(self, name: str, tool: str, default_url: str, url_env: str):
        super().__init__()
        self._engine = name
        self._tool = tool
        self._url = (os.getenv(url_env) or default_url).strip()

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> list[Doc]:
        count = self._resolve_count(limit)
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        query_text = apply_domain_filters(
            query,
            kwargs.get("allowed_domains") or [],
            kwargs.get("blocked_domains") or [],
        )
        if start_date or end_date:
            query_text = append_query_date_hint(
                query_text, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)
        if self._engine == "exa-mcp":
            arguments: dict[str, Any] = {
                "query": query_text,
                "numResults": count,
            }
        else:
            arguments = {
                "objective": query_text,
                "search_queries": [query_text],
            }
        payload = {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {"name": self._tool, "arguments": arguments},
        }
        body = await request_text(
            self._engine,
            "POST",
            self._url,
            headers={
                "Accept": "application/json, text/event-stream",
                "Content-Type": "application/json",
                "User-Agent": "Cute-agent",
            },
            json_body=payload,
        )
        text = self._extract_text(body)
        if self._engine == "parallel-mcp":
            return self._parse_parallel(
                text, count, time_filter, image_result
            )
        return self._parse_exa(
            text, count, time_filter, image_result
        )

    def _extract_text(self, body: str) -> str:
        raw = (body or "").strip()
        if not raw:
            raise SearchProviderError(
                f"{self._engine} empty response",
                provider=self._engine,
                kind="parse",
            )
        envelope = None
        if raw.startswith("{"):
            try:
                envelope = json.loads(raw)
            except ValueError as exc:
                raise SearchProviderError(
                    f"{self._engine} invalid JSON",
                    provider=self._engine,
                    kind="parse",
                ) from exc
        if envelope is None:
            for line in raw.splitlines():
                if line.startswith("data: "):
                    try:
                        envelope = json.loads(line[6:])
                    except ValueError as exc:
                        raise SearchProviderError(
                            f"{self._engine} invalid SSE JSON",
                            provider=self._engine,
                            kind="parse",
                        ) from exc
                    break
        if not isinstance(envelope, dict):
            raise SearchProviderError(
                f"{self._engine} invalid response",
                provider=self._engine,
                kind="parse",
            )
        if envelope.get("error"):
            raise SearchProviderError(
                f"{self._engine} error: {envelope.get('error')}",
                provider=self._engine,
                kind="http",
            )
        result = envelope.get("result")
        if not isinstance(result, dict):
            raise SearchProviderError(
                f"{self._engine} missing result",
                provider=self._engine,
                kind="parse",
            )
        if result.get("isError"):
            raise SearchProviderError(
                f"{self._engine} tool error",
                provider=self._engine,
                kind="http",
            )
        content = result.get("content")
        if not isinstance(content, list):
            raise SearchProviderError(
                f"{self._engine} has no content",
                provider=self._engine,
                kind="parse",
            )
        for item in content:
            if isinstance(item, dict):
                text = str(item.get("text") or "").strip()
                if text:
                    return text
        raise SearchProviderError(
            f"{self._engine} has no text",
            provider=self._engine,
            kind="parse",
        )

    def _parse_exa(
        self,
        text: str,
        count: int,
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> list[Doc]:
        docs = []
        for block in text.split("\n---\n"):
            title = self._field(block, "Title:")
            url = self._field(block, "URL:")
            highlights = self._field(block, "Highlights:")
            doc = normalize_doc(
                title,
                url,
                highlights,
                self._engine,
                extra={
                    "faviconUrl": self._field(block, "Favicon:"),
                    "publishedDate": self._field(block, "Published:"),
                    "author": self._field(block, "Author:"),
                    "timeFilter": time_filter,
                    "imageResult": image_result,
                },
            )
            if doc is not None:
                docs.append(doc)
            if len(docs) >= count:
                break
        return docs

    def _parse_parallel(
        self,
        text: str,
        count: int,
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> list[Doc]:
        try:
            root = json.loads(text)
        except ValueError as exc:
            raise SearchProviderError(
                f"{self._engine} invalid result JSON",
                provider=self._engine,
                kind="parse",
            ) from exc
        rows = root.get("results") if isinstance(root, dict) else None
        if not isinstance(rows, list):
            return []
        docs = []
        for item in rows:
            if not isinstance(item, dict):
                continue
            excerpts = item.get("excerpts")
            snippet = " ".join(
                str(value) for value in excerpts
            ) if isinstance(excerpts, list) else ""
            doc = normalize_doc(
                item.get("title"),
                item.get("url"),
                snippet,
                self._engine,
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
                    "imageResult": image_result,
                },
            )
            if doc is not None:
                docs.append(doc)
            if len(docs) >= count:
                break
        return docs

    @staticmethod
    def _field(block: str, label: str) -> str:
        for line in block.splitlines():
            if line.startswith(label):
                return line[len(label):].strip()
        return ""


__all__ = ["KeylessMcpSearchProvider"]
