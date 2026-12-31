# -*- coding: utf-8 -*-
"""统一搜索调度器。

fallback：按顺序调用，异常、空结果或零相关结果继续下一个，适合
/web_search 与 DeepSearch auto。
fanout：并发调用多个 provider，隔离单个失败，过滤零相关后合并去重，
适合显式多引擎检索。
额度错误（402/429 等 quota）触发进程内熔断：一段时间内直接跳过该
provider，不再每轮重试烧时间。
"""

import asyncio
import os
import time
from dataclasses import dataclass, field
from typing import Awaitable, Callable, Sequence

from loguru import logger

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import (
    SearchBase,
    SearchProviderError,
)
from cute_tool.tool.search_component.core.normalize import dedupe_docs
from cute_tool.tool.search_component.core.relevance import (
    doc_score,
    filter_relevant,
)
from cute_tool.tool.search_component.core.registry import (
    SearchRegistry,
    get_default_registry,
)
from cute_tool.tool.search_component.time_filter import time_filter_mode


@dataclass
class SearchAttempt:
    provider: str
    status: str
    hits: int = 0
    duration_ms: int = 0
    error: str = ""


@dataclass
class SearchResult:
    docs: list[Doc] = field(default_factory=list)
    provider: str = ""
    attempts: list[SearchAttempt] = field(default_factory=list)
    time_filter: dict | None = None
    image_result: dict | None = None


def _safe_error(exc: BaseException) -> str:
    """日志里只保留一行错误，避免请求头或长响应体进入日志。"""
    return " ".join(str(exc).splitlines())[:300]


ContentResolver = Callable[..., Awaitable[list[Doc]]]

# provider -> 熔断截止时刻（monotonic）。进程内共享，重启即清。
_quota_blocked_until: dict[str, float] = {}


def _quota_circuit_seconds() -> float:
    try:
        return max(
            0.0, float(os.getenv("SEARCH_QUOTA_CIRCUIT_SECONDS", "1800"))
        )
    except ValueError:
        return 1800.0


def _is_quota_error(exc: BaseException) -> bool:
    if isinstance(exc, SearchProviderError) and exc.kind == "quota":
        return True
    text = str(exc).lower()
    return "http 402" in text or "http 429" in text


def _circuit_open(provider: str) -> bool:
    until = _quota_blocked_until.get(provider, 0.0)
    if until <= time.monotonic():
        _quota_blocked_until.pop(provider, None)
        return False
    return True


def _trip_quota_circuit(provider: str, error: str) -> None:
    seconds = _quota_circuit_seconds()
    if seconds <= 0:
        return
    _quota_blocked_until[provider] = time.monotonic() + seconds
    logger.warning(
        f"search provider quota circuit open provider={provider} "
        f"skip_seconds={int(seconds)} error={error}"
    )


def reset_quota_circuit() -> None:
    """清空额度熔断（测试与人工恢复用）。"""
    _quota_blocked_until.clear()


def _scores(docs: list[Doc]) -> list[float]:
    return [
        round(score, 3)
        for doc in docs
        if (score := doc_score(doc)) is not None
    ]


