# -*- coding: utf-8 -*-
"""单网页抓取与正文提取能力。

下载 HTML → trafilatura/BeautifulSoup 抽正文 → 将完整内容返回给调用方。
"""

import asyncio
import os
import ssl
import re
import time
from dataclasses import dataclass, field
from typing import Any
from urllib.parse import unquote, urljoin, urlparse, urlunparse

import aiohttp
import trafilatura
from bs4 import BeautifulSoup

from cute_tool.model.protocal import WebFetchRequest
from cute_tool.tool.search_component.time_filter import (
    normalize_published_date,
)
from cute_tool.tool.document_fetch import (
    AnySearchExtractFetcher,
    DiffbotExtractFetcher,
    DocumentProviderContent,
    DocumentProviderError,
    DocumentRoute,
    ExaContentsFetcher,
    ExaMcpFetchFetcher,
    FirecrawlScrapeFetcher,
    JinaReaderFetcher,
    KeenableExtractFetcher,
    ParallelMcpFetchFetcher,
    TavilyExtractFetcher,
    classify_document_url,
)


DEFAULT_TIMEOUT_SECONDS = 30
DEFAULT_DOCUMENT_PROVIDER_TIMEOUT_SECONDS = 30
DEFAULT_USER_AGENT = "CuteToolWebFetch/1.0"
DEFAULT_MAX_LINK_CANDIDATES = 20
DEFAULT_MAX_RESPONSE_BYTES = 2_000_000
MAX_REDIRECTS = 5
URL_FETCH_PROVIDER_ORDER = (
    "exa",
    "tavily",
    "firecrawl",
    "anysearch",
    "diffbot",
    "keenable",
    "tavily-keyless",
    "exa-mcp",
    "parallel-mcp",
)
_FETCH_PROVIDER_CLASSES = {
    "exa": ExaContentsFetcher,
    "tavily": TavilyExtractFetcher,
    "firecrawl": FirecrawlScrapeFetcher,
    "anysearch": AnySearchExtractFetcher,
    "diffbot": DiffbotExtractFetcher,
    "keenable": KeenableExtractFetcher,
    "tavily-keyless": TavilyExtractFetcher,
    "exa-mcp": ExaMcpFetchFetcher,
    "parallel-mcp": ParallelMcpFetchFetcher,
}
_OFFICE_ROUTES = frozenset(
    {
        DocumentRoute.DOC,
        DocumentRoute.DOCX,
        DocumentRoute.XLS,
        DocumentRoute.XLSX,
        DocumentRoute.PPT,
        DocumentRoute.PPTX,
    }
)
_STATIC_RESOURCE_SUFFIXES = {
    ".7z",
    ".avi",
    ".css",
    ".csv",
    ".doc",
    ".docx",
    ".gif",
    ".gz",
    ".ico",
    ".jpeg",
    ".jpg",
    ".js",
    ".json",
    ".m4a",
    ".mov",
    ".mp3",
    ".mp4",
    ".pdf",
    ".png",
    ".ppt",
    ".pptx",
    ".rar",
    ".svg",
    ".tar",
    ".webm",
    ".webp",
    ".woff",
    ".woff2",
    ".xls",
    ".xlsx",
    ".xml",
    ".zip",
}


class WebFetchError(ValueError):
    """带阶段、错误码和 HTTP 状态的可诊断抓取异常。"""

    def __init__(
        self,
        message: str,
        *,
        status_code: int,
        error_code: str,
        stage: str,
        upstream_status: int | None = None,
        details: dict[str, Any] | None = None,
    ):
        super().__init__(message)
        self.status_code = status_code
        self.error_code = error_code
        self.stage = stage
        self.upstream_status = upstream_status
        self.details = details or {}


def _http_error_code(status_code: int) -> str:
    return {
        401: "HTTP_UNAUTHORIZED",
        402: "HTTP_PAYMENT_REQUIRED",
        403: "HTTP_FORBIDDEN",
        404: "HTTP_NOT_FOUND",
        408: "HTTP_TIMEOUT",
        429: "HTTP_RATE_LIMITED",
    }.get(
        status_code,
        "REMOTE_5XX" if status_code >= 500 else "HTTP_ERROR",
    )


def _client_error_code(exc: aiohttp.ClientError | ConnectionError) -> str:
    """把 aiohttp 网络异常细分成 Java 可消费的稳定错误码。"""
    if isinstance(exc, (asyncio.TimeoutError, TimeoutError)):
        return "DOWNLOAD_TIMEOUT"
    if isinstance(exc, ssl.SSLError):
        return "TLS_FAILED"
    if isinstance(exc, aiohttp.ClientProxyConnectionError):
        return "PROXY_CONNECT_FAILED"
    if isinstance(exc, aiohttp.ClientConnectorError):
        reason = str(getattr(exc, "os_error", "") or exc).lower()
        if "name resolution" in reason or "nodename nor servname" in reason:
            return "DNS_FAILED"
        return "CONNECTION_FAILED"
    if isinstance(exc, (aiohttp.ClientOSError, ConnectionError)):
        return "CONNECTION_FAILED"
    return "DOWNLOAD_FAILED"


