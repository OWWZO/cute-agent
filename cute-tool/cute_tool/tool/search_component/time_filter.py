# -*- coding: utf-8 -*-
"""搜索日期筛选、图片能力与来源时效的统一协议工具。"""

from __future__ import annotations

import re
import time
import calendar
from datetime import date, datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from typing import Any, Iterable
from urllib.parse import unquote


MODE_PROVIDER = "provider"
MODE_QUERY = "query"
MODE_UNSUPPORTED = "unsupported"
IMAGE_DISABLED = "disabled"


def _cap(
    name: str,
    *,
    exact: bool = False,
    relative: bool = False,
    query_hint: bool = True,
    images: bool = False,
    favicon: bool = True,
    author: bool = True,
    published: bool = True,
) -> dict[str, Any]:
    return {
        "provider": name,
        "supports_exact_date_range": exact,
        "supports_relative_date_range": relative,
        "supports_query_hint": query_hint,
        "supports_images": images,
        "supports_favicon": favicon,
        "supports_author": author,
        "supports_published_date": published,
    }


PROVIDER_CAPABILITIES: dict[str, dict[str, Any]] = {
    "exa": _cap("exa", exact=True, images=True),
    "tavily": _cap("tavily", exact=True, images=True),
    "tavily-keyless": _cap("tavily-keyless", exact=True, images=True),
    "brave": _cap(
        "brave", exact=True, author=False, published=True
    ),
    "firecrawl": _cap("firecrawl", exact=True, images=True),
    "firecrawl-public": _cap(
        "firecrawl-public", favicon=True, author=True, published=True
    ),
    "langsearch": _cap(
        "langsearch", relative=True, author=False, published=False
    ),
    "ddg": _cap("ddg", relative=True, author=False, published=False),
    "ddgs": _cap("ddgs", relative=True, author=False, published=False),
    "diffbot": _cap("diffbot"),
    "keenable": _cap(
        "keenable", exact=True, favicon=False, author=False, published=True
    ),
    "anysearch": _cap("anysearch"),
    "grok": _cap("grok", author=False),
    "gpt": _cap("gpt", author=False),
    "exa-mcp": _cap(
        "exa-mcp", favicon=False, author=False, published=False
    ),
    "parallel-mcp": _cap(
        "parallel-mcp", favicon=False, author=False, published=False
    ),
    "bing": _cap("bing"),
    "jina": _cap("jina", favicon=False),
    "sogou": _cap("sogou", favicon=False),
    "serp": _cap("serp"),
}

_ENGINE_ALIASES = {
    "bing-search": "bing",
    "search_pro_jina": "jina",
    "search_pro_sogou": "sogou",
    "serper": "serp",
}


def capability(provider: str) -> dict[str, Any]:
    key = (provider or "").strip().lower()
    key = _ENGINE_ALIASES.get(key, key)
    return PROVIDER_CAPABILITIES.get(
        key,
        _cap(key, query_hint=False, favicon=False, author=False, published=False),
    )


def validate_iso_date(value: Any, field: str = "date") -> str | None:
    text = str(value or "").strip()
    if not text:
        return None
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", text):
        raise ValueError(f"{field} 必须是 YYYY-MM-DD")
    try:
        date.fromisoformat(text)
    except ValueError as exc:
        raise ValueError(f"{field} 不是合法日期") from exc
    return text


def normalize_published_date(value: Any) -> str:
    """把 provider 日期统一成 YYYY-MM-DD；无法解析时返回 unknown。"""
    if value is None:
        return "unknown"
    if isinstance(value, (int, float)):
        seconds = float(value)
        if seconds <= 0:
            return "unknown"
        if seconds > 10_000_000_000:
            seconds /= 1000
        try:
            return datetime.fromtimestamp(seconds, tz=timezone.utc).date().isoformat()
        except (OverflowError, OSError, ValueError):
            return "unknown"
    text = str(value).strip()
    if not text or text.lower() == "unknown":
        return "unknown"
    if re.fullmatch(r"\d{10,13}", text):
        return normalize_published_date(int(text))
    if re.fullmatch(r"\d{4}-\d{2}-\d{2}.*", text):
        try:
            return date.fromisoformat(text[:10]).isoformat()
        except ValueError:
            pass
    iso = text.replace("Z", "+00:00")
    try:
        return datetime.fromisoformat(iso).date().isoformat()
    except ValueError:
        pass
    for pattern in (
        "%Y/%m/%d",
        "%Y.%m.%d",
        "%Y年%m月%d日",
        "%b %d, %Y",
        "%B %d, %Y",
    ):
        try:
            return datetime.strptime(text, pattern).date().isoformat()
        except ValueError:
            continue
    try:
        return parsedate_to_datetime(text).date().isoformat()
    except (TypeError, ValueError, OverflowError):
        return "unknown"


def append_query_date_hint(
    query: str, start_date: str | None, end_date: str | None
) -> str:
    start = (start_date or "").strip()
    end = (end_date or "").strip()
    if not start and not end:
        return query
    if start and end:
        phrase = f"(published from {start} to {end})"
    elif start:
        phrase = f"(published on or after {start})"
    else:
        phrase = f"(published on or before {end})"
    return f"{query} {phrase}".strip()


