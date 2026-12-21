# -*- coding: utf-8 -*-
import json
import unittest
from unittest.mock import patch

from cute_tool.tool.document_fetch.anysearch_extract import (
    AnySearchExtractFetcher,
)
from cute_tool.tool.document_fetch.diffbot_extract import DiffbotExtractFetcher
from cute_tool.tool.document_fetch.exa_contents import ExaContentsFetcher
from cute_tool.tool.document_fetch.firecrawl_scrape import FirecrawlScrapeFetcher
from cute_tool.tool.document_fetch.jina_reader import JinaReaderFetcher
from cute_tool.tool.document_fetch.mcp_fetch import (
    ExaMcpFetchFetcher,
    ParallelMcpFetchFetcher,
)
from cute_tool.tool.document_fetch.models import DocumentProviderError
from cute_tool.tool.document_fetch.tavily_extract import TavilyExtractFetcher


class _FakeResponse:
    def __init__(self, status: int, body: str):
        self.status = status
        self._body = body
        self.headers = {}

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        return None

    async def text(self, errors="ignore"):
        return self._body


class _OversizedResponse(_FakeResponse):
    """声明超大 Content-Length，正文本身不读。"""

    def __init__(self):
        super().__init__(200, "")
        self.headers = {"Content-Length": str(3_000_000)}


class _FakeSession:
    def __init__(self, response: _FakeResponse, captured: dict, session_kwargs=None):
        self._response = response
        self._captured = captured
        self._captured["session"] = session_kwargs or {}

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        return None

    def post(self, url, **kwargs):
        self._captured["method"] = "POST"
        self._captured["url"] = url
        self._captured["kwargs"] = kwargs
        return self._response

    def get(self, url, **kwargs):
        self._captured["method"] = "GET"
        self._captured["url"] = url
        self._captured["kwargs"] = kwargs
        return self._response