def _client_error_message(error_code: str) -> str:
    return {
        "DNS_FAILED": "网页域名解析失败",
        "PROXY_CONNECT_FAILED": "代理连接失败",
        "TLS_FAILED": "网页 TLS 连接失败",
        "CONNECTION_FAILED": "网页连接失败",
        "DOWNLOAD_TIMEOUT": "网页下载超时",
    }.get(error_code, "网页下载失败")


@dataclass
class DownloadedPage:
    """下载后的网页原始信息。"""

    final_url: str
    raw_content: str
    content_type: str
    status_code: int = 200
    status_text: str = ""


@dataclass
class ExtractedContent:
    """正文提取结果。"""

    title: str
    content: str
    content_format: str
    content_source: str
    metadata: dict[str, Any]
    link_candidates: list[dict[str, Any]] = field(default_factory=list)


@dataclass
class LinkCandidate:
    """已抓页面中发现的一个可继续下钻链接。"""

    url: str
    title: str
    anchor: str
    parent_url: str
    depth: int

    def to_dict(self) -> dict[str, Any]:
        return {
            "url": self.url,
            "title": self.title,
            "anchor": self.anchor,
            "parent_url": self.parent_url,
            "depth": self.depth,
        }


@dataclass
class WebFetchResult:
    """web_fetch 返回给 API 层的标准结果。"""

    title: str
    final_url: str
    content: str  # 完整正文，由 Java 侧结合 prompt 提取
    content_format: str
    word_count: int
    content_source: str
    metadata: dict[str, Any]
    status_code: int
    status_text: str
    link_candidates: list[LinkCandidate] = field(default_factory=list)

    def to_response_data(self) -> dict[str, Any]:
        """组装只包含网页内容的响应，避免把抓取结果落为文件产物。"""
        return {
            "title": self.title,
            "finalUrl": self.final_url,
            "content": self.content,
            "contentFormat": self.content_format,
            "wordCount": self.word_count,
            "contentSource": self.content_source,
            "metadata": self.metadata,
            "statusCode": self.status_code,
            "statusText": self.status_text,
            "linkCandidates": [
                candidate.to_dict() for candidate in self.link_candidates
            ],
        }