class SearchRouter:
    def __init__(
        self,
        registry: SearchRegistry | None = None,
        timeout_seconds: float | None = None,
    ):
        self._registry = registry or get_default_registry()
        raw_timeout = (
            timeout_seconds
            if timeout_seconds is not None
            else os.getenv("SEARCH_PROVIDER_TIMEOUT_SECONDS", "15")
        )
        try:
            self._timeout = max(0.1, float(raw_timeout))
        except (TypeError, ValueError):
            self._timeout = 15.0

    def _resolve(
        self, providers: Sequence[str | SearchBase]
    ) -> list[tuple[str, SearchBase]]:
        resolved: list[tuple[str, SearchBase]] = []
        for item in providers:
            if isinstance(item, str):
                name = item.strip().lower()
                if not name:
                    continue
                resolved.append((name, self._registry.create(name)))
                continue
            name = str(getattr(item, "_engine", "") or item.__class__.__name__)
            resolved.append((name, item))
        return resolved

    async def _call(
        self,
        provider: SearchBase,
        *,
        query: str,
        request_id: str | None,
        limit: int | None,
        allowed_domains: list[str] | None = None,
        blocked_domains: list[str] | None = None,
        start_date: str | None = None,
        end_date: str | None = None,
        include_images: bool = False,
    ) -> list[Doc]:
        docs = await asyncio.wait_for(
            provider.search(
                query=query,
                request_id=request_id,
                limit=limit,
                allowed_domains=allowed_domains or [],
                blocked_domains=blocked_domains or [],
                start_date=start_date,
                end_date=end_date,
                include_images=include_images,
            ),
            timeout=self._timeout,
        )
        return list(docs or [])

    @staticmethod
    def _result_meta(docs: list[Doc]) -> tuple[dict | None, dict | None]:
        time_filter = None
        image_result = None
        for doc in docs:
            data = doc.data if isinstance(doc.data, dict) else {}
            if time_filter is None and isinstance(data.get("timeFilter"), dict):
                time_filter = data["timeFilter"]
            if image_result is None and isinstance(data.get("imageResult"), dict):
                image_result = data["imageResult"]
            if time_filter is not None and image_result is not None:
                break
        return time_filter, image_result

    def auto_providers(self) -> list[str]:
        return [
            name
            for name in self._registry.auto_order()
            if not _circuit_open(name)
        ]

    async def fallback(
        self,
        query: str,
        providers: Sequence[str | SearchBase],
        request_id: str | None = None,
        limit: int | None = None,
        allowed_domains: list[str] | None = None,
        blocked_domains: list[str] | None = None,
        start_date: str | None = None,
        end_date: str | None = None,
        include_images: bool = False,
        content_resolver: ContentResolver | None = None,
    ) -> SearchResult:
        """顺序回退：异常或空结果继续，全部为空返回空，全部异常抛错。"""
        resolved = self._resolve(providers)
        if not resolved:
            raise SearchProviderError(
                "no search providers configured",
                kind="config",
                retryable=False,
            )
        if start_date or end_date:
            rank = {"provider": 0, "query": 1, "unsupported": 2}
            resolved.sort(
                key=lambda item: rank.get(
                    time_filter_mode(item[0], start_date, end_date) or "unsupported",
                    2,
                )
            )

        attempts: list[SearchAttempt] = []
        first_empty_provider = ""
        for name, provider in resolved:
            if _circuit_open(name):
                attempts.append(
                    SearchAttempt(provider=name, status="circuit_open")
                )
                logger.info(
                    f"search provider skipped (quota circuit) "
                    f"provider={name} query={query!r}"
                )
                continue
            started = time.monotonic()
            try:
                docs = await self._call(
                    provider,
                    query=query,
                    request_id=request_id,
                    limit=limit,
                    allowed_domains=allowed_domains,
                    blocked_domains=blocked_domains,
                    start_date=start_date,
                    end_date=end_date,
                    include_images=include_images,
                )
            except Exception as exc:
                duration_ms = int((time.monotonic() - started) * 1000)
                error = _safe_error(exc)
                attempts.append(
                    SearchAttempt(
                        provider=name,
                        status="error",
                        duration_ms=duration_ms,
                        error=error,
                    )
                )
                logger.warning(
                    f"search provider failed provider={name} "
                    f"query={query!r} duration_ms={duration_ms} "
                    f"error={error}"
                )
                if _is_quota_error(exc):
                    _trip_quota_circuit(name, error)
                continue

            duration_ms = int((time.monotonic() - started) * 1000)
            raw_hits = len(docs)
            docs = dedupe_docs(
                docs,
                keep_empty_content=content_resolver is not None,
            )
            relevant_docs = filter_relevant(query, docs)
            if docs and not relevant_docs:
                attempts.append(
                    SearchAttempt(
                        provider=name,
                        status="irrelevant",
                        hits=raw_hits,
                        duration_ms=duration_ms,
                    )
                )
                if not first_empty_provider:
                    first_empty_provider = name
                logger.warning(
                    f"search provider zero relevant provider={name} "
                    f"query={query!r} hits={raw_hits} "
                    f"scores={_scores(docs)} "
                    f"date_scope={start_date}..{end_date} "
                    f"duration_ms={duration_ms}, try next provider"
                )
                continue
            if len(relevant_docs) < len(docs):
                logger.info(
                    f"search relevance gate dropped provider={name} "
                    f"query={query!r} kept={len(relevant_docs)}/{len(docs)}"
                )
            docs = relevant_docs
            if docs and content_resolver is not None:
                try:
                    docs = await content_resolver(
                        docs,
                        request_id=request_id,
                    )
                    docs = dedupe_docs(docs)
                except Exception as exc:
                    logger.warning(
                        f"search content resolver failed provider={name} "
                        f"error={_safe_error(exc)}"
                    )
                    docs = dedupe_docs(docs)
            # 正文补抓后可能变空/变相关性不明，以补抓前闸门结果为准；
            # 这里只按最终有无文档记状态。
            status = "ok" if docs else "empty"
            attempts.append(
                SearchAttempt(
                    provider=name,
                    status=status,
                    hits=len(docs),
                    duration_ms=duration_ms,
                )
            )
            if docs:
                logger.info(
                    f"search fallback hit provider={name} query={query!r} "
                    f"hits={len(docs)} scores={_scores(docs)} "
                    f"date_scope={start_date}..{end_date} "
                    f"duration_ms={duration_ms}"
                )
                time_filter, image_result = self._result_meta(docs)
                return SearchResult(
                    docs=docs,
                    provider=name,
                    attempts=attempts,
                    time_filter=time_filter,
                    image_result=image_result,
                )
            if not first_empty_provider:
                first_empty_provider = name

        if attempts and all(
            attempt.status == "error" for attempt in attempts
        ):
            raise SearchProviderError(
                "all search providers failed",
                kind="all_failed",
                attempts=attempts,
            )
        return SearchResult(
            docs=[],
            provider=first_empty_provider,
            attempts=attempts,
        )

    async def fanout(
        self,
        query: str,
        providers: Sequence[str | SearchBase],
        request_id: str | None = None,
        limit: int | None = None,
        allowed_domains: list[str] | None = None,
        blocked_domains: list[str] | None = None,
        start_date: str | None = None,
        end_date: str | None = None,
        include_images: bool = False,
        content_resolver: ContentResolver | None = None,
    ) -> list[Doc]:
        """并发检索：单个 provider 失败不影响其他结果，合并后统一去重。"""
        resolved = self._resolve(providers)
        if not resolved:
            return []

        async def _run(name: str, provider: SearchBase) -> list[Doc]:
            if _circuit_open(name):
                logger.info(
                    f"search provider skipped (quota circuit) "
                    f"provider={name} query={query!r}"
                )
                return []
            started = time.monotonic()
            try:
                docs = await self._call(
                    provider,
                    query=query,
                    request_id=request_id,
                    limit=limit,
                    allowed_domains=allowed_domains,
                    blocked_domains=blocked_domains,
                    start_date=start_date,
                    end_date=end_date,
                    include_images=include_images,
                )
            except Exception as exc:
                duration_ms = int((time.monotonic() - started) * 1000)
                error = _safe_error(exc)
                logger.warning(
                    f"search provider failed provider={name} "
                    f"query={query!r} duration_ms={duration_ms} "
                    f"error={error}"
                )
                if _is_quota_error(exc):
                    _trip_quota_circuit(name, error)
                return []
            relevant_docs = filter_relevant(query, docs)
            logger.info(
                f"search provider completed provider={name} "
                f"query={query!r} hits={len(docs)} "
                f"relevant={len(relevant_docs)} scores={_scores(docs)} "
                f"date_scope={start_date}..{end_date} "
                f"duration_ms={int((time.monotonic() - started) * 1000)}"
            )
            return relevant_docs

        results = await asyncio.gather(
            *(_run(name, provider) for name, provider in resolved)
        )
        docs = [doc for group in results for doc in group]
        docs = dedupe_docs(
            docs,
            keep_empty_content=content_resolver is not None,
        )
        if content_resolver is not None and docs:
            try:
                docs = await content_resolver(
                    docs,
                    request_id=request_id,
                )
            except Exception as exc:
                logger.warning(
                    "search content resolver failed during fanout: "
                    f"{_safe_error(exc)}"
                )
        return dedupe_docs(docs)


__all__ = [
    "SearchAttempt",
    "SearchResult",
    "SearchRouter",
    "reset_quota_circuit",
]
