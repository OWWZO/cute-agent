# -*- coding: utf-8 -*-
# =====================
#
# Author: liumin.423
# Date:   2025/7/9
# =====================
"""多搜索引擎实现。

引擎：DDG / Bing / Jina / Sogou / Serper / Exa。
回退、并发和去重统一由 core.SearchRouter 负责；MixSearch 仅保留兼容壳。
"""

import asyncio
import json
import os
from datetime import date, datetime, time, timezone
from loguru import logger
from abc import ABC, abstractmethod
from typing import Any, List
from urllib.parse import quote
import aiohttp

try:
    from ddgs import DDGS
except ImportError:
    DDGS = None

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.errors import SearchProviderError
from cute_tool.tool.search_component.domain_filters import apply_domain_filters
from cute_tool.tool.search_component.providers.common import (
    extract_image_urls,
    first_non_blank,
    normalize_doc,
)
from cute_tool.tool.search_component.time_filter import (
    append_query_date_hint,
    build_image_result,
    build_time_filter,
    relative_window,
)
from cute_tool.util.log_util import timer


def _search_url_ok(url) -> bool:
    """校验 URL 是否可被 aiohttp 请求（避免 InvalidUrlClientError）。"""
    if not url or not str(url).strip():
        return False
    s = str(url).strip()
    return s.startswith(("http://", "https://"))


def _configured_proxy() -> str | None:
    """读取 DeepSearch/WebFetch 共用的网页出站代理。"""
    proxy = os.getenv("PROXY", "").strip()
    return proxy or None


def _request_kwargs(**kwargs):
    """为 aiohttp 请求补充显式代理，避免依赖进程级代理环境变量。"""
    proxy = _configured_proxy()
    if proxy:
        kwargs["proxy"] = proxy
    return kwargs


class SearchBase(ABC):
    """搜索引擎基类：统一 count/timeout，子类实现 search。"""

    def __init__(self):
        self._count = int(os.getenv("SEARCH_COUNT", 10))
        self._timeout = int(os.getenv("SEARCH_TIMEOUT", 99999))
        # 单 URL 抓取超时（秒），过大会导致墙内访问 Reddit/Threads/X 等长时间挂起后卡死
        self._parser_timeout = int(os.getenv("SEARCH_PARSER_TIMEOUT", 15))
        self._use_jd_gateway = os.getenv("USE_JD_SEARCH_GATEWAY", "true") == "true"

    @abstractmethod
    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        """抽象搜索方法：返回 Doc 列表。"""
        raise NotImplementedError

    def _resolve_count(self, limit: int | None = None) -> int:
        """调用方传入条数时优先使用，否则沿用 SEARCH_COUNT。"""
        return limit if limit and limit > 0 else self._count

    @timer()
    async def search_and_dedup(
        self, query: str, request_id: str = None, *args, **kwargs
    ) -> List[Doc]:
        """兼容入口：单 provider 搜索、抓取正文并去重，调度统一交给 router。"""
        from cute_tool.tool.search_component.core.router import SearchRouter

        return await SearchRouter().fanout(
            query=query,
            providers=[self],
            request_id=request_id,
            limit=kwargs.pop("limit", None),
            allowed_domains=kwargs.pop("allowed_domains", None),
            blocked_domains=kwargs.pop("blocked_domains", None),
            start_date=kwargs.pop("start_date", None),
            end_date=kwargs.pop("end_date", None),
            include_images=kwargs.pop("include_images", False),
        )


