# -*- coding: utf-8 -*-
import asyncio
import ssl
import unittest
from unittest.mock import AsyncMock, patch

import aiohttp

from cute_tool.model.protocal import WebFetchRequest
from cute_tool.tool.document_fetch import (
    DocumentProviderContent,
    DocumentProviderError,
)
from cute_tool.tool.web_fetcher import (
    DownloadedPage,
    ExtractedContent,
    WebFetchError,
    WebFetcher,
    _client_error_code,
)


class WebFetcherTest(unittest.IsolatedAsyncioTestCase):
    def test_should_classify_client_transport_errors(self):
        cases = (
            (asyncio.TimeoutError(), "DOWNLOAD_TIMEOUT"),
            (ssl.SSLError("bad certificate"), "TLS_FAILED"),
            (aiohttp.ClientConnectorError(None, OSError("Temporary failure in name resolution")), "DNS_FAILED"),
            (aiohttp.ClientProxyConnectionError(None, OSError("proxy refused")), "PROXY_CONNECT_FAILED"),
            (ConnectionResetError("reset"), "CONNECTION_FAILED"),
            (aiohttp.ClientPayloadError("incomplete"), "DOWNLOAD_FAILED"),
        )
        for exc, expected in cases:
            with self.subTest(expected=expected):
                self.assertEqual(expected, _client_error_code(exc))

    async def test_should_map_client_error_to_stable_error_code(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-transport-error",
            url="https://raw.githubusercontent.com/example/repo/main/README.md",
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(side_effect=aiohttp.ClientProxyConnectionError(None, OSError("proxy refused"))),
        ):
            with self.assertRaises(WebFetchError) as raised:
                await fetcher.fetch(request)

        self.assertEqual(502, raised.exception.status_code)
        self.assertEqual("PROXY_CONNECT_FAILED", raised.exception.error_code)
        self.assertEqual("download", raised.exception.stage)

    async def test_should_fallback_to_markdown_alternate(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-markdown-alt",
            url="https://example.com/article",
        )
        html_page = DownloadedPage(
            final_url="https://example.com/article",
            raw_content=(
                '<html><head><link rel="alternate" type="text/markdown" '
                'href="/article.md"></head><body></body></html>'
            ),
            content_type="text/html",
        )
        markdown_page = DownloadedPage(
            final_url="https://example.com/article.md",
            raw_content="# Article\n\nMarkdown body",
            content_type="text/markdown",
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(side_effect=[html_page, markdown_page]),
        ):
            result = await fetcher.fetch(request)

        self.assertEqual("# Article\n\nMarkdown body", result.content)
        self.assertEqual("https://example.com/article.md", result.final_url)

    async def test_should_not_follow_cross_origin_markdown_alternate_without_validator(
        self,
    ):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-markdown-ssrf",
            url="https://example.com/article",
        )
        html_page = DownloadedPage(
            final_url="https://example.com/article",
            raw_content=(
                '<html><head><link rel="alternate" type="text/markdown" '
                'href="http://169.254.169.254/latest/meta-data">'
                "</head><body></body></html>"
            ),
            content_type="text/html",
        )
        download = AsyncMock(return_value=html_page)

        with patch.object(fetcher, "_download_page", new=download), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="firecrawl",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Jina 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="jina",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ):
            with self.assertRaises(WebFetchError):
                await fetcher.fetch(request)

        # 只抓原始 URL；不能跟随页面里指向内网的 alternate 链接。
        self.assertEqual(1, download.await_count)

    async def test_should_return_extraction_diagnostics_without_markdown_alternate(
        self,
    ):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-extract-diagnostics",
            url="https://example.com/empty",
        )
        page = DownloadedPage(
            final_url="https://example.com/empty",
            raw_content="<html><body><script>console.log('x')</script></body></html>",
            content_type="text/html; charset=utf-8",
            status_code=200,
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(return_value=page),
        ), patch.object(
            fetcher,
            "_extract_content",
            return_value=ExtractedContent(
                title="",
                content="",
                content_format="markdown",
                content_source="trafilatura",
                metadata={},
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="firecrawl",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Jina 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="jina",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ):
            with self.assertRaises(WebFetchError) as raised:
                await fetcher.fetch(request)

        details = raised.exception.details
        self.assertEqual(200, details["pageStatusCode"])
        self.assertEqual("text/html; charset=utf-8", details["contentType"])
        self.assertGreater(details["responseBytes"], 0)
        self.assertEqual("trafilatura", details["extractor"])
        self.assertEqual(0, details["extractorChars"])
        self.assertIsNone(details["markdownAlternate"])

    async def test_should_forward_configured_proxy_without_login_state(self):
        captured = {}

        class FakeResponse:
            url = "https://www.reddit.com/post"
            headers = {"Content-Type": "text/html; charset=utf-8"}

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def raise_for_status(self):
                return None

            async def text(self, errors="ignore"):
                return "<html><body><article>正文</article></body></html>"

        class FakeSession:
            def __init__(self, **kwargs):
                captured["session"] = kwargs

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def get(self, url, **kwargs):
                captured["url"] = url
                captured["request"] = kwargs
                return FakeResponse()

        with patch.dict(
            "os.environ",
            {
                "PROXY": "http://127.0.0.1:7890",
            },
        ):
            with patch(
                "cute_tool.tool.web_fetcher.aiohttp.ClientSession", FakeSession
            ):
                page = await WebFetcher()._download_page(
                    "https://www.reddit.com/post", 30
                )

        self.assertEqual("http://127.0.0.1:7890", captured["request"]["proxy"])
        self.assertNotIn("cookies", captured["request"])
        self.assertEqual("https://www.reddit.com/post", captured["url"])
        self.assertEqual("text/html; charset=utf-8", page.content_type)

    async def test_should_preserve_upstream_forbidden_status(self):
        class FakeResponse:
            url = "https://example.com/blocked"
            status = 403
            reason = "Forbidden"
            headers = {"Content-Type": "text/html"}

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def raise_for_status(self):
                raise aiohttp.ClientResponseError(
                    None,
                    (),
                    status=403,
                    message="Forbidden",
                )

        class FakeSession:
            def __init__(self, **kwargs):
                pass

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def get(self, url, **kwargs):
                return FakeResponse()

        with patch(
            "cute_tool.tool.web_fetcher.aiohttp.ClientSession",
            FakeSession,
        ):
            with self.assertRaises(WebFetchError) as raised:
                await WebFetcher()._download_page(
                    "https://example.com/blocked", 30
                )

        self.assertEqual(403, raised.exception.status_code)
        self.assertEqual("HTTP_FORBIDDEN", raised.exception.error_code)
        self.assertEqual("download", raised.exception.stage)
        self.assertEqual(403, raised.exception.upstream_status)

    async def test_should_report_unsupported_content_type(self):
        class FakeResponse:
            url = "https://example.com/file.pdf"
            status = 200
            reason = "OK"
            headers = {"Content-Type": "application/pdf"}

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def raise_for_status(self):
                return None

        class FakeSession:
            def __init__(self, **kwargs):
                pass

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def get(self, url, **kwargs):
                return FakeResponse()

        with patch(
            "cute_tool.tool.web_fetcher.aiohttp.ClientSession",
            FakeSession,
        ):
            with self.assertRaises(WebFetchError) as raised:
                await WebFetcher()._download_page(
                    "https://example.com/file.pdf", 30
                )

        self.assertEqual(415, raised.exception.status_code)
        self.assertEqual(
            "CONTENT_TYPE_UNSUPPORTED",
            raised.exception.error_code,
        )
        self.assertEqual("application/pdf", raised.exception.details["contentType"])
        self.assertEqual("pdf", raised.exception.details["detectedType"])
        self.assertEqual(
            "https://example.com/file.pdf",
            raised.exception.details["finalUrl"],
        )

    async def test_should_classify_xml_and_image_as_distinct_unsupported_types(self):
        cases = (
            ("application/atom+xml", "xml_rss"),
            ("image/png", "image"),
        )
        for content_type, expected in cases:
            with self.subTest(content_type=content_type):
                class FakeResponse:
                    url = "https://example.com/resource"
                    status = 200
                    reason = "OK"
                    headers = {"Content-Type": content_type}

                    async def __aenter__(self):
                        return self

                    async def __aexit__(self, *args):
                        return None

                    def raise_for_status(self):
                        return None

                class FakeSession:
                    def __init__(self, **kwargs):
                        pass

                    async def __aenter__(self):
                        return self

                    async def __aexit__(self, *args):
                        return None

                    def get(self, url, **kwargs):
                        return FakeResponse()

                with patch(
                    "cute_tool.tool.web_fetcher.aiohttp.ClientSession",
                    FakeSession,
                ):
                    with self.assertRaises(WebFetchError) as raised:
                        await WebFetcher()._download_page(
                            "https://example.com/resource", 30
                        )

                self.assertEqual(415, raised.exception.status_code)
                self.assertEqual(
                    "CONTENT_TYPE_UNSUPPORTED",
                    raised.exception.error_code,
                )
                self.assertEqual(
                    expected, raised.exception.details["detectedType"]
                )

    async def test_should_route_pdf_hint_to_exa_without_local_download(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-exa-pdf",
            url="https://arxiv.org/pdf/2401.12345",
        )
        provider_result = DocumentProviderContent(
            title="arXiv PDF",
            final_url=request.url,
            content="PDF body",
            content_format="text",
            content_source="exa",
            metadata={"provider": "exa"},
        )
        download = AsyncMock()

        with patch.object(fetcher, "_download_page", new=download), patch(
            "cute_tool.tool.web_fetcher.ExaContentsFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as exa_fetch:
            result = await fetcher.fetch(request)

        exa_fetch.assert_awaited_once()
        self.assertEqual(request.url, exa_fetch.await_args.args[0])
        download.assert_not_awaited()
        self.assertEqual("PDF body", result.content)
        self.assertEqual("exa", result.content_source)
        self.assertEqual("exa", result.metadata["provider"])

    async def test_should_fall_back_to_jina_for_office(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-jina-docx",
            url="https://example.com/files/report.docx",
        )
        provider_result = DocumentProviderContent(
            title="",
            final_url=request.url,
            content="# Word body",
            content_format="markdown",
            content_source="jina",
            metadata={"provider": "jina"},
        )
        download = AsyncMock()

        with patch.object(fetcher, "_download_page", new=download), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="firecrawl",
                    detected_type="docx",
                    status_code=503,
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as jina_fetch:
            result = await fetcher.fetch(request)

        jina_fetch.assert_awaited_once()
        download.assert_not_awaited()
        self.assertEqual("# Word body", result.content)
        self.assertEqual("jina", result.content_source)
        self.assertEqual("docx", result.metadata["detectedType"])

    async def test_should_prefer_firecrawl_for_office_data(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-firecrawl-docx",
            url="https://example.com/files/report.docx",
        )
        provider_result = DocumentProviderContent(
            title="Word report",
            final_url=request.url,
            content="# Word body",
            content_format="markdown",
            content_source="firecrawl",
            metadata={"provider": "firecrawl"},
        )

        with patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as firecrawl_fetch, patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(),
        ) as jina_fetch:
            result = await fetcher.fetch(request)

        firecrawl_fetch.assert_awaited_once()
        jina_fetch.assert_not_awaited()
        self.assertEqual("firecrawl", result.content_source)
        self.assertEqual("firecrawl", result.metadata["documentProvider"])

    async def test_should_route_csv_to_firecrawl_first(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-firecrawl-csv",
            url="https://example.com/files/data.csv",
        )
        provider_result = DocumentProviderContent(
            title="data.csv",
            final_url=request.url,
            content="a,b\n1,2",
            content_format="markdown",
            content_source="firecrawl",
            metadata={"provider": "firecrawl"},
        )

        with patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as firecrawl_fetch, patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(),
        ) as jina_fetch:
            result = await fetcher.fetch(request)

        firecrawl_fetch.assert_awaited_once()
        jina_fetch.assert_not_awaited()
        self.assertEqual("csv", result.metadata["detectedType"])

    async def test_should_not_route_plain_html_to_document_provider(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-html-local",
            url="https://example.com/article",
        )
        page = DownloadedPage(
            final_url=request.url,
            raw_content="<html><body><article>正文</article></body></html>",
            content_type="text/html",
        )

        with patch.object(
            fetcher, "_download_page", new=AsyncMock(return_value=page)
        ), patch(
            "cute_tool.tool.web_fetcher.ExaContentsFetcher.fetch",
            new=AsyncMock(),
        ) as exa_fetch, patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(),
        ) as jina_fetch, patch(
            "cute_tool.tool.web_fetcher.trafilatura.extract",
            return_value="正文",
        ):
            result = await fetcher.fetch(request)

        exa_fetch.assert_not_awaited()
        jina_fetch.assert_not_awaited()
        self.assertEqual("正文", result.content)

    async def test_should_keep_validated_fetch_on_local_path(self):
        fetcher = WebFetcher(url_validator=object())
        request = WebFetchRequest(
            requestId="req-web-validated-pdf",
            url="https://example.com/report.pdf",
        )
        page = DownloadedPage(
            final_url=request.url,
            raw_content="<html><body><article>本地页面</article></body></html>",
            content_type="text/html",
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(return_value=page),
        ), patch(
            "cute_tool.tool.web_fetcher.ExaContentsFetcher.fetch",
            new=AsyncMock(),
        ) as exa_fetch:
            result = await fetcher.fetch(request)

        exa_fetch.assert_not_awaited()
        self.assertEqual("本地页面", result.content)

    async def test_should_fall_back_from_exa_to_tavily_for_pdf(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-exa-to-tavily",
            url="https://example.com/report.pdf",
        )
        provider_result = DocumentProviderContent(
            title="Report",
            final_url=request.url,
            content="PDF body from Tavily",
            content_format="markdown",
            content_source="tavily",
            metadata={"provider": "tavily"},
        )

        with patch(
            "cute_tool.tool.web_fetcher.ExaContentsFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Exa 文档读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider="exa",
                    detected_type="pdf",
                    upstream_status=402,
                )
            ),
        ) as exa_fetch, patch(
            "cute_tool.tool.web_fetcher.TavilyExtractFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as tavily_fetch:
            result = await fetcher.fetch(request)

        exa_fetch.assert_awaited_once()
        tavily_fetch.assert_awaited_once()
        self.assertEqual("tavily", result.content_source)
        self.assertEqual("tavily", result.metadata["documentProvider"])

    async def test_should_map_all_provider_failures_to_chain_error(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-exa-failed",
            url="https://example.com/report.pdf",
        )

        with patch(
            "cute_tool.tool.web_fetcher.ExaContentsFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Exa 文档读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider="exa",
                    detected_type="pdf",
                    upstream_status=402,
                    details={"contentType": "application/pdf"},
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.TavilyExtractFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Tavily 文档读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider="tavily",
                    detected_type="pdf",
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.DiffbotExtractFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Diffbot 文档读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider="diffbot",
                    detected_type="pdf",
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider="firecrawl",
                    detected_type="pdf",
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Jina 文档读取失败",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider="jina",
                    detected_type="pdf",
                )
            ),
        ):
            with self.assertRaises(WebFetchError) as raised:
                await fetcher.fetch(request)

        self.assertEqual(502, raised.exception.status_code)
        self.assertEqual("DOCUMENT_PROVIDER_FAILED", raised.exception.error_code)
        self.assertEqual("provider", raised.exception.stage)
        self.assertEqual("pdf", raised.exception.details["detectedType"])
        self.assertEqual("exa", raised.exception.details["provider"])
        self.assertEqual(
            [
                "exa",
                "tavily",
                "diffbot",
                "firecrawl",
                "jina-key",
                "jina-no-key",
            ],
            raised.exception.details["providersTried"],
        )
        self.assertEqual(6, len(raised.exception.details["attempts"]))
        self.assertEqual(402, raised.exception.upstream_status)

    async def test_should_map_missing_provider_to_not_configured(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-jina-missing",
            url="https://example.com/files/report.docx",
        )

        with patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="firecrawl",
                    detected_type="docx",
                    status_code=503,
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Jina 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="jina",
                    detected_type="docx",
                    status_code=503,
                )
            ),
        ):
            with self.assertRaises(WebFetchError) as raised:
                await fetcher.fetch(request)

        self.assertEqual(503, raised.exception.status_code)
        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED",
            raised.exception.error_code,
        )
        self.assertEqual("docx", raised.exception.details["detectedType"])
        self.assertEqual("firecrawl", raised.exception.details["provider"])
        self.assertEqual(
            ["firecrawl", "jina-key", "jina-no-key"],
            raised.exception.details["providersTried"],
        )

    async def test_should_report_extraction_failure_separately(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-extract-failed",
            url="https://example.com/script-only",
        )
        page = DownloadedPage(
            final_url="https://example.com/script-only",
            raw_content="<html><body></body></html>",
            content_type="text/html",
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(return_value=page),
        ), patch.object(
            fetcher,
            "_extract_content",
            return_value=ExtractedContent(
                title="",
                content="",
                content_format="markdown",
                content_source="trafilatura",
                metadata={},
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="firecrawl",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Jina 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="jina",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ):
            with self.assertRaises(WebFetchError) as raised:
                await fetcher.fetch(request)

        self.assertEqual(422, raised.exception.status_code)
        self.assertEqual(
            "CONTENT_EXTRACTION_FAILED",
            raised.exception.error_code,
        )
        self.assertEqual("extract", raised.exception.stage)
        self.assertEqual(
            ["firecrawl", "jina-key", "jina-no-key"],
            raised.exception.details["readerProvidersTried"],
        )

    async def test_should_treat_json_as_text(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-json",
            url="https://api.github.com/repos/example/project/contents",
        )
        page = DownloadedPage(
            final_url=request.url,
            raw_content='{"name":"memory","type":"dir"}',
            content_type="application/json; charset=utf-8",
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(return_value=page),
        ):
            result = await fetcher.fetch(request)

        self.assertEqual('{"name":"memory","type":"dir"}', result.content)
        self.assertEqual("text", result.content_format)
        self.assertEqual("plain_text", result.content_source)

    async def test_should_fall_back_to_reader_chain_when_html_extraction_is_empty(
        self,
    ):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-html-reader-fallback",
            url="https://example.com/script-only",
        )
        page = DownloadedPage(
            final_url=request.url,
            raw_content="<html><body></body></html>",
            content_type="text/html; charset=utf-8",
        )
        provider_result = DocumentProviderContent(
            title="Dynamic page",
            final_url=request.url,
            content="# Rendered body",
            content_format="markdown",
            content_source="firecrawl",
            metadata={"provider": "firecrawl"},
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(return_value=page),
        ), patch.object(
            fetcher,
            "_extract_content",
            return_value=ExtractedContent(
                title="",
                content="",
                content_format="markdown",
                content_source="trafilatura",
                metadata={},
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as firecrawl_fetch, patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(),
        ) as jina_fetch:
            result = await fetcher.fetch(request)

        firecrawl_fetch.assert_awaited_once()
        jina_fetch.assert_not_awaited()
        self.assertEqual("# Rendered body", result.content)
        self.assertEqual("firecrawl", result.content_source)
        self.assertEqual("firecrawl", result.metadata["readerProvider"])
        self.assertTrue(result.metadata["readerFallback"])
        self.assertEqual("trafilatura", result.metadata["originalExtractor"])

    async def test_should_fall_back_to_jina_reader_after_firecrawl_failure(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-html-jina-fallback",
            url="https://example.com/script-only",
        )
        page = DownloadedPage(
            final_url=request.url,
            raw_content="<html><body></body></html>",
            content_type="text/html; charset=utf-8",
        )
        provider_result = DocumentProviderContent(
            title="Jina rendered page",
            final_url=request.url,
            content="# Jina body",
            content_format="markdown",
            content_source="jina",
            metadata={"provider": "jina"},
        )

        with patch.object(
            fetcher,
            "_download_page",
            new=AsyncMock(return_value=page),
        ), patch.object(
            fetcher,
            "_extract_content",
            return_value=ExtractedContent(
                title="",
                content="",
                content_format="markdown",
                content_source="trafilatura",
                metadata={},
            ),
        ), patch(
            "cute_tool.tool.web_fetcher.FirecrawlScrapeFetcher.fetch",
            new=AsyncMock(
                side_effect=DocumentProviderError(
                    "Firecrawl 文档读取服务未配置",
                    error_code="DOCUMENT_PROVIDER_NOT_CONFIGURED",
                    provider="firecrawl",
                    detected_type="html",
                    status_code=503,
                )
            ),
        ) as firecrawl_fetch, patch(
            "cute_tool.tool.web_fetcher.JinaReaderFetcher.fetch",
            new=AsyncMock(return_value=provider_result),
        ) as jina_fetch:
            result = await fetcher.fetch(request)

        firecrawl_fetch.assert_awaited_once()
        jina_fetch.assert_awaited_once()
        self.assertEqual("# Jina body", result.content)
        self.assertEqual("jina", result.content_source)
        self.assertEqual("jina-key", result.metadata["readerProvider"])

    async def test_should_extract_markdown_content_with_trafilatura(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-001", url="https://example.com/article"
        )
        page = DownloadedPage(
            final_url="https://example.com/article",
            raw_content="<html><head><title>测试标题</title></head><body><article>正文</article></body></html>",
            content_type="text/html",
        )

        with patch.object(fetcher, "_download_page", new=AsyncMock(return_value=page)):
            with patch(
                "cute_tool.tool.web_fetcher.trafilatura.extract",
                return_value="# 标题\n\n正文内容",
            ):
                result = await fetcher.fetch(request)

        self.assertEqual("测试标题", result.title)
        self.assertEqual("https://example.com/article", result.final_url)
        self.assertEqual("markdown", result.content_format)
        self.assertEqual("trafilatura", result.content_source)
        self.assertEqual("# 标题\n\n正文内容", result.content)
        self.assertGreater(result.word_count, 0)

    async def test_should_fallback_to_beautifulsoup_when_trafilatura_returns_empty(
        self,
    ):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-002", url="https://example.com/fallback"
        )
        page = DownloadedPage(
            final_url="https://example.com/fallback",
            raw_content="""
            <html>
              <head><title>Fallback 页面</title></head>
              <body>
                <main>
                  <h1>Fallback 页面</h1>
                  <p>第一段正文。</p>
                  <p>第二段正文。</p>
                </main>
              </body>
            </html>
            """,
            content_type="text/html",
        )

        with patch.object(fetcher, "_download_page", new=AsyncMock(return_value=page)):
            with patch(
                "cute_tool.tool.web_fetcher.trafilatura.extract", return_value=""
            ):
                result = await fetcher.fetch(request)

        self.assertEqual("beautifulsoup", result.content_source)
        self.assertIn("第一段正文。", result.content)
        self.assertIn("第二段正文。", result.content)

    async def test_should_return_full_content_without_file_truncation(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-003", url="https://example.com/long"
        )
        page = DownloadedPage(
            final_url="https://example.com/long",
            raw_content="<html><head><title>Long 页面</title></head><body><article>很长的正文</article></body></html>",
            content_type="text/html",
        )

        with patch.object(fetcher, "_download_page", new=AsyncMock(return_value=page)):
            with patch(
                "cute_tool.tool.web_fetcher.trafilatura.extract",
                return_value="0123456789ABCDEFGHIJ",
            ):
                result = await fetcher.fetch(request)

        self.assertEqual("0123456789ABCDEFGHIJ", result.content)

    async def test_should_accept_markdown_text_response(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-004",
            url="https://raw.githubusercontent.com/openai/openai-python/main/README.md",
        )
        page = DownloadedPage(
            final_url="https://raw.githubusercontent.com/openai/openai-python/main/README.md",
            raw_content="# 项目标题\n\n这是一段 Markdown 正文。",
            content_type="text/plain; charset=utf-8",
        )

        with patch.object(fetcher, "_download_page", new=AsyncMock(return_value=page)):
            result = await fetcher.fetch(request)

        self.assertEqual("plain_text", result.content_source)
        self.assertEqual("text", result.content_format)
        self.assertIn("Markdown 正文", result.content)

    async def test_should_extract_deduplicated_link_candidates(self):
        fetcher = WebFetcher()
        request = WebFetchRequest(
            requestId="req-web-links",
            url="https://example.com/article",
        )
        page = DownloadedPage(
            final_url="https://example.com/article",
            raw_content="""
            <html><body>
              <article>
                <a href="/official#notice">官方公告</a>
                <a href="/official#duplicate">重复入口</a>
                <a href="javascript:void(0)">脚本链接</a>
                <a href="/static/chart.png">图片</a>
                <a href="https://other.example/context">背景资料</a>
              </article>
            </body></html>
            """,
            content_type="text/html",
        )

        with patch.object(fetcher, "_download_page", new=AsyncMock(return_value=page)):
            with patch(
                "cute_tool.tool.web_fetcher.trafilatura.extract",
                return_value="正文",
            ):
                result = await fetcher.fetch(request)

        self.assertEqual(
            [
                "https://example.com/official",
                "https://other.example/context",
            ],
            [candidate.url for candidate in result.link_candidates],
        )
        self.assertEqual(
            ["官方公告", "背景资料"],
            [candidate.anchor for candidate in result.link_candidates],
        )

    def test_should_reject_binary_content_type(self):
        fetcher = WebFetcher()

        self.assertFalse(fetcher._is_supported_content_type("application/pdf"))
        self.assertFalse(fetcher._is_supported_content_type("image/png"))
        self.assertTrue(fetcher._is_supported_content_type("text/plain; charset=utf-8"))
        self.assertTrue(fetcher._is_supported_content_type("application/json; charset=utf-8"))
        self.assertTrue(fetcher._is_supported_content_type("application/vnd.github+json"))

    async def test_validated_download_checks_each_redirect_target(self):
        validated = []

        class Validator:
            async def validate(self, url):
                validated.append(url)

        class FakeResponse:
            def __init__(self, url, status, headers, body=""):
                self.url = url
                self.status = status
                self.headers = headers
                self.reason = ""
                self._body = body

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def raise_for_status(self):
                return None

            async def text(self, errors="ignore"):
                return self._body

        responses = [
            FakeResponse(
                "https://example.com/start",
                302,
                {"Location": "https://example.com/final"},
            ),
            FakeResponse(
                "https://example.com/final",
                200,
                {"Content-Type": "text/html; charset=utf-8"},
                "<article>正文</article>",
            ),
        ]

        class FakeSession:
            def __init__(self, **kwargs):
                pass

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return None

            def get(self, url, **kwargs):
                return responses.pop(0)

        with patch(
            "cute_tool.tool.web_fetcher.aiohttp.ClientSession", FakeSession
        ):
            page = await WebFetcher(url_validator=Validator())._download_page(
                "https://example.com/start", 30
            )

        self.assertEqual(
            [
                "https://example.com/start",
                "https://example.com/final",
            ],
            validated,
        )
        self.assertEqual("https://example.com/final", page.final_url)

    async def test_should_reject_response_larger_than_limit(self):
        class Body:
            async def read(self, size):
                return b"12345"[:size]

        class Response:
            headers = {}
            charset = "utf-8"
            content = Body()

        with patch.dict(
            "os.environ",
            {"WEB_FETCH_MAX_RESPONSE_BYTES": "4"},
        ):
            with self.assertRaisesRegex(ValueError, "大小限制"):
                await WebFetcher()._read_response_text(Response())

    async def test_should_read_chunked_response_until_eof(self):
        class Body:
            def __init__(self):
                self.chunks = [
                    b"<html><body><article>",
                    b"chunked body",
                    b"</article></body></html>",
                    b"",
                ]

            async def read(self, size):
                return self.chunks.pop(0)

        class Response:
            headers = {}
            charset = "utf-8"
            content = Body()

        text = await WebFetcher()._read_response_text(Response())

        self.assertEqual(
            "<html><body><article>chunked body</article></body></html>",
            text,
        )


if __name__ == "__main__":
    unittest.main()
