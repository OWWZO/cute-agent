# -*- coding: utf-8 -*-
"""各搜索引擎共用的域名过滤语法。"""


def apply_domain_filters(
    query: str,
    allowed_domains: list[str] | None,
    blocked_domains: list[str] | None,
) -> str:
    """按 Java SearchSupport 的 site 语法拼接域名过滤。"""
    allowed = [item.strip() for item in (allowed_domains or []) if item.strip()]
    blocked = [item.strip() for item in (blocked_domains or []) if item.strip()]
    parts: list[str] = []
    if allowed:
        parts.append("(" + " OR ".join(f"site:{item}" for item in allowed) + ")")
    parts.extend(f"-site:{item}" for item in blocked)
    parts.append(query)
    return " ".join(parts).strip()


__all__ = ["apply_domain_filters"]
