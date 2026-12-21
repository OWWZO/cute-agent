# -*- coding: utf-8 -*-
"""搜索结果归一化：URL 去重、正文去重与摘要截断。"""

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.source_ledger import normalize_url


def dedupe_docs(
    docs: list[Doc],
    *,
    keep_empty_content: bool = False,
) -> list[Doc]:
    """先按规范化 URL、再按正文去重，保留首次出现的文档。

    默认丢弃没有正文的命中；DeepSearch 需要在补抓前保留带 URL 的空正文文档。
    """
    deduped: list[Doc] = []
    seen_urls: set[str] = set()
    seen_contents: set[str] = set()
    for doc in docs:
        content = (doc.content or "").strip()
        normalized_url = normalize_url(doc.link)
        if not content and not (keep_empty_content and normalized_url):
            continue
        if normalized_url and normalized_url in seen_urls:
            continue
        if content and content in seen_contents:
            continue
        deduped.append(doc)
        if normalized_url:
            seen_urls.add(normalized_url)
        if content:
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