class WebFetcher:
    """抓取单个网页并提取正文。"""

    def __init__(self, url_validator=None):
        self.proxy = os.getenv("PROXY", "").strip()
        self.url_validator = url_validator

    async def fetch(self, request: WebFetchRequest) -> WebFetchResult:
        """抓取网页、提取正文，并生成统一返回结果。"""
        # Python 只负责抓取和提取；正文完整返回，由 Java 侧结合 prompt 分析。
        # 普通 WebFetch 与 DeepSearch 共用文档路由和 Reader 回退链；DeepSearch 的
        # 初始 URL 在交给第三方 provider 前仍经过 UrlSafetyValidator 校验。
        total_timeout = request.timeout_seconds or DEFAULT_TIMEOUT_SECONDS
        deadline = time.monotonic() + total_timeout
        route = classify_document_url(request.url)
        if route is not DocumentRoute.HTML_OR_TEXT:
            if self.url_validator is not None:
                await self.url_validator.validate(request.url)
            return await self._fetch_document(request, route, deadline)

        try:
            page = await self._download_page(request.url, self._direct_timeout(deadline))
        except WebFetchError as exc:
            if not self._should_fallback_after_download_error(exc):
                raise
            return await self._fallback_html_to_readers(
                request,
                deadline=deadline,
                original_error=exc,
            )
        except (asyncio.TimeoutError, TimeoutError):
            return await self._fallback_html_to_readers(
                request,
                deadline=deadline,
                original_error=WebFetchError(
                    "网页下载超时",
                    status_code=504,
                    error_code="DOWNLOAD_TIMEOUT",
                    stage="download",
                ),
            )
        except ssl.SSLError:
            return await self._fallback_html_to_readers(
                request,
                deadline=deadline,
                original_error=WebFetchError(
                    _client_error_message("TLS_FAILED"),
                    status_code=502,
                    error_code="TLS_FAILED",
                    stage="download",
                ),
            )
        except (aiohttp.ClientError, ConnectionError) as exc:
            error_code = _client_error_code(exc)
            status_code = 504 if error_code == "DOWNLOAD_TIMEOUT" else 502
            return await self._fallback_html_to_readers(
                request,
                deadline=deadline,
                original_error=WebFetchError(
                    _client_error_message(error_code),
                    status_code=status_code,
                    error_code=error_code,
                    stage="download",
                ),
            )
        extracted = self._extract_content(page)
        alternate_url = None
        alternate_error = None
        if not extracted.content:
            alternate_url = self._markdown_alternate_url(page)
            # API 抓取路径没有 UrlSafetyValidator；此时只允许同源 alternate，
            # 避免页面 HTML 把请求引到 file:// 或内网地址（SSRF）。
            if alternate_url and (
                self.url_validator is not None
                or self._is_same_origin(alternate_url, page.final_url)
            ):
                try:
                    alternate_page = await self._download_page(
                        alternate_url, self._direct_timeout(deadline)
                    )
                    alternate_extracted = self._extract_content(alternate_page)
                    if alternate_extracted.content:
                        page = alternate_page
                        extracted = alternate_extracted
                except Exception as exc:
                    # Markdown 备用地址失败时，保留原始 422 和诊断信息。
                    alternate_error = f"{type(exc).__name__}: {exc}"
        if not extracted.content:
            details = {
                "pageStatusCode": page.status_code,
                "contentType": page.content_type,
                "responseBytes": len(
                    page.raw_content.encode("utf-8", errors="ignore")
                ),
                "extractor": extracted.content_source,
                "extractorChars": len(extracted.content or ""),
                "markdownAlternate": alternate_url,
            }
            if alternate_error:
                details["markdownAlternateError"] = alternate_error
            return await self._fallback_html_to_readers(
                request,
                deadline=deadline,
                page=page,
                extracted=extracted,
                details=details,
            )

        normalized_title = extracted.title or self._build_title_from_url(page.final_url)
        return WebFetchResult(
            title=normalized_title,
            final_url=page.final_url,
            content=extracted.content,
            content_format=extracted.content_format,
            word_count=self._count_words(extracted.content),
            content_source=extracted.content_source,
            metadata=extracted.metadata,
            status_code=page.status_code,
            status_text=page.status_text,
            link_candidates=[
                LinkCandidate(**item)
                for item in extracted.link_candidates
            ],
        )

    @staticmethod
    def _direct_timeout(deadline: float) -> float:
        """直连占用约 2/3 预算，给失败后的第三方兜底链保留时间。"""
        remaining = max(1.0, deadline - time.monotonic())
        return max(1.0, remaining * 2 / 3)

    @staticmethod
    def _should_fallback_after_download_error(error: WebFetchError) -> bool:
        if error.error_code != "CONTENT_TYPE_UNSUPPORTED":
            return True
        detected_type = str((error.details or {}).get("detectedType") or "")
        return detected_type not in {"image", "xml_rss"}

    async def _fetch_document(
        self,
        request: WebFetchRequest,
        route: DocumentRoute,
        deadline: float | None = None,
    ) -> WebFetchResult:
        """按固定优先级逐个尝试文档 provider，成功后立即返回。"""
        providers = self._fallback_providers(route)
        primary_provider = providers[0][0]
        content, provider, attempts = await self._try_provider_chain(
            request.url,
            providers,
            request.timeout_seconds,
            route.value,
            deadline=deadline,
        )
        if content is not None:
            metadata = dict(content.metadata or {})
            metadata.setdefault("provider", provider)
            metadata.setdefault("documentProvider", provider)
            metadata.setdefault("detectedType", route.value)
            title = content.title or self._build_title_from_url(content.final_url)
            return WebFetchResult(
                title=title,
                final_url=content.final_url,
                content=content.content,
                content_format=content.content_format,
                word_count=self._count_words(content.content),
                content_source=content.content_source,
                metadata=metadata,
                status_code=200,
                status_text="OK",
                link_candidates=[],
            )

        if not attempts:
            raise WebFetchError(
                "文档读取超时",
                status_code=504,
                error_code="DOCUMENT_PROVIDER_FAILED",
                stage="provider",
                details={
                    "detectedType": route.value,
                    "provider": primary_provider,
                    "providersTried": [],
                    "attempts": [],
                },
            )

        all_not_configured = all(
            attempt["errorCode"] == "DOCUMENT_PROVIDER_NOT_CONFIGURED"
            for attempt in attempts
        )
        providers_tried = [attempt["provider"] for attempt in attempts]
        details = {
            "detectedType": route.value,
            "provider": primary_provider,
            "providersTried": providers_tried,
            "attempts": attempts,
        }
        raise WebFetchError(
            "文档读取失败（已尝试 " + "、".join(providers_tried) + "）",
            status_code=503 if all_not_configured else 502,
            error_code=(
                "DOCUMENT_PROVIDER_NOT_CONFIGURED"
                if all_not_configured
                else "DOCUMENT_PROVIDER_FAILED"
            ),
            stage="provider",
            upstream_status=next(
                (
                    attempt["upstreamStatus"]
                    for attempt in attempts
                    if attempt.get("upstreamStatus") is not None
                ),
                None,
            ),
            details=details,
        )

    async def _fallback_html_to_readers(
        self,
        request: WebFetchRequest,
        *,
        deadline: float,
        original_error: WebFetchError | None = None,
        page: DownloadedPage | None = None,
        extracted: ExtractedContent | None = None,
        details: dict[str, Any] | None = None,
    ) -> WebFetchResult:
        """HTML 下载或正文提取失败后，按固定优先级尝试 Reader 链。"""
        if self.url_validator is not None:
            await self.url_validator.validate(request.url)
        content, provider, attempts = await self._try_provider_chain(
            request.url,
            self._fallback_providers(DocumentRoute.HTML_OR_TEXT),
            None,
            "html",
            deadline=deadline,
        )
        providers_tried = [attempt["provider"] for attempt in attempts]
        if content is not None:
            metadata = dict(content.metadata or {})
            metadata.setdefault("provider", provider)
            metadata.setdefault("readerProvider", provider)
            metadata["readerFallback"] = True
            if extracted is not None:
                metadata["originalExtractor"] = extracted.content_source
            if original_error is not None:
                metadata["originalError"] = {
                    "statusCode": original_error.status_code,
                    "errorCode": original_error.error_code,
                    "stage": original_error.stage,
                    "upstreamStatus": original_error.upstream_status,
                    "message": str(original_error),
                }
            title = content.title or self._build_title_from_url(content.final_url)
            return WebFetchResult(
                title=title,
                final_url=content.final_url,
                content=content.content,
                content_format=content.content_format,
                word_count=self._count_words(content.content),
                content_source=content.content_source,
                metadata=metadata,
                status_code=page.status_code if page is not None else 200,
                status_text=page.status_text if page is not None else "OK",
                link_candidates=[],
            )

        if page is not None and extracted is not None:
            failure_details = dict(details or {})
            failure_details["readerFallback"] = True
            failure_details["readerProvidersTried"] = providers_tried
            failure_details["readerFallbackAttempts"] = attempts
            raise WebFetchError(
                "网页正文提取失败",
                status_code=422,
                error_code="CONTENT_EXTRACTION_FAILED",
                stage="extract",
                upstream_status=page.status_code,
                details=failure_details,
            )

        if original_error is None:
            original_error = WebFetchError(
                "网页下载失败",
                status_code=502,
                error_code="DOWNLOAD_FAILED",
                stage="download",
            )
        failure_details = dict(original_error.details or {})
        failure_details["readerFallback"] = True
        failure_details["readerProvidersTried"] = providers_tried
        failure_details["readerFallbackAttempts"] = attempts
        raise WebFetchError(
            str(original_error),
            status_code=original_error.status_code,
            error_code=original_error.error_code,
            stage=original_error.stage,
            upstream_status=original_error.upstream_status,
            details=failure_details,
        ) from original_error

    async def _try_provider_chain(
        self,
        url: str,
        providers: list[tuple[str, Any]],
        timeout_seconds: int | None,
        detected_type: str,
        *,
        deadline: float | None = None,
    ) -> tuple[
        DocumentProviderContent | None,
        str,
        list[dict[str, Any]],
    ]:
        """按顺序尝试 provider；返回首个非空正文及全部失败记录。"""
        if deadline is None:
            total_timeout = timeout_seconds or DEFAULT_TIMEOUT_SECONDS
            deadline = time.monotonic() + total_timeout
        attempts: list[dict[str, Any]] = []

        for name, fetcher in providers:
            remaining = deadline - time.monotonic()
            if remaining < 1:
                break
            attempt_timeout = max(
                1,
                min(
                    DEFAULT_DOCUMENT_PROVIDER_TIMEOUT_SECONDS,
                    int(remaining + 0.5),
                ),
            )
            try:
                content = await fetcher.fetch(url, attempt_timeout)
            except DocumentProviderError as exc:
                attempts.append(self._document_attempt(name, exc))
                continue
            except Exception as exc:
                wrapped = DocumentProviderError(
                    f"{name} 读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider=name,
                    detected_type=detected_type,
                    details={"exceptionType": type(exc).__name__},
                )
                attempts.append(self._document_attempt(name, wrapped))
                continue

            if not content.content.strip():
                wrapped = DocumentProviderError(
                    f"{name} 读取结果为空",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider=name,
                    detected_type=detected_type,
                )
                attempts.append(self._document_attempt(name, wrapped))
                continue

            return content, name, attempts

        return None, "", attempts

    def _fallback_providers(
        self, route: DocumentRoute
    ) -> list[tuple[str, Any]]:
        """按搜索优先级返回当前格式的第三方抓取链。"""
        supported = self._supported_fetch_providers(route)
        providers = [
            (name, self._create_fetch_provider(name))
            for name in URL_FETCH_PROVIDER_ORDER
            if name in supported
        ]
        providers.extend(
            [
                ("jina-key", JinaReaderFetcher(self.proxy, use_api_key=True)),
                ("jina-no-key", JinaReaderFetcher(self.proxy, use_api_key=False)),
            ]
        )
        return providers

    def _create_fetch_provider(self, name: str) -> Any:
        if name == "tavily-keyless":
            return TavilyExtractFetcher(self.proxy, use_keyless=True)
        return _FETCH_PROVIDER_CLASSES[name](self.proxy)

    @staticmethod
    def _supported_fetch_providers(route: DocumentRoute) -> set[str]:
        """按格式声明可用的搜索侧抓取后端，Jina Reader 始终作为最后兜底。"""
        if route in _OFFICE_ROUTES:
            return {"exa", "firecrawl", "exa-mcp"}
        if route is DocumentRoute.CSV:
            return {
                "exa",
                "tavily",
                "firecrawl",
                "anysearch",
                "tavily-keyless",
                "exa-mcp",
                "parallel-mcp",
            }
        return set(URL_FETCH_PROVIDER_ORDER)

    @staticmethod
    def _document_attempt(
        name: str, error: DocumentProviderError
    ) -> dict[str, Any]:
        return {
            "provider": name,
            "errorCode": error.error_code,
            "statusCode": error.status_code,
            "upstreamStatus": error.upstream_status,
            "message": str(error),
            "details": error.details,
        }

    async def _download_page(self, url: str, timeout_seconds: int) -> DownloadedPage:
        """下载网页或文本内容，供后续按内容类型分流处理。"""
        if self.url_validator is not None:
            return await self._download_validated_page(url, timeout_seconds)

        # 下载阶段只负责状态码、内容类型和空响应校验，不在这里混入 HTML/Markdown 的正文提取规则。
        client_timeout = aiohttp.ClientTimeout(
            total=timeout_seconds or DEFAULT_TIMEOUT_SECONDS
        )
        headers = {"User-Agent": DEFAULT_USER_AGENT}
        async with aiohttp.ClientSession(
            timeout=client_timeout, headers=headers
        ) as session:
            request_kwargs: dict[str, Any] = {"allow_redirects": True}
            if self.proxy:
                request_kwargs["proxy"] = self.proxy
            async with session.get(url, **request_kwargs) as response:
                self._raise_for_status(response)
                content_type = (response.headers.get("Content-Type") or "").lower()
                if not self._is_supported_content_type(content_type):
                    raise WebFetchError(
                        "web_fetch 仅支持 HTML、Markdown、纯文本或 JSON 内容；"
                        "XML/RSS 请用脚本解析，图片/PDF/Office 请用专门工具或先下载到 workspace",
                        status_code=415,
                        error_code="CONTENT_TYPE_UNSUPPORTED",
                        stage="download",
                        details=self._unsupported_content_details(
                            content_type, str(response.url)
                        ),
                    )
                raw_content = await self._read_response_text(response)
                if not raw_content.strip():
                    raise WebFetchError(
                        "网页内容为空",
                        status_code=422,
                        error_code="CONTENT_EMPTY",
                        stage="download",
                    )
                return DownloadedPage(
                    final_url=str(response.url),
                    raw_content=raw_content,
                    content_type=content_type,
                    status_code=getattr(response, "status", 200),
                    status_text=str(getattr(response, "reason", "") or ""),
                )

    async def _download_validated_page(
        self, url: str, timeout_seconds: int
    ) -> DownloadedPage:
        """逐跳校验重定向目标后下载，供 DeepSearch 的公开 URL 抓取使用。"""
        client_timeout = aiohttp.ClientTimeout(
            total=timeout_seconds or DEFAULT_TIMEOUT_SECONDS
        )
        headers = {"User-Agent": DEFAULT_USER_AGENT}
        current_url = url
        async with aiohttp.ClientSession(
            timeout=client_timeout, headers=headers
        ) as session:
            for redirect_count in range(MAX_REDIRECTS + 1):
                await self.url_validator.validate(current_url)
                request_kwargs: dict[str, Any] = {"allow_redirects": False}
                if self.proxy:
                    request_kwargs["proxy"] = self.proxy
                async with session.get(current_url, **request_kwargs) as response:
                    status_code = int(getattr(response, "status", 200))
                    if 300 <= status_code < 400:
                        if redirect_count >= MAX_REDIRECTS:
                            raise WebFetchError(
                                "web_fetch 重定向次数超过限制",
                                status_code=502,
                                error_code="UPSTREAM_REDIRECT_LIMIT",
                                stage="download",
                                upstream_status=status_code,
                            )
                        location = (response.headers.get("Location") or "").strip()
                        if not location:
                            raise WebFetchError(
                                "web_fetch 收到无 Location 的重定向",
                                status_code=502,
                                error_code="UPSTREAM_REDIRECT_INVALID",
                                stage="download",
                                upstream_status=status_code,
                            )
                        current_url = urljoin(current_url, location)
                        continue

                    self._raise_for_status(response)
                    content_type = (
                        response.headers.get("Content-Type") or ""
                    ).lower()
                    if not self._is_supported_content_type(content_type):
                        raise WebFetchError(
                            "web_fetch 仅支持 HTML、Markdown、纯文本或 JSON 内容；"
                            "XML/RSS 请用脚本解析，图片/PDF/Office 请用专门工具或先下载到 workspace",
                            status_code=415,
                            error_code="CONTENT_TYPE_UNSUPPORTED",
                            stage="download",
                            details=self._unsupported_content_details(
                                content_type, str(response.url)
                            ),
                        )
                    raw_content = await self._read_response_text(response)
                    if not raw_content.strip():
                        raise WebFetchError(
                            "网页内容为空",
                            status_code=422,
                            error_code="CONTENT_EMPTY",
                            stage="download",
                        )
                    return DownloadedPage(
                        final_url=str(response.url),
                        raw_content=raw_content,
                        content_type=content_type,
                        status_code=status_code,
                        status_text=str(getattr(response, "reason", "") or ""),
                    )
        raise WebFetchError(
            "web_fetch 重定向次数超过限制",
            status_code=502,
            error_code="UPSTREAM_REDIRECT_LIMIT",
            stage="download",
        )

    def _raise_for_status(self, response) -> None:
        """保留目标网站的 HTTP 状态，避免 403/404/429 被统一改写成 502。"""
        try:
            response.raise_for_status()
        except aiohttp.ClientResponseError as exc:
            status_code = int(
                getattr(exc, "status", None)
                or getattr(response, "status", 502)
            )
            reason = str(
                getattr(exc, "message", "")
                or getattr(response, "reason", "")
                or ""
            ).strip()
            message = f"目标网页返回 HTTP {status_code}"
            if reason:
                message = f"{message} {reason}"
            raise WebFetchError(
                message,
                status_code=status_code,
                error_code=_http_error_code(status_code),
                stage="download",
                upstream_status=status_code,
            ) from exc

    async def _read_response_text(self, response) -> str:
        """限制单页响应体大小，避免异常大页面占满内存和上下文。"""
        max_bytes = max(
            1,
            int(
                os.getenv(
                    "WEB_FETCH_MAX_RESPONSE_BYTES",
                    str(DEFAULT_MAX_RESPONSE_BYTES),
                )
            ),
        )
        content_length = (response.headers.get("Content-Length") or "").strip()
        if content_length.isdigit() and int(content_length) > max_bytes:
            raise WebFetchError(
                "网页响应体超过大小限制",
                status_code=413,
                error_code="RESPONSE_TOO_LARGE",
                stage="download",
            )

        content = getattr(response, "content", None)
        if content is not None and hasattr(content, "read"):
            # StreamReader.read(n) 在一次调用中只保证返回“当前可用”的片段；
            # chunked 响应必须循环读到 EOF，否则会在 HTML 中途截断。
            chunks: list[bytes] = []
            total_bytes = 0
            while True:
                chunk = await content.read(
                    min(64 * 1024, max_bytes + 1 - total_bytes)
                )
                if not chunk:
                    break
                total_bytes += len(chunk)
                if total_bytes > max_bytes:
                    raise WebFetchError(
                        "网页响应体超过大小限制",
                        status_code=413,
                        error_code="RESPONSE_TOO_LARGE",
                        stage="download",
                    )
                chunks.append(chunk)
            raw_bytes = b"".join(chunks)
            encoding = getattr(response, "charset", None) or "utf-8"
            try:
                return raw_bytes.decode(encoding, errors="ignore")
            except LookupError:
                return raw_bytes.decode("utf-8", errors="ignore")
        return await response.text(errors="ignore")

    def _extract_content(self, page: DownloadedPage) -> ExtractedContent:
        """按响应类型选择提取策略，HTML 走正文提取，文本直接复用原文。"""
        # 内容类型决定解析器：HTML 需要去导航噪声，纯文本/Markdown 应保留原始语义和格式。
        if self._is_html_content_type(page.content_type):
            return self._extract_html_content(page.raw_content, page.final_url)
        return self._extract_text_content(
            page.raw_content, page.final_url, page.content_type
        )

    def _markdown_alternate_url(self, page: DownloadedPage) -> str | None:
        """从 HTML 的 alternate link 中找 Markdown 版本，限一次回退。"""
        if not self._is_html_content_type(page.content_type):
            return None
        soup = BeautifulSoup(page.raw_content, "html.parser")
        for link in soup.find_all("link", href=True):
            rel = link.get("rel") or []
            if isinstance(rel, str):
                rel = [rel]
            rel_values = {str(value).lower() for value in rel}
            content_type = str(link.get("type") or "").lower()
            if "alternate" not in rel_values or "text/markdown" not in content_type:
                continue
            alternate_url = urljoin(page.final_url, str(link["href"]).strip())
            if alternate_url and alternate_url != page.final_url:
                return alternate_url
        return None

    @staticmethod
    def _is_same_origin(left: str, right: str) -> bool:
        """scheme + host + port 相同；用于无 validator 时的 alternate 链接限流。"""
        a = urlparse(left)
        b = urlparse(right)
        if a.scheme not in {"http", "https"} or b.scheme not in {"http", "https"}:
            return False
        return (
            a.scheme == b.scheme
            and (a.hostname or "").lower() == (b.hostname or "").lower()
            and (a.port or (443 if a.scheme == "https" else 80))
            == (b.port or (443 if b.scheme == "https" else 80))
        )

    def _extract_html_content(self, html: str, final_url: str) -> ExtractedContent:
        """优先使用 trafilatura 提取 HTML 正文，失败时回退到 BeautifulSoup。"""
        soup = BeautifulSoup(html, "html.parser")
        title = self._extract_title(soup)
        metadata = self._extract_metadata(soup, title)

        content = trafilatura.extract(
            html,
            url=final_url,
            output_format="markdown",
            include_comments=False,
            include_tables=True,
            include_links=True,
        )
        normalized_content = self._normalize_content(content)
        link_candidates = self._extract_link_candidates(soup, final_url)
        if normalized_content:
            return ExtractedContent(
                title=title,
                content=normalized_content,
                content_format="markdown",
                content_source="trafilatura",
                metadata=metadata,
                link_candidates=link_candidates,
            )

        # trafilatura 没有提取到正文时再走 BeautifulSoup，保证简单页面仍可返回可读内容。
        fallback_content = self._extract_with_beautifulsoup(soup)
        return ExtractedContent(
            title=title,
            content=fallback_content,
            content_format="markdown",
            content_source="beautifulsoup",
            metadata=metadata,
            link_candidates=link_candidates,
        )

    def _extract_text_content(
        self, raw_content: str, final_url: str, content_type: str
    ) -> ExtractedContent:
        """处理 Markdown 与纯文本响应，避免 raw 文件和 Reader 文本链路被误判为异常。"""
        normalized_content = self._normalize_content(raw_content)
        title = self._build_title_from_url(final_url)
        return ExtractedContent(
            title=title,
            content=normalized_content,
            content_format="markdown" if "markdown" in content_type else "text",
            content_source="plain_text",
            metadata={
                "description": "",
                "siteName": urlparse(final_url).netloc,
                "title": title,
                "author": "",
                "publishedDate": "unknown",
            },
        )

    def _extract_with_beautifulsoup(self, soup: BeautifulSoup) -> str:
        """在主提取器失败时，尽量保留可读文本作为兜底。"""
        for tag in soup(["script", "style", "noscript", "svg"]):
            tag.decompose()
        text = soup.get_text("\n")
        return self._normalize_content(text)

    def _extract_title(self, soup: BeautifulSoup) -> str:
        """优先取 OpenGraph 标题，其次取 HTML title。"""
        og_title = soup.find("meta", attrs={"property": "og:title"})
        if og_title and og_title.get("content"):
            return og_title["content"].strip()
        if soup.title and soup.title.string:
            return soup.title.string.strip()
        h1 = soup.find("h1")
        return h1.get_text(strip=True) if h1 else ""

    def _extract_metadata(
        self, soup: BeautifulSoup, title: str = ""
    ) -> dict[str, Any]:
        """提取标题、作者、发布时间等最小 metadata，供引用和时效判断。"""
        published = self._extract_first_meta_content(
            soup,
            [
                ("property", "article:published_time"),
                ("property", "og:published_time"),
                ("name", "article:published_time"),
                ("name", "date"),
                ("name", "dcterms.date"),
                ("name", "citation_date"),
                ("itemprop", "datePublished"),
            ],
        )
        if not published:
            time_tag = soup.find("time", attrs={"datetime": True})
            if time_tag is not None:
                published = str(time_tag.get("datetime") or "").strip()
        author = self._extract_first_meta_content(
            soup,
            [
                ("name", "author"),
                ("property", "article:author"),
                ("name", "byl"),
                ("name", "dc.creator"),
            ],
        )
        return {
            "description": self._extract_meta_content(soup, "name", "description"),
            "siteName": self._extract_meta_content(soup, "property", "og:site_name"),
            "title": title,
            "author": author,
            "publishedDate": normalize_published_date(published),
        }

    @staticmethod
    def _extract_first_meta_content(
        soup: BeautifulSoup,
        selectors: list[tuple[str, str]],
    ) -> str:
        for attr_name, attr_value in selectors:
            tag = soup.find("meta", attrs={attr_name: attr_value})
            content = (
                str(tag.get("content")).strip()
                if tag and tag.get("content")
                else ""
            )
            if content:
                return content
        return ""

    def _extract_link_candidates(
        self, soup: BeautifulSoup, final_url: str
    ) -> list[dict[str, Any]]:
        """从 HTML 中提取少量去重链接，供 Reviewer 明确选择下钻目标。"""
        limit = max(
            0,
            int(
                os.getenv(
                    "WEB_FETCH_MAX_LINK_CANDIDATES",
                    str(DEFAULT_MAX_LINK_CANDIDATES),
                )
            ),
        )
        if limit == 0:
            return []

        candidates = []
        seen = set()
        for anchor_tag in soup.find_all("a", href=True):
            absolute_url = self._normalize_link_candidate(
                urljoin(final_url, anchor_tag["href"].strip())
            )
            if not absolute_url or absolute_url in seen:
                continue
            parsed = urlparse(absolute_url)
            if parsed.scheme not in {"http", "https"} or not parsed.netloc:
                continue
            path_suffix = os.path.splitext(parsed.path.lower())[1]
            if path_suffix in _STATIC_RESOURCE_SUFFIXES:
                continue
            anchor = " ".join(anchor_tag.get_text(" ", strip=True).split())[:200]
            title = (anchor_tag.get("title") or anchor or absolute_url).strip()[:200]
            candidates.append(
                LinkCandidate(
                    url=absolute_url,
                    title=title,
                    anchor=anchor,
                    parent_url=final_url,
                    depth=1,
                ).to_dict()
            )
            seen.add(absolute_url)
            if len(candidates) >= limit:
                break
        return candidates

    def _normalize_link_candidate(self, url: str) -> str:
        """清除 fragment，并去掉纯锚点和非 http(s) 链接。"""
        value = (url or "").strip()
        if not value:
            return ""
        parsed = urlparse(value)
        if parsed.scheme not in {"http", "https"} or not parsed.netloc:
            return ""
        return urlunparse(
            (
                parsed.scheme.lower(),
                parsed.netloc.lower(),
                parsed.path,
                parsed.params,
                parsed.query,
                "",
            )
        )

    def _extract_meta_content(
        self, soup: BeautifulSoup, attr_name: str, attr_value: str
    ) -> str:
        tag = soup.find("meta", attrs={attr_name: attr_value})
        content = tag.get("content") if tag else ""
        return content.strip() if content else ""

    def _normalize_content(self, content: str | None) -> str:
        """统一清洗换行和空白，保证正文能稳定传给调用方。"""
        if not content:
            return ""
        normalized = content.replace("\r\n", "\n").replace("\r", "\n")
        normalized = re.sub(r"\n{3,}", "\n\n", normalized)
        normalized = re.sub(r"[ \t]+\n", "\n", normalized)
        return normalized.strip()

    def _is_supported_content_type(self, content_type: str) -> bool:
        """仅允许 HTML、Markdown、纯文本和 JSON，避免误抓二进制。"""
        if not content_type:
            return True
        normalized = content_type.split(";", 1)[0].strip().lower()
        return self._is_html_content_type(normalized) or any(
            marker in normalized
            for marker in (
                "text/plain",
                "text/markdown",
                "text/x-markdown",
                "application/json",
                "text/json",
            )
        ) or normalized.endswith("+json")

    def _is_html_content_type(self, content_type: str) -> bool:
        """识别可走正文提取器的 HTML 响应。"""
        normalized = (content_type or "").lower()
        return "html" in normalized or "xhtml" in normalized

    @staticmethod
    def _unsupported_content_details(
        content_type: str, final_url: str
    ) -> dict[str, Any]:
        """给 Agent 足够的路由提示，但不在这里做二次请求。"""
        normalized = (content_type or "").lower()
        if "pdf" in normalized:
            detected_type = "pdf"
        elif "wordprocessingml" in normalized:
            detected_type = "docx"
        elif "spreadsheetml" in normalized:
            detected_type = "xlsx"
        elif "presentationml" in normalized:
            detected_type = "pptx"
        elif "msword" in normalized:
            detected_type = "doc"
        elif "ms-excel" in normalized:
            detected_type = "xls"
        elif "ms-powerpoint" in normalized:
            detected_type = "ppt"
        elif "image/" in normalized:
            detected_type = "image"
        elif "xml" in normalized:
            detected_type = "xml_rss"
        else:
            detected_type = "unknown"
        return {
            "contentType": content_type,
            "detectedType": detected_type,
            "finalUrl": final_url,
        }

    def _count_words(self, content: str) -> int:
        """近似统计正文词数，兼容中英文混排。"""
        tokens = re.findall(r"[A-Za-z0-9_]+|[\u4e00-\u9fff]", content or "")
        return len(tokens)

    def _build_title_from_url(self, url: str) -> str:
        """标题缺失时回退到 URL slug，避免文件名不可读。"""
        parsed = urlparse(url)
        path_segments = [segment for segment in parsed.path.split("/") if segment]
        if path_segments:
            candidate = unquote(path_segments[-1]).rsplit(".", 1)[0]
            sanitized = self._sanitize_title_candidate(candidate)
            if sanitized:
                return sanitized
        sanitized_host = self._sanitize_title_candidate(parsed.netloc.replace(":", "_"))
        return sanitized_host or "web_fetch_result"

    def _sanitize_title_candidate(self, value: str) -> str:
        """清洗 URL 回退标题中的非法字符。"""
        cleaned = re.sub(r"[<>:\"/\\\\|?*\x00-\x1f]", " ", value or "")
        cleaned = re.sub(r"\s+", "_", cleaned).strip("._ ")
        return cleaned[:80]
