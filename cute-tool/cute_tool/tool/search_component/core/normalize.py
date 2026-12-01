# -*- coding: utf-8 -*-
"""搜索结果归一化：URL 去重、正文去重与摘要截断。"""

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.source_ledger import normalize_url


def dedupe_docs(docs: list[Doc]) -> list[Doc]:
    """先按规范化 URL、再按正文去重，保留首次出现的文档。

    没有正文的命中对后续摘要和 /web_search 都没有价值，直接丢弃。
    """
    deduped: list[Doc] = []
    seen_urls: set[str] = set()
    seen_contents: set[str] = set()
    for doc in docs:
        content = (doc.content or "").strip()
        if not content:
            continue
        normalized_url = normalize_url(doc.link)
        if normalized_url and normalized_url in seen_urls:
            continue
        if content in seen_contents:
            continue
        deduped.append(doc)
        if normalized_url:
            seen_urls.add(normalized_url)
        seen_contents.add(content)
    return deduped


def truncate_snippet(text: str, limit: int = 500) -> str:
    """截断上游长正文，避免 Exa 等 provider 撑爆 /web_search 响应。"""
    value = (text or "").strip()
    return value[:limit] if limit > 0 else value


__all__ = [
    "dedupe_docs",
    "normalize_url",
    "truncate_snippet",
]
