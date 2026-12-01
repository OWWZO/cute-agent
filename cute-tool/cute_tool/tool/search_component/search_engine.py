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
from loguru import logger
from abc import ABC, abstractmethod
from typing import Any, List
from urllib.parse import quote
import aiohttp
from bs4 import BeautifulSoup
import trafilatura

try:
    from ddgs import DDGS
except ImportError:
    DDGS = None

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.domain_filters import apply_domain_filters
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

    @staticmethod
    async def _fetch_content_with_jina_reader(source_url: str, timeout: int) -> str:
        """优先通过 Jina Reader 抓取清洗后的正文。"""
        if not _search_url_ok(source_url):
            return ""
        headers = {
            "Content-Type": "application/json",
            "X-Return-Format": "text",
            "X-Timeout": str(timeout),
        }
        jina_api_key = (os.getenv("JINA_API_KEY") or "").strip()
        if jina_api_key:
            headers["Authorization"] = f"Bearer {jina_api_key}"
        client_timeout = aiohttp.ClientTimeout(connect=5, total=timeout)
        try:
            async with aiohttp.ClientSession() as session:
                async with session.post(
                    "https://r.jina.ai/",
                    **_request_kwargs(
                        json={"url": source_url},
                        headers=headers,
                        timeout=client_timeout,
                    ),
                ) as response:
                    if response.status != 200:
                        logger.debug(f"jina reader skipped: status={response.status}")
                        return ""
                    content = (await response.text()).strip()
                    return content
        except Exception as e:
            logger.debug(f"jina reader error: {e}")
            return ""

    @staticmethod
    async def _fetch_content_with_direct_http(source_url: str, timeout: int) -> str:
        """Jina Reader 不可用时，直接抓取并提取网页正文。"""
        if not _search_url_ok(source_url):
            return ""
        client_timeout = aiohttp.ClientTimeout(connect=5, total=timeout)
        try:
            async with aiohttp.ClientSession() as session:
                async with session.get(
                    source_url,
                    **_request_kwargs(timeout=client_timeout),
                ) as response:
                    content_type = (response.content_type or "").lower()
                    if content_type not in [
                        "text/html",
                        "application/xhtml+xml",
                        "text/plain",
                        "text/xml",
                        "application/json",
                        "application/xml",
                        "application/octet-stream",
                    ]:
                        logger.debug(
                            f"parser content-type not supported: {response.content_type}"
                        )
                        return ""
                    raw_bytes = await response.read()
        except Exception as e:
            logger.debug(f"parser error: {e}")
            return ""

        try:
            raw_text = raw_bytes.decode("utf-8")
        except UnicodeDecodeError:
            raw_text = raw_bytes.decode("gb2312", errors="ignore")

        if content_type in {"text/html", "application/xhtml+xml"}:
            try:
                extracted = trafilatura.extract(
                    raw_text,
                    url=source_url,
                    output_format="markdown",
                    include_comments=False,
                    include_tables=True,
                    include_links=True,
                )
            except Exception as e:
                logger.debug(f"trafilatura error: {e}")
                extracted = None
            if extracted and extracted.strip():
                return extracted.strip()

        soup = BeautifulSoup(raw_text, "html.parser")
        return soup.get_text(" ", strip=True)

    @staticmethod
    @timer()
    async def parser(docs: List[Doc], timeout: int = 15, **kwargs) -> List[Doc]:
        use_jina_reader = kwargs.get("use_jina_reader", True)

        async def _resolve_content(doc: Doc) -> str:
            # Jina 负责清洗正文但属于外部依赖；空结果或异常时必须回退直连，不能丢弃搜索命中。
            # 深度搜索默认改为直连抓取，只有显式开启时才尝试 Jina Reader。
            if use_jina_reader:
                jina_timeout = int(os.getenv("JINA_READER_TIMEOUT", timeout))
                jina_content = await SearchBase._fetch_content_with_jina_reader(
                    doc.link, jina_timeout
                )
                if jina_content and jina_content.strip():
                    return jina_content.strip()
            direct_content = await SearchBase._fetch_content_with_direct_http(
                doc.link, timeout
            )
            return direct_content.strip() if direct_content else ""

        async with asyncio.TaskGroup() as tg:
            tasks = [tg.create_task(_resolve_content(doc)) for doc in docs]

        for doc, task in zip(docs, tasks):
            result = task.result()
            if result:
                doc.content = result
        return docs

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
            parse_content=kwargs.pop("parse_content", True),
            use_jina_reader=kwargs.pop("use_jina_reader", True),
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

        def _run_text_search() -> List[dict]:
            client_kwargs: dict[str, Any] = {"timeout": self._timeout}
            proxy = _configured_proxy()
            if proxy:
                client_kwargs["proxy"] = proxy
            client = DDGS(**client_kwargs)
            results = client.text(
                filtered_query,
                region=self._region,
                safesearch=self._safesearch,
                max_results=self._resolve_count(limit),
            )
            return list(results) if results else []

        raw_results = await asyncio.to_thread(_run_text_search)
        return [
            Doc(
                doc_type="web_page",
                content=item.get("body", "") or item.get("snippet", ""),
                title=item.get("title", ""),
                link=item.get("href", item.get("url", "")),
                data={"search_engine": self._engine},
            )
            for item in raw_results
            if item.get("href", item.get("url", ""))
        ]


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
                return [
                    Doc(
                        doc_type="web_page",
                        content=item.get("snippet", ""),
                        title=item.get("name", ""),
                        link=item.get("url", ""),
                        data={"search_engine": self._engine},
                    )
                    for item in result.get("webPages", {}).get("value", [])
                ]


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
                    return [
                        Doc(
                            doc_type="web_page",
                            content=item.get("content", ""),
                            title=item.get("title", ""),
                            link=item.get("link", ""),
                            data={"search_engine": self._engine},
                        )
                        for item in result.get("search_result", [])
                    ]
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
                    return [
                        Doc(
                            doc_type="web_page",
                            content=item.get("content", ""),
                            title=item.get("title", ""),
                            link=item.get("url", ""),
                            data={"search_engine": self._engine},
                        )
                        for item in result.get("data", [])
                    ]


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
                return [
                    Doc(
                        doc_type="web_page",
                        content=item.get("snippet", ""),
                        title=item.get("title", ""),
                        link=item.get("link", ""),
                        data={"search_engine": self._engine},
                    )
                    for item in result.get("organic", [])
                ]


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
        body = {
            "query": query,
            "numResults": self._resolve_count(limit),
            "useAutoprompt": True,
            "contents": {"text": {"maxCharacters": 20000}},
        }
        if allowed_domains:
            body["includeDomains"] = allowed_domains
        if blocked_domains:
            body["excludeDomains"] = blocked_domains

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
                        logger.error(f"Exa search failed: status={response.status}")
                        return []

                    data = await response.json()
                    results = data.get("results", [])

                    return [
                        Doc(
                            doc_type="web_page",
                            content=item.get("text", "")
                            or item.get("extract", "")
                            or "",
                            title=item.get("title", ""),
                            link=item.get("url", ""),
                            data={
                                "search_engine": self._engine,
                                "score": item.get("score"),
                            },
                        )
                        for item in results
                    ]
        except Exception as e:
            logger.error(f"Exa search error: {e}")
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
            parse_content=False,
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
            parse_content=kwargs.pop("parse_content", True),
            use_jina_reader=kwargs.pop("use_jina_reader", True),
        )