class DDGSearch(SearchBase):
    def __init__(self):
        super().__init__()
        self._engine = "ddg"
        self._region = os.getenv("DDG_REGION", "wt-wt")
        self._safesearch = os.getenv("DDG_SAFESEARCH", "moderate")

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        if DDGS is None:
            logger.warning("ddgs library not installed, skip ddg search")
            return []
        filtered_query = apply_domain_filters(
            query,
            kwargs.get("allowed_domains"),
            kwargs.get("blocked_domains"),
        )
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        window = relative_window(start_date, end_date)
        timelimit = {
            "day": "d",
            "week": "w",
            "month": "m",
            "year": "y",
        }.get(window) if window else None
        if start_date or end_date:
            if not timelimit:
                filtered_query = append_query_date_hint(
                    filtered_query, start_date, end_date
                )
        time_filter = (
            build_time_filter(self._engine, start_date, end_date)
            if timelimit
            else build_time_filter(
                self._engine,
                start_date,
                end_date,
                mode="query",
                reason="DDGS only maps exact relative windows",
            )
            if start_date or end_date
            else None
        )
        image_result = build_image_result(self._engine, include_images)

        def _run_text_search() -> List[dict]:
            client_kwargs: dict[str, Any] = {"timeout": self._timeout}
            proxy = _configured_proxy()
            if proxy:
                client_kwargs["proxy"] = proxy
            client = DDGS(**client_kwargs)
            search_kwargs: dict[str, Any] = {
                "region": self._region,
                "safesearch": self._safesearch,
                "max_results": self._resolve_count(limit),
            }
            if timelimit:
                search_kwargs["timelimit"] = timelimit
            results = client.text(filtered_query, **search_kwargs)
            return list(results) if results else []

        raw_results = await asyncio.to_thread(_run_text_search)
        docs = []
        for item in raw_results:
            if not isinstance(item, dict):
                continue
            doc = normalize_doc(
                item.get("title"),
                item.get("href", item.get("url", "")),
                item.get("body", "") or item.get("snippet", ""),
                self._engine,
                extra={
                    "publishedDate": first_non_blank(
                        item.get("publishedDate"),
                        item.get("published_date"),
                        item.get("date"),
                    ),
                    "author": item.get("author"),
                    "faviconUrl": item.get("favicon"),
                    "images": extract_image_urls(item.get("images")),
                    "timeFilter": time_filter,
                    "imageResult": image_result,
                },
            )
            if doc is not None:
                docs.append(doc)
        return docs


class BingSearch(SearchBase):
    def __init__(self):
        super().__init__()
        self._engine = "bing-search"
        self._url = os.getenv("BING_SEARCH_URL")
        self._api_key = os.getenv("BING_SEARCH_API_KEY")

        self.headers = {
            "Content-Type": "application/json",
        }
        self.set_auth()

    def set_auth(self):
        if self._use_jd_gateway:
            self.headers["Authorization"] = f"Bearer {self._api_key}"
        else:
            self.headers["Ocp-Apim-Subscription-Key"] = self._api_key

    def construct_body(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
    ):
        count = self._resolve_count(limit)
        if self._use_jd_gateway:
            return {
                "request_id": request_id,
                "model": self._engine,
                "messages": [{"role": "user", "content": query}],
                "count": count,
                "stream": False,
            }
        else:
            return {"q": query, "textDecorations": True, "count": count}

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        if not _search_url_ok(self._url):
            logger.warning(
                f"Bing search skipped: BING_SEARCH_URL not configured or invalid"
            )
            return []
        filtered_query = apply_domain_filters(
            query,
            kwargs.get("allowed_domains"),
            kwargs.get("blocked_domains"),
        )
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        if start_date or end_date:
            filtered_query = append_query_date_hint(
                filtered_query, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)
        body = self.construct_body(filtered_query, request_id, limit)
        async with aiohttp.ClientSession() as session:
            async with session.post(
                self._url,
                **_request_kwargs(
                    json=body,
                    headers=self.headers,
                    timeout=self._timeout,
                ),
            ) as response:
                result = json.loads(await response.text())
                docs = []
                for item in result.get("webPages", {}).get("value", []):
                    if not isinstance(item, dict):
                        continue
                    doc = normalize_doc(
                        item.get("name"),
                        item.get("url"),
                        item.get("snippet"),
                        self._engine,
                        extra={
                            "publishedDate": first_non_blank(
                                item.get("datePublished"),
                                item.get("publishedDate"),
                                item.get("date"),
                            ),
                            "author": item.get("author"),
                            "faviconUrl": first_non_blank(
                                item.get("favicon"), item.get("icon")
                            ),
                            "images": extract_image_urls(
                                item.get("images")
                            ),
                            "timeFilter": time_filter,
                            "imageResult": image_result,
                        },
                    )
                    if doc is not None:
                        docs.append(doc)
                return docs


