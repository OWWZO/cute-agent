# -*- coding: utf-8 -*-
"""OpenAI Responses API 原生 web_search_preview 搜索。"""

import os
from typing import Any

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchBase, SearchProviderError
from cute_tool.tool.search_component.providers.common import (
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


class GptSearchProvider(SearchBase):
    def __init__(self):
        super().__init__()
        self._engine = "gpt"
        self._api_key = (os.getenv("GPT_API_KEY") or "").strip()
        self._base_url = (
            os.getenv("GPT_BASE_URL") or "https://api.openai.com/v1"
        ).strip()
        self._model = (os.getenv("GPT_MODEL") or "gpt-4.1").strip()
        self._interface_url = (
            os.getenv("GPT_INTERFACE_URL") or "/responses"
        ).strip()

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> list[Doc]:
        web_search: dict[str, Any] = {"type": "web_search_preview"}
        allowed = kwargs.get("allowed_domains") or []
        blocked = kwargs.get("blocked_domains") or []
        if allowed:
            web_search["filters"] = {"allowed_domains": allowed}
        elif blocked:
            web_search["filters"] = {"blocked_domains": blocked}
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        input_text = query
        if start_date or end_date:
            input_text = append_query_date_hint(
                input_text, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)

        endpoint = join_url(self._base_url, self._interface_url)
        data = await request_json(
            self._engine,
            "POST",
            endpoint,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self._api_key}",
            },
            json_body={
                "model": self._model,
                "input": input_text,
                "tools": [web_search],
            },
        )
        if data.get("error"):
            raise SearchProviderError(
                f"gpt error: {data.get('error')}",
                provider=self._engine,
                kind="http",
            )
        count = self._resolve_count(limit)
        docs: list[Doc] = []
        seen: set[str] = set()
        output = data.get("output")
        if isinstance(output, list):
            for item in output:
                if not isinstance(item, dict):
                    continue
                self._collect_content(
                    item.get("content"),
                    docs,
                    seen,
                    count,
                    time_filter,
                    image_result,
                )
        return docs[:count]

    def _collect_content(
        self,
        content: Any,
        docs: list[Doc],
        seen: set[str],
        count: int,
        time_filter: dict | None = None,
        image_result: dict | None = None,
    ) -> None:
        if not isinstance(content, list):
            return
        for part in content:
            if not isinstance(part, dict):
                continue
            text = str(part.get("text") or "").strip()
            annotations = part.get("annotations")
            if not isinstance(annotations, list):
                continue
            for annotation in annotations:
                if not isinstance(annotation, dict):
                    continue
                if annotation.get("type") != "url_citation":
                    continue
                url = str(annotation.get("url") or "").strip()
                title = first_non_blank(annotation.get("title"), url)
                doc = normalize_doc(
                    title,
                    url,
                    text,
                    self._engine,
                    truncate=500,
                    extra={
                        "faviconUrl": annotation.get("favicon"),
                        "publishedDate": first_non_blank(
                            annotation.get("publishedDate"),
                            annotation.get("published_date"),
                        ),
                        "author": annotation.get("author"),
                        "canonicalUrl": annotation.get("canonicalUrl"),
                        "images": extract_image_urls(
                            annotation.get("images")
                        ),
                        "timeFilter": time_filter,
                        "imageResult": image_result,
                    },
                )
                if doc is None or doc.link in seen:
                    continue
                seen.add(doc.link)
                docs.append(doc)
                if len(docs) >= count:
                    return


__all__ = ["GptSearchProvider"]