def relative_window(
    start_date: str | None, end_date: str | None
) -> str | None:
    if not start_date or not end_date:
        return None
    try:
        start = date.fromisoformat(start_date)
        end = date.fromisoformat(end_date)
    except ValueError:
        return None
    if start == end:
        return "day"
    if (end - start).days == 6:
        return "week"
    next_month = start.month % 12 + 1
    next_month_year = start.year + (1 if start.month == 12 else 0)
    next_month_day = min(
        start.day, calendar.monthrange(next_month_year, next_month)[1]
    )
    if end == date(next_month_year, next_month, next_month_day) - timedelta(days=1):
        return "month"
    try:
        next_year_day = min(
            start.day, calendar.monthrange(start.year + 1, start.month)[1]
        )
        next_year = date(start.year + 1, start.month, next_year_day)
        if end == next_year - timedelta(days=1):
            return "year"
    except ValueError:
        pass
    return None


def time_filter_mode(
    provider: str, start_date: str | None, end_date: str | None
) -> str | None:
    if not start_date and not end_date:
        return None
    cap = capability(provider)
    if cap["supports_exact_date_range"]:
        return MODE_PROVIDER
    if cap["supports_relative_date_range"] and relative_window(
        start_date, end_date
    ):
        return MODE_PROVIDER
    return MODE_QUERY if cap["supports_query_hint"] else MODE_UNSUPPORTED


def build_time_filter(
    provider: str,
    start_date: str | None,
    end_date: str | None,
    *,
    mode: str | None = None,
    reason: str = "",
) -> dict[str, Any] | None:
    if not start_date and not end_date:
        return None
    resolved_mode = mode or time_filter_mode(provider, start_date, end_date)
    result: dict[str, Any] = {}
    if start_date:
        result["startDate"] = start_date
    if end_date:
        result["endDate"] = end_date
    result["applied"] = resolved_mode != MODE_UNSUPPORTED
    result["mode"] = resolved_mode
    if reason:
        result["reason"] = reason
    return result


def build_image_result(
    provider: str,
    requested: bool,
    *,
    applied: bool | None = None,
    mode: str | None = None,
    reason: str = "",
) -> dict[str, Any]:
    if not requested:
        return {
            "requested": False,
            "applied": False,
            "mode": IMAGE_DISABLED,
        }
    cap = capability(provider)
    resolved_applied = (
        bool(applied)
        if applied is not None
        else bool(cap["supports_images"])
    )
    resolved_mode = mode or (
        MODE_PROVIDER if resolved_applied else MODE_UNSUPPORTED
    )
    result: dict[str, Any] = {
        "requested": True,
        "applied": resolved_applied,
        "mode": resolved_mode,
    }
    if reason:
        result["reason"] = reason
    elif not resolved_applied:
        result["reason"] = "provider does not support image URLs"
    return result


def date_scope_from_actions(actions: Iterable[Any]) -> dict[str, str] | None:
    starts: list[str] = []
    ends: list[str] = []
    for action in actions:
        if getattr(action, "type", None) != "search":
            continue
        start = getattr(action, "start_date", None)
        end = getattr(action, "end_date", None)
        if start:
            starts.append(str(start))
        if end:
            ends.append(str(end))
    if not starts and not ends:
        return None
    scope: dict[str, str] = {}
    if starts:
        scope["startDate"] = min(starts)
    if ends:
        scope["endDate"] = max(ends)
    return scope


def resolve_search_scope(
    action: Any, chapter_scope: dict[str, str] | None
) -> dict[str, str] | None:
    explicit_start = str(getattr(action, "start_date", None) or "").strip()
    explicit_end = str(getattr(action, "end_date", None) or "").strip()
    scope_start = (chapter_scope or {}).get("startDate", "")
    scope_end = (chapter_scope or {}).get("endDate", "")
    start = explicit_start or scope_start
    end = explicit_end or scope_end
    if not start and not end:
        return None
    return {
        key: value
        for key, value in (("startDate", start), ("endDate", end))
        if value
    }


def explicit_dates_within_scope(
    start_date: str | None,
    end_date: str | None,
    scope: dict[str, str] | None,
) -> bool:
    start = (start_date or "").strip()
    end = (end_date or "").strip()
    if not start and not end:
        return True
    if not scope:
        return False
    scope_start = (scope.get("startDate") or "").strip()
    scope_end = (scope.get("endDate") or "").strip()
    if start and scope_start and start < scope_start:
        return False
    if end and scope_end and end > scope_end:
        return False
    if start and end and start > end:
        return False
    return True


def date_scope_match(
    scope: dict[str, str] | None, published_date: Any
) -> str | None:
    if not scope:
        return None
    normalized = normalize_published_date(published_date)
    if normalized == "unknown":
        return "unknown"
    published = date.fromisoformat(normalized)
    start = (scope.get("startDate") or "").strip()
    end = (scope.get("endDate") or "").strip()
    if start and published < date.fromisoformat(start):
        return "outside"
    if end and published > date.fromisoformat(end):
        return "outside"
    return "inside"


def extract_year(published_date: Any) -> str | None:
    normalized = normalize_published_date(published_date)
    if normalized == "unknown":
        return None
    return normalized[:4]


def current_date_context() -> tuple[str, str]:
    now = datetime.now().astimezone()
    return now.strftime("%Y-%m-%d"), now.tzname() or "UTC"


__all__ = [
    "IMAGE_DISABLED",
    "MODE_PROVIDER",
    "MODE_QUERY",
    "MODE_UNSUPPORTED",
    "PROVIDER_CAPABILITIES",
    "append_query_date_hint",
    "build_image_result",
    "build_time_filter",
    "capability",
    "current_date_context",
    "date_scope_from_actions",
    "date_scope_match",
    "explicit_dates_within_scope",
    "extract_year",
    "normalize_published_date",
    "relative_window",
    "resolve_search_scope",
    "time_filter_mode",
    "validate_iso_date",
]