class JinaSearch(BingSearch):
    def __init__(self):
        super().__init__()
        self._engine = "search_pro_jina"
        self._url = os.getenv("JINA_SEARCH_URL")
        self._api_key = os.getenv("JINA_SEARCH_API_KEY")

    def _build_search_url(self, query: str) -> str:
        """Jina Search 使用路径参数而不是 q 查询参数。"""
        return f"{self._url.rstrip('/')}/{quote(query, safe='')}"

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        if not _search_url_ok(self._url):
            logger.warning(
                f"Jina search skipped: JINA_SEARCH_URL not configured or invalid"
            )
            return []
        filtered_query = apply_domain_filters(
            query,
            kwargs.get("allowed_domains"),
            kwargs.get("blocked_domains"),
        )
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        if start_date or end_date:
            filtered_query = append_query_date_hint(
                filtered_query, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)
        if self._use_jd_gateway:
            body = self.construct_body(filtered_query, request_id, limit)
            async with aiohttp.ClientSession() as session:
                async with session.post(
                    self._url,
                    **_request_kwargs(
                        json=body,
                        headers=self.headers,
                        timeout=self._timeout,
                    ),
                ) as response:
                    result = json.loads(await response.text())
                    docs = []
                    for item in result.get("search_result", []):
                        if not isinstance(item, dict):
                            continue
                        doc = normalize_doc(
                            item.get("title"),
                            item.get("link") or item.get("url"),
                            item.get("content") or item.get("snippet"),
                            self._engine,
                            extra={
                                "publishedDate": first_non_blank(
                                    item.get("publishedDate"),
                                    item.get("datePublished"),
                                    item.get("date"),
                                ),
                                "author": item.get("author"),
                                "faviconUrl": first_non_blank(
                                    item.get("favicon"),
                                    item.get("icon"),
                                ),
                                "images": extract_image_urls(
                                    item.get("images")
                                ),
                                "timeFilter": time_filter,
                                "imageResult": image_result,
                            },
                        )
                        if doc is not None:
                            docs.append(doc)
                    return docs
        else:
            headers = {
                "Accept": "application/json",
                "Authorization": f"Bearer {self._api_key}",
            }
            search_url = self._build_search_url(filtered_query)
            async with aiohttp.ClientSession() as session:
                async with session.get(
                    search_url,
                    **_request_kwargs(headers=headers, timeout=self._timeout),
                ) as response:
                    if response.status != 200:
                        logger.error(
                            f"Jina search failed: status={response.status}, body={await response.text()}"
                        )
                        return []
                    result = await response.json(content_type=None)
                    docs = []
                    for item in result.get("data", []):
                        if not isinstance(item, dict):
                            continue
                        doc = normalize_doc(
                            item.get("title"),
                            item.get("url"),
                            item.get("content"),
                            self._engine,
                            extra={
                                "publishedDate": first_non_blank(
                                    item.get("publishedDate"),
                                    item.get("datePublished"),
                                    item.get("date"),
                                ),
                                "author": item.get("author"),
                                "faviconUrl": item.get("favicon"),
                                "images": extract_image_urls(
                                    item.get("images")
                                ),
                                "timeFilter": time_filter,
                                "imageResult": image_result,
                            },
                        )
                        if doc is not None:
                            docs.append(doc)
                    return docs


class SogouSearch(JinaSearch):
    def __init__(self):
        super().__init__()
        self._engine = "search_pro_sogou"
        self._url = os.getenv("SOGOU_SEARCH_URL")
        self._api_key = os.getenv("SOGOU_SEARCH_API_KEY")


