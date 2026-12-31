# -*- coding: utf-8 -*-
"""便宜相关性闸门：核心词命中 + provider score，不调用 LLM。

provider 返回满页垃圾时（地点不对、话题不对），靠标题/摘要里是否出现
query 核心词判断；score 很高时放行同义改写（如中文 query 命中英文资料）。
"""

import os
import re

from cute_tool.model.document import Doc

# 中文提问套话与时间词：不代表检索对象，剔除后再切词。
_CJK_STOP_PHRASES = (
    "请问一下",
    "请问",
    "查一下",
    "查询一下",
    "帮我查",
    "帮我",
    "怎么样",
    "怎么了",
    "怎么",
    "什么",
    "是否",
    "有没有",
    "多少",
    "哪里",
    "哪些",
    "如何",
    "为什么",
    "今天",
    "明天",
    "后天",
    "昨天",
    "现在",
    "最新",
    "近期",
    "最近",
    "介绍一下",
    "介绍",
    "相关",
    "情况",
    "信息",
    "使用",
    "方法",
    "一下",
)

_LATIN_STOP_WORDS = frozenset(
    {
        "the",
        "and",
        "for",
        "with",
        "what",
        "how",
        "when",
        "where",
        "which",
        "latest",
        "news",
        "today",
        "tomorrow",
        "about",
        "from",
        "this",
        "that",
    }
)

_CJK_RUN = re.compile(r"[\u4e00-\u9fff]+")
_LATIN_TOKEN = re.compile(r"[a-z0-9][a-z0-9._-]*[a-z0-9]|[a-z0-9]")


def gate_enabled() -> bool:
    raw = (os.getenv("SEARCH_RELEVANCE_GATE_ENABLED") or "true").strip().lower()
    return raw in {"1", "true", "yes", "on"}


def _score_threshold() -> float:
    try:
        return float(os.getenv("SEARCH_RELEVANCE_SCORE_THRESHOLD", "0.75"))
    except ValueError:
        return 0.75


def core_terms(query: str) -> list[str]:
    """提取 query 核心词：拉丁词原样，中文剔套话后切二字词。"""
    text = (query or "").lower()
    terms: list[str] = []
    for token in _LATIN_TOKEN.findall(text):
        if len(token) >= 2 and token not in _LATIN_STOP_WORDS:
            terms.append(token)
    cjk_text = text
    for phrase in _CJK_STOP_PHRASES:
        cjk_text = cjk_text.replace(phrase, " ")
    for run in _CJK_RUN.findall(cjk_text):
        if len(run) == 1:
            terms.append(run)
        else:
            terms.extend(run[i : i + 2] for i in range(len(run) - 1))
    return list(dict.fromkeys(terms))


def doc_score(doc: Doc) -> float | None:
    data = doc.data if isinstance(doc.data, dict) else {}
    raw = data.get("score")
    try:
        return float(raw) if raw is not None else None
    except (TypeError, ValueError):
        return None


def _term_hit(term: str, haystack: str) -> bool:
    if term.isascii():
        return re.search(rf"(?<![a-z0-9]){re.escape(term)}(?![a-z0-9])", haystack) is not None
    return term in haystack


def is_relevant(query: str, doc: Doc, terms: list[str] | None = None) -> bool:
    terms = core_terms(query) if terms is None else terms
    if not terms:
        return True
    score = doc_score(doc)
    if score is not None and score >= _score_threshold():
        return True
    haystack = f"{doc.title or ''}\n{(doc.content or '')[:2000]}".lower()
    hits = sum(1 for term in terms if _term_hit(term, haystack))
    # 中文地点+话题（厦门/天气）只命中话题词不算相关；纯拉丁两词命中其一即可。
    has_cjk = any(not term.isascii() for term in terms)
    required = 2 if len(terms) >= 2 and (has_cjk or len(terms) > 2) else 1
    return hits >= required


def filter_relevant(query: str, docs: list[Doc]) -> list[Doc]:
    if not gate_enabled() or not docs:
        return list(docs)
    terms = core_terms(query)
    if not terms:
        return list(docs)
    return [doc for doc in docs if is_relevant(query, doc, terms)]


__all__ = [
    "core_terms",
    "doc_score",
    "filter_relevant",
    "gate_enabled",
    "is_relevant",
]
