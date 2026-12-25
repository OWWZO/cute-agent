# -*- coding: utf-8 -*-
import os
import unittest
from unittest.mock import patch

from cute_tool.tool.document_fetch.keenable_extract import (
    KeenableExtractFetcher,
)
from cute_tool.tool.document_fetch.models import DocumentProviderError
from cute_tool.tool.search_component.core.errors import SearchProviderError
from cute_tool.tool.search_component.core.registry import (
    AUTO_PROVIDER_ORDER,
    SearchRegistry,
)
from cute_tool.tool.search_component.providers.keenable import (
    KeenableSearchProvider,
)
from cute_tool.tool.web_fetcher import URL_FETCH_PROVIDER_ORDER


class _FakeSearchResponse:
    def __init__(self, text: str, status_code: int = 200):
        self.text = text
        self.status_code = status_code


class _FakeSearchClient:
    def __init__(self, response):
        self.response = response
        self.calls = []

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        return False

    async def request(self, method, url, headers=None, json=None, params=None):
        self.calls.append(
            {
                "method": method,
                "url": url,
                "headers": headers or {},
                "json": json,
                "params": params or {},
            }
        )
        return self.response


def _fake_search_http(response):
    client = _FakeSearchClient(response)
    return (
        patch(
            "cute_tool.tool.search_component.providers.common.httpx.AsyncClient",
            lambda **kwargs: client,
        ),
        client,
    )


class KeenableSearchProviderTest(unittest.IsolatedAsyncioTestCase):
    async def test_search_should_send_key_and_parse_results(self):
        response = _FakeSearchResponse(
            '{"query":"agent","mode":"pro","results":['
            '{"title":"K","url":"https://k.example/doc",'
            '"snippet":"keenable body",'
            '"published_at":"2026-12-20T10:00:00Z"}]}'
        )
        patcher, client = _fake_search_http(response)
        with patcher, patch.dict(
            os.environ, {"KEENABLE_API_KEY": "keen-test"}, clear=False
        ):
            docs = await KeenableSearchProvider().search(
                "agent framework",
                limit=3,
                allowed_domains=["example.com"],
                blocked_domains=["spam.example"],
                start_date="2026-12-01",
                end_date="2026-12-25",
            )

        self.assertEqual(1, len(docs))
        self.assertEqual("keenable body", docs[0].content)
        self.assertEqual("2026-12-20", docs[0].data["publishedDate"])
        call = client.calls[0]
        self.assertEqual("https://api.keenable.ai/v1/search", call["url"])
        self.assertEqual("keen-test", call["headers"]["X-API-Key"])
        self.assertEqual(3, call["json"]["max_results"])
        self.assertEqual("example.com", call["json"]["site"])
        self.assertEqual(["spam.example"], call["json"]["exclude_domains"])
        self.assertEqual("2026-12-01", call["json"]["published_after"])
        self.assertEqual("2026-12-25", call["json"]["published_before"])
        self.assertEqual("provider", docs[0].data["timeFilter"]["mode"])

    async def test_search_http_error_should_raise_for_fallback(self):
        patcher, _ = _fake_search_http(
            _FakeSearchResponse('{"code":"rate_limited"}', status_code=429)
        )
        with patcher, patch.dict(
            os.environ, {"KEENABLE_API_KEY": "keen-test"}, clear=False
        ):
            with self.assertRaises(SearchProviderError):
                await KeenableSearchProvider().search("agent")

    def test_auto_order_should_place_keenable_before_keyless(self):
        order = list(AUTO_PROVIDER_ORDER)
        self.assertEqual(order.index("diffbot") + 1, order.index("keenable"))
        self.assertEqual(
            order.index("keenable") + 1, order.index("tavily-keyless")
        )
        with patch.dict(
            os.environ, {"KEENABLE_API_KEY": "keen-test"}, clear=False
        ):
            registry = SearchRegistry()
            self.assertEqual(["keenable"], registry.resolve_mode("keenable"))
            self.assertIn("keenable", registry.auto_order())

    def test_fetch_chain_should_place_keenable_before_keyless(self):
        order = list(URL_FETCH_PROVIDER_ORDER)
        self.assertEqual(order.index("diffbot") + 1, order.index("keenable"))
        self.assertEqual(
            order.index("keenable") + 1, order.index("tavily-keyless")
        )
        # 抓取链仍是搜索 auto 顺序的子序列
        positions = [AUTO_PROVIDER_ORDER.index(name) for name in order]
        self.assertEqual(sorted(positions), positions)


class _FakeFetchResponse:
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


class _FakeFetchSession:
    def __init__(self, response, captured, session_kwargs=None):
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


class KeenableExtractFetcherTest(unittest.IsolatedAsyncioTestCase):
    async def test_fetch_should_parse_markdown_result(self):
        captured = {}
        response = _FakeFetchResponse(
            200,
            '{"status":"ok","results":[{"status":"ok",'
            '"url":"https://example.com/page","title":"Example",'
            '"content":"# Hello\\n\\nbody","truncated":false,'
            '"total_chars":12,"favicon":"https://example.com/f.ico"}]}',
        )
        with patch.dict(
            os.environ, {"KEENABLE_API_KEY": "keen-test"}, clear=False
        ), patch(
            "cute_tool.tool.document_fetch.keenable_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeFetchSession(response, captured, kwargs),
        ):
            result = await KeenableExtractFetcher().fetch(
                "https://example.com/page", 30
            )

        self.assertEqual("keenable", result.content_source)
        self.assertEqual("Example", result.title)
        self.assertIn("body", result.content)
        self.assertEqual("https://api.keenable.ai/v1/fetch", captured["url"])
        self.assertEqual(
            "keen-test", captured["session"]["headers"]["X-API-Key"]
        )
        self.assertEqual(
            ["https://example.com/page"], captured["kwargs"]["json"]["urls"]
        )

    async def test_fetch_requires_api_key(self):
        with patch.dict(os.environ, {"KEENABLE_API_KEY": ""}, clear=False):
            with self.assertRaises(DocumentProviderError) as raised:
                await KeenableExtractFetcher().fetch(
                    "https://example.com/page", 30
                )
        self.assertEqual(
            "DOCUMENT_PROVIDER_NOT_CONFIGURED", raised.exception.error_code
        )

    async def test_fetch_failed_result_should_raise_for_next_provider(self):
        captured = {}
        response = _FakeFetchResponse(
            200,
            '{"status":"failed","results":[{"status":"no_content",'
            '"url":"https://example.com/page","error":"empty"}]}',
        )
        with patch.dict(
            os.environ, {"KEENABLE_API_KEY": "keen-test"}, clear=False
        ), patch(
            "cute_tool.tool.document_fetch.keenable_extract.aiohttp.ClientSession",
            lambda **kwargs: _FakeFetchSession(response, captured, kwargs),
        ):
            with self.assertRaises(DocumentProviderError):
                await KeenableExtractFetcher().fetch(
                    "https://example.com/page", 30
                )

    async def test_fetch_should_reject_non_public_url(self):
        with patch.dict(
            os.environ, {"KEENABLE_API_KEY": "keen-test"}, clear=False
        ):
            for url in (
                "http://localhost:8080/admin",
                "http://127.0.0.1/admin",
                "http://192.168.1.1/admin",
                "https://user:pass@example.com/page",
            ):
                with self.assertRaises(DocumentProviderError):
                    await KeenableExtractFetcher().fetch(url, 30)


if __name__ == "__main__":
    unittest.main()