class SerperSearch(JinaSearch):
    def __init__(self):
        super().__init__()
        self._engine = "serper"
        self._url = os.getenv("SERPER_SEARCH_URL")
        self._api_key = os.getenv("SERPER_SEARCH_API_KEY")
        self.set_auth()

    def set_auth(self):
        self.headers["X-API-KEY"] = self._api_key

    def construct_body(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
    ):
        return {
            "q": query,
            "count": self._resolve_count(limit),
        }

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        if not _search_url_ok(self._url):
            logger.warning(
                f"Serper search skipped: SERPER_SEARCH_URL not configured or invalid"
            )
            return []
        filtered_query = apply_domain_filters(
            query,
            kwargs.get("allowed_domains"),
            kwargs.get("blocked_domains"),
        )
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        if start_date or end_date:
            filtered_query = append_query_date_hint(
                filtered_query, start_date, end_date
            )
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)
        body = self.construct_body(filtered_query, request_id, limit)
        async with aiohttp.ClientSession() as session:
            async with session.post(
                self._url,
                **_request_kwargs(
                    json=body,
                    headers=self.headers,
                    timeout=self._timeout,
                ),
            ) as response:
                result = json.loads(await response.text())
                docs = []
                for item in result.get("organic", []):
                    if not isinstance(item, dict):
                        continue
                    doc = normalize_doc(
                        item.get("title"),
                        item.get("link"),
                        item.get("snippet"),
                        self._engine,
                        extra={
                            "publishedDate": first_non_blank(
                                item.get("date"),
                                item.get("publishedDate"),
                            ),
                            "author": item.get("author"),
                            "faviconUrl": item.get("favicon"),
                            "images": extract_image_urls(
                                item.get("images")
                            ),
                            "timeFilter": time_filter,
                            "imageResult": image_result,
                        },
                    )
                    if doc is not None:
                        docs.append(doc)
                return docs


class ExaSearch(SearchBase):
    def __init__(self):
        super().__init__()
        self._engine = "exa"
        self._url = os.getenv("EXA_SEARCH_URL", "https://api.exa.ai/search")
        self._api_key = os.getenv("EXA_API_KEY")
        self.headers = {
            "accept": "application/json",
            "content-type": "application/json",
            "x-api-key": self._api_key,
        }

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        if not _search_url_ok(self._url):
            logger.warning(
                f"Exa search skipped: EXA_SEARCH_URL not configured or invalid"
            )
            return []

        allowed_domains = kwargs.get("allowed_domains") or []
        blocked_domains = kwargs.get("blocked_domains") or []
        start_date = kwargs.get("start_date")
        end_date = kwargs.get("end_date")
        include_images = bool(kwargs.get("include_images"))
        max_content_chars = 20000
        contents: dict[str, Any] = {
            "text": {"maxCharacters": max_content_chars}
        }
        if include_images:
            contents["imageLinks"] = True
            contents["richImageLinks"] = True
        body = {
            "query": query,
            "numResults": self._resolve_count(limit),
            "useAutoprompt": True,
            "contents": contents,
        }
        if start_date:
            start = date.fromisoformat(start_date)
            body["startPublishedDate"] = datetime.combine(
                start, time.min, tzinfo=timezone.utc
            ).isoformat().replace("+00:00", "Z")
        if end_date:
            end = date.fromisoformat(end_date)
            body["endPublishedDate"] = datetime.combine(
                end, time.max, tzinfo=timezone.utc
            ).isoformat().replace("+00:00", "Z")
        if allowed_domains:
            body["includeDomains"] = allowed_domains
        if blocked_domains:
            body["excludeDomains"] = blocked_domains
        time_filter = build_time_filter(
            self._engine, start_date, end_date
        )
        image_result = build_image_result(self._engine, include_images)

        try:
            async with aiohttp.ClientSession() as session:
                async with session.post(
                    self._url,
                    **_request_kwargs(
                        json=body,
                        headers=self.headers,
                        timeout=self._timeout,
                    ),
                ) as response:
                    if response.status != 200:
                        # 不再把 402 额度死吞成空结果：抛 quota 错误让
                        # router 熔断本进程内的 exa，避免每轮重试。
                        kind = (
                            "quota"
                            if response.status in (402, 429)
                            else "auth"
                            if response.status in (401, 403)
                            else "network"
                            if response.status >= 500
                            else "http"
                        )
                        logger.error(
                            f"Exa search failed: status={response.status} "
                            f"query={query!r}"
                        )
                        raise SearchProviderError(
                            f"exa HTTP {response.status}",
                            provider="exa",
                            kind=kind,
                            retryable=response.status >= 500,
                        )

                    data = await response.json()
                    results = data.get("results", [])

                    docs = []
                    for item in results:
                        content = (
                            item.get("text", "")
                            or item.get("extract", "")
                            or ""
                        )
                        images = []
                        nested_contents = item.get("contents")
                        for key in (
                            "imageLinks",
                            "richImageLinks",
                            "images",
                        ):
                            for url in extract_image_urls(item.get(key)):
                                if url not in images:
                                    images.append(url)
                            if isinstance(nested_contents, dict):
                                for url in extract_image_urls(
                                    nested_contents.get(key)
                                ):
                                    if url not in images:
                                        images.append(url)
                        single_image = item.get("image")
                        if (
                            isinstance(single_image, str)
                            and single_image.startswith(("http://", "https://"))
                            and single_image not in images
                        ):
                            images.append(single_image)
                        doc = normalize_doc(
                            item.get("title"),
                            item.get("url"),
                            content,
                            self._engine,
                            extra={
                                "score": item.get("score"),
                                "content_truncated": (
                                    len(content) >= max_content_chars
                                ),
                                "faviconUrl": item.get("favicon"),
                                "publishedDate": item.get("publishedDate")
                                or item.get("published_date"),
                                "author": item.get("author"),
                                "canonicalUrl": item.get("canonicalUrl"),
                                "images": images[:6],
                                "timeFilter": time_filter,
                                "imageResult": image_result,
                            },
                        )
                        if doc is not None:
                            docs.append(doc)
                    return docs
        except SearchProviderError:
            raise
        except Exception as e:
            logger.error(f"Exa search error: {e} query={query!r}")
            return []