class DocumentProviderTest(unittest.IsolatedAsyncioTestCase):
    async def test_exa_contents_parses_text_result(self):
        captured = {}
        response = _FakeResponse(
            200,
            '{"results":[{"url":"https://example.com/report.pdf",'
            '"title":"Report","text":"PDF body"}]}',
        )

        with patch.dict("os.environ", {"EXA_API_KEY": "exa-key"}), patch(
            "cute_tool.tool.document_fetch.exa_contents.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await ExaContentsFetcher().fetch(
                "https://example.com/report.pdf", 30
            )

        self.assertEqual("PDF body", result.content)
        self.assertEqual("Report", result.title)
        self.assertEqual("exa", result.content_source)
        self.assertEqual("exa", result.metadata["provider"])
        self.assertEqual("https://api.exa.ai/contents", captured["url"])

    async def test_exa_contents_requires_api_key(self):
        with patch.dict("os.environ", {"EXA_API_KEY": ""}):
            with self.assertRaises(DocumentProviderError) as raised:
                await ExaContentsFetcher().fetch(
                    "https://example.com/report.pdf", 30
                )

        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED", raised.exception.error_code
        )
        self.assertEqual(503, raised.exception.status_code)

    async def test_oversized_content_length_is_rejected_before_read(self):
        with patch.dict("os.environ", {"EXA_API_KEY": "exa-key"}), patch(
            "cute_tool.tool.document_fetch.exa_contents.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(_OversizedResponse(), {}, kwargs),
        ):
            with self.assertRaises(DocumentProviderError) as raised:
                await ExaContentsFetcher().fetch(
                    "https://example.com/report.pdf", 30
                )

        self.assertEqual("RESPONSE_TOO_LARGE", raised.exception.error_code)
        self.assertEqual(413, raised.exception.status_code)

    async def test_oversized_chunked_body_aborts_mid_stream(self):
        class _ChunkedResponse(_FakeResponse):
            def __init__(self):
                super().__init__(200, "")
                self.charset = "utf-8"
                self._body_bytes = b"x" * (4 * 700 * 1024)
                self._offset = 0
                self.content = self

            async def read(self, size=-1):
                if self._offset >= len(self._body_bytes):
                    return b""
                end = len(self._body_bytes) if not size or size < 0 else min(
                    len(self._body_bytes), self._offset + size
                )
                chunk = self._body_bytes[self._offset:end]
                self._offset = end
                return chunk

        with patch.dict(
            "os.environ",
            {"EXA_API_KEY": "exa-key", "DOCUMENT_FETCH_MAX_RESPONSE_BYTES": "1000000"},
        ), patch(
            "cute_tool.tool.document_fetch.exa_contents.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(_ChunkedResponse(), {}, kwargs),
        ):
            with self.assertRaises(DocumentProviderError) as raised:
                await ExaContentsFetcher().fetch(
                    "https://example.com/report.pdf", 30
                )

        self.assertEqual("RESPONSE_TOO_LARGE", raised.exception.error_code)

    async def test_jina_reader_returns_markdown_text(self):
        captured = {}
        response = _FakeResponse(200, "# Word body")

        with patch(
            "cute_tool.tool.document_fetch.jina_reader.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await JinaReaderFetcher().fetch(
                "https://example.com/report.docx", 30
            )

        self.assertEqual("# Word body", result.content)
        self.assertEqual("jina", result.content_source)
        self.assertEqual("markdown", result.content_format)
        self.assertEqual("https://r.jina.ai/", captured["url"])
        self.assertEqual("text", captured["session"]["headers"]["X-Return-Format"])

    async def test_jina_reader_maps_empty_body_to_provider_error(self):
        response = _FakeResponse(200, "   ")

        with patch(
            "cute_tool.tool.document_fetch.jina_reader.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, {}, kwargs),
        ):
            with self.assertRaises(DocumentProviderError) as raised:
                await JinaReaderFetcher().fetch(
                    "https://example.com/report.docx", 30
                )

        self.assertEqual("DOCUMENT_PROVIDER_FAILED", raised.exception.error_code)

    async def test_tavily_extract_parses_raw_content(self):
        captured = {}
        response = _FakeResponse(
            200,
            '{"results":[{"url":"https://example.com/report.pdf",'
            '"title":"Report","raw_content":"PDF body"}]}',
        )

        with patch.dict("os.environ", {"TAVILY_API_KEY": "tvly-key"}), patch(
            "cute_tool.tool.document_fetch.tavily_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await TavilyExtractFetcher().fetch(
                "https://example.com/report.pdf", 30
            )

        self.assertEqual("PDF body", result.content)
        self.assertEqual("tavily", result.content_source)
        self.assertEqual("https://api.tavily.com/extract", captured["url"])
        self.assertEqual(
            "Bearer tvly-key", captured["session"]["headers"]["Authorization"]
        )

    async def test_tavily_extract_requires_api_key(self):
        with patch.dict("os.environ", {"TAVILY_API_KEY": ""}):
            with self.assertRaises(DocumentProviderError) as raised:
                await TavilyExtractFetcher().fetch(
                    "https://example.com/report.pdf", 30
                )

        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED", raised.exception.error_code
        )

    async def test_tavily_extract_keyless_uses_access_mode_header(self):
        captured = {}
        response = _FakeResponse(
            200,
            '{"results":[{"url":"https://example.com/page",'
            '"title":"Example","raw_content":"Page body"}]}',
        )

        with patch.dict("os.environ", {"TAVILY_API_KEY": ""}), patch(
            "cute_tool.tool.document_fetch.tavily_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await TavilyExtractFetcher(use_keyless=True).fetch(
                "https://example.com/page", 30
            )

        self.assertEqual("Page body", result.content)
        self.assertEqual("tavily-keyless", result.content_source)
        self.assertEqual(
            "keyless",
            captured["session"]["headers"]["X-Tavily-Access-Mode"],
        )
        self.assertNotIn("Authorization", captured["session"]["headers"])

    async def test_firecrawl_scrape_parses_markdown(self):
        captured = {}
        response = _FakeResponse(
            200,
            '{"success":true,"data":{"markdown":"# Deck body",'
            '"metadata":{"title":"Deck","sourceURL":"https://example.com/deck.pptx"}}}',
        )

        with patch.dict("os.environ", {"FIRECRAWL_API_KEY": "fc-key"}), patch(
            "cute_tool.tool.document_fetch.firecrawl_scrape.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await FirecrawlScrapeFetcher().fetch(
                "https://example.com/deck.pptx", 30
            )

        self.assertEqual("# Deck body", result.content)
        self.assertEqual("Deck", result.title)
        self.assertEqual("firecrawl", result.content_source)
        self.assertEqual("POST", captured["method"])
        self.assertEqual(
            ["markdown"], captured["kwargs"]["json"]["formats"]
        )

    async def test_firecrawl_scrape_requires_api_key(self):
        with patch.dict("os.environ", {"FIRECRAWL_API_KEY": ""}):
            with self.assertRaises(DocumentProviderError) as raised:
                await FirecrawlScrapeFetcher().fetch(
                    "https://example.com/deck.pptx", 30
                )

        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED", raised.exception.error_code
        )

    async def test_diffbot_extract_parses_article_text(self):
        captured = {}
        response = _FakeResponse(
            200,
            '{"objects":[{"type":"article","title":"Report",'
            '"url":"https://example.com/report.pdf","text":"PDF body"}]}',
        )

        with patch.dict("os.environ", {"DIFFBOT_API_KEY": "diffbot-key"}), patch(
            "cute_tool.tool.document_fetch.diffbot_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await DiffbotExtractFetcher().fetch(
                "https://example.com/report.pdf", 30
            )

        self.assertEqual("PDF body", result.content)
        self.assertEqual("Report", result.title)
        self.assertEqual("diffbot", result.content_source)
        self.assertEqual("GET", captured["method"])
        self.assertIn("token=diffbot-key", captured["url"])

    async def test_diffbot_extract_requires_api_key(self):
        with patch.dict("os.environ", {"DIFFBOT_API_KEY": ""}):
            with self.assertRaises(DocumentProviderError) as raised:
                await DiffbotExtractFetcher().fetch(
                    "https://example.com/report.pdf", 30
                )

        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED", raised.exception.error_code
        )

    async def test_anysearch_extract_parses_content(self):
        captured = {}
        response = _FakeResponse(
            200,
            '{"code":0,"message":"success","data":{"url":"https://example.com/page",'
            '"title":"Example","content":"Extracted body"}}',
        )

        with patch.dict(
            "os.environ",
            {
                "ANYSEARCH_API_KEY": "any-key",
                "ANYSEARCH_EXTRACT_URL": "",
            },
        ), patch(
            "cute_tool.tool.document_fetch.anysearch_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await AnySearchExtractFetcher().fetch(
                "https://example.com/page", 30
            )

        self.assertEqual("Extracted body", result.content)
        self.assertEqual("Example", result.title)
        self.assertEqual("anysearch", result.content_source)
        self.assertEqual("https://api.anysearch.com/v1/extract", captured["url"])
        self.assertEqual(
            {"url": "https://example.com/page"}, captured["kwargs"]["json"]
        )
        self.assertEqual(
            "Bearer any-key",
            captured["session"]["headers"]["Authorization"],
        )

    async def test_anysearch_extract_requires_api_key(self):
        with patch.dict("os.environ", {"ANYSEARCH_API_KEY": ""}):
            with self.assertRaises(DocumentProviderError) as raised:
                await AnySearchExtractFetcher().fetch(
                    "https://example.com/page", 30
                )

        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED", raised.exception.error_code
        )

    async def test_anysearch_extract_maps_api_error_code(self):
        response = _FakeResponse(
            200,
            '{"code":-1,"message":"unsupported","data":{}}',
        )

        with patch.dict("os.environ", {"ANYSEARCH_API_KEY": "any-key"}), patch(
            "cute_tool.tool.document_fetch.anysearch_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, {}, kwargs),
        ):
            with self.assertRaises(DocumentProviderError) as raised:
                await AnySearchExtractFetcher().fetch(
                    "https://example.com/page", 30
                )

        self.assertEqual("DOCUMENT_PROVIDER_FAILED", raised.exception.error_code)
        self.assertEqual(-1, raised.exception.details["code"])

    async def test_exa_mcp_fetch_parses_sse_markdown(self):
        captured = {}
        result_text = (
            "# Example Domain\n"
            "URL: https://example.com\n\n"
            "Example Domain body"
        )
        body = (
            "event: message\n"
            "data: "
            + json.dumps(
                {
                    "jsonrpc": "2.0",
                    "id": 1,
                    "result": {
                        "content": [{"type": "text", "text": result_text}]
                    },
                }
            )
        )
        response = _FakeResponse(200, body)

        with patch.dict("os.environ", {"EXA_MCP_URL": ""}), patch(
            "cute_tool.tool.document_fetch.mcp_fetch.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await ExaMcpFetchFetcher().fetch(
                "https://example.com", 30
            )

        self.assertEqual("Example Domain", result.title)
        self.assertEqual("https://example.com", result.final_url)
        self.assertEqual("Example Domain body", result.content)
        self.assertEqual("markdown", result.content_format)
        self.assertEqual("exa-mcp", result.content_source)
        self.assertEqual("https://mcp.exa.ai/mcp", captured["url"])
        request_payload = captured["kwargs"]["json"]
        self.assertEqual("web_fetch_exa", request_payload["params"]["name"])
        self.assertEqual(
            {"urls": ["https://example.com"], "maxCharacters": 20000},
            request_payload["params"]["arguments"],
        )

    async def test_parallel_mcp_fetch_prefers_full_content(self):
        captured = {}
        tool_text = json.dumps(
            {
                "results": [
                    {
                        "url": "https://example.com",
                        "title": "Example",
                        "full_content": "Full page body",
                        "excerpts": ["Excerpt body"],
                    }
                ],
                "errors": [],
            }
        )
        response = _FakeResponse(
            200,
            json.dumps(
                {
                    "jsonrpc": "2.0",
                    "id": 1,
                    "result": {"content": [{"type": "text", "text": tool_text}]},
                }
            ),
        )

        with patch.dict("os.environ", {"PARALLEL_MCP_URL": ""}), patch(
            "cute_tool.tool.document_fetch.mcp_fetch.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, captured, kwargs),
        ):
            result = await ParallelMcpFetchFetcher().fetch(
                "https://example.com", 30
            )

        self.assertEqual("Example", result.title)
        self.assertEqual("Full page body", result.content)
        self.assertEqual("parallel-mcp", result.content_source)
        self.assertEqual("https://search.parallel.ai/mcp", captured["url"])
        request_payload = captured["kwargs"]["json"]
        self.assertEqual("web_fetch", request_payload["params"]["name"])
        self.assertTrue(
            request_payload["params"]["arguments"]["full_content"]
        )

    async def test_parallel_mcp_fetch_falls_back_to_excerpts(self):
        tool_text = json.dumps(
            {
                "results": [
                    {
                        "url": "https://example.com",
                        "title": "Example",
                        "full_content": "",
                        "excerpts": ["First excerpt", "Second excerpt"],
                    }
                ]
            }
        )
        response = _FakeResponse(
            200,
            json.dumps(
                {
                    "jsonrpc": "2.0",
                    "id": 1,
                    "result": {"content": [{"type": "text", "text": tool_text}]},
                }
            ),
        )

        with patch(
            "cute_tool.tool.document_fetch.mcp_fetch.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, {}, kwargs),
        ):
            result = await ParallelMcpFetchFetcher().fetch(
                "https://example.com", 30
            )

        self.assertEqual(
            "First excerpt\n\nSecond excerpt", result.content
        )

    async def test_parallel_mcp_fetch_maps_provider_error_status(self):
        tool_text = json.dumps(
            {
                "results": [],
                "errors": [
                    {
                        "url": "https://example.com/missing",
                        "error_type": "fetch_error",
                        "http_status_code": 403,
                        "content": None,
                    }
                ],
            }
        )
        response = _FakeResponse(
            200,
            json.dumps(
                {
                    "jsonrpc": "2.0",
                    "id": 1,
                    "result": {"content": [{"type": "text", "text": tool_text}]},
                }
            ),
        )

        with patch(
            "cute_tool.tool.document_fetch.mcp_fetch.aiohttp.ClientSession",
            lambda **kwargs: _FakeSession(response, {}, kwargs),
        ):
            with self.assertRaises(DocumentProviderError) as raised:
                await ParallelMcpFetchFetcher().fetch(
                    "https://example.com/missing", 30
                )

        self.assertEqual("DOCUMENT_PROVIDER_FAILED", raised.exception.error_code)
        self.assertEqual(403, raised.exception.upstream_status)


if __name__ == "__main__":
    unittest.main()
