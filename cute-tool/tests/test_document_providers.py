# -*- coding: utf-8 -*-
import unittest
from unittest.mock import patch

from cute_tool.tool.document_fetch.diffbot_extract import DiffbotExtractFetcher
from cute_tool.tool.document_fetch.exa_contents import ExaContentsFetcher
from cute_tool.tool.document_fetch.firecrawl_scrape import FirecrawlScrapeFetcher
from cute_tool.tool.document_fetch.jina_reader import JinaReaderFetcher
from cute_tool.tool.document_fetch.models import DocumentProviderError
from cute_tool.tool.document_fetch.tavily_extract import TavilyExtractFetcher


class _FakeResponse:
    def __init__(self, status: int, body: str):
        self.status = status
        self._body = body

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        return None

    async def text(self, errors="ignore"):
        return self._body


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


if __name__ == "__main__":
    unittest.main()