class MixSearch(BingSearch):
    """兼容壳：保留原类名与 use_* 开关，调度全部委托 SearchRouter。"""

    def __init__(self):
        super().__init__()
        self._engine = "mix_search"

    @staticmethod
    def _select_providers(
        use_ddg: bool = True,
        use_bing: bool = False,
        use_jina: bool = False,
        use_sogou: bool = False,
        use_serp: bool = False,
        use_exa: bool = False,
    ) -> List[str]:
        providers = []
        if use_ddg:
            providers.append("ddg")
        if use_bing:
            providers.append("bing")
        if use_jina:
            providers.append("jina")
        if use_sogou:
            providers.append("sogou")
        if use_serp:
            providers.append("serp")
        if use_exa:
            providers.append("exa")
        if not providers:
            raise ValueError("at least one search engine must be enabled")
        return providers

    async def search(
        self,
        query: str,
        request_id: str = None,
        use_ddg: bool = True,
        use_bing: bool = False,
        use_jina: bool = False,
        use_sogou: bool = False,
        use_serp: bool = False,
        use_exa: bool = False,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> List[Doc]:
        from cute_tool.tool.search_component.core.router import SearchRouter

        providers = self._select_providers(
            use_ddg=use_ddg,
            use_bing=use_bing,
            use_jina=use_jina,
            use_sogou=use_sogou,
            use_serp=use_serp,
            use_exa=use_exa,
        )
        return await SearchRouter().fanout(
            query=query,
            providers=providers,
            request_id=request_id,
            limit=limit,
            allowed_domains=kwargs.get("allowed_domains"),
            blocked_domains=kwargs.get("blocked_domains"),
            start_date=kwargs.get("start_date"),
            end_date=kwargs.get("end_date"),
            include_images=kwargs.get("include_images", False),
        )

    @timer()
    async def search_and_dedup(
        self, query: str, request_id: str = None, *args, **kwargs
    ) -> List[Doc]:
        from cute_tool.tool.search_component.core.router import SearchRouter

        providers = self._select_providers(
            use_ddg=kwargs.pop("use_ddg", True),
            use_bing=kwargs.pop("use_bing", False),
            use_jina=kwargs.pop("use_jina", False),
            use_sogou=kwargs.pop("use_sogou", False),
            use_serp=kwargs.pop("use_serp", False),
            use_exa=kwargs.pop("use_exa", False),
        )
        return await SearchRouter().fanout(
            query=query,
            providers=providers,
            request_id=request_id,
            limit=kwargs.pop("limit", None),
            allowed_domains=kwargs.pop("allowed_domains", None),
            blocked_domains=kwargs.pop("blocked_domains", None),
            start_date=kwargs.pop("start_date", None),
            end_date=kwargs.pop("end_date", None),
            include_images=kwargs.pop("include_images", False),
        )
