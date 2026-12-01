# -*- coding: utf-8 -*-
import asyncio
import unittest
from unittest.mock import AsyncMock, patch

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import (
    SearchBase,
    SearchProviderError,
)
from cute_tool.tool.search_component.core.router import SearchRouter


def _doc(title: str, url: str, content: str) -> Doc:
    return Doc(doc_type="web_page", title=title, link=url, content=content)


class FakeProvider:
    def __init__(self, docs=None, error=None, delay=0.0, name="fake"):
        self._docs = docs or []
        self._error = error
        self._delay = delay
        self._engine = name
        self.calls = []

    async def search(
        self,
        query: str,
        request_id: str = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ):
        self.calls.append(
            {"query": query, "request_id": request_id, "limit": limit}
        )
        if self._delay:
            await asyncio.sleep(self._delay)
        if self._error:
            raise self._error
        return list(self._docs)


class FakeRegistry:
    def __init__(self, providers):
        self._providers = providers

    def create(self, name):
        return self._providers[name]


class SearchRouterFallbackTest(unittest.IsolatedAsyncioTestCase):
    async def test_should_skip_error_and_empty_until_first_hit(self):
        broken = FakeProvider(error=RuntimeError("boom"), name="broken")
        empty = FakeProvider(name="empty")
        good = FakeProvider(
            [_doc("A", "https://example.com/a", "body a")],
            name="good",
        )
        router = SearchRouter(
            registry=FakeRegistry(
                {"broken": broken, "empty": empty, "good": good}
            ),
            timeout_seconds=1,
        )

        result = await router.fallback(
            "AI Agent",
            ["broken", "empty", "good"],
            request_id="req-1",
            limit=3,
        )

        self.assertEqual("good", result.provider)
        self.assertEqual(["https://example.com/a"], [doc.link for doc in result.docs])
        self.assertEqual(
            ["error", "empty", "ok"],
            [attempt.status for attempt in result.attempts],
        )
        self.assertEqual(3, good.calls[0]["limit"])
        self.assertEqual("req-1", good.calls[0]["request_id"])

    async def test_should_return_empty_when_all_providers_are_empty(self):
        router = SearchRouter(
            registry=FakeRegistry({"empty": FakeProvider(name="empty")}),
            timeout_seconds=1,
        )

        result = await router.fallback("AI Agent", ["empty"])

        self.assertEqual([], result.docs)
        self.assertEqual("empty", result.provider)
        self.assertEqual(["empty"], [attempt.status for attempt in result.attempts])

    async def test_should_raise_when_all_providers_fail(self):
        router = SearchRouter(
            registry=FakeRegistry(
                {
                    "one": FakeProvider(error=RuntimeError("one"), name="one"),
                    "two": FakeProvider(error=RuntimeError("two"), name="two"),
                }
            ),
            timeout_seconds=1,
        )

        with self.assertRaises(SearchProviderError) as raised:
            await router.fallback("AI Agent", ["one", "two"])

        self.assertEqual("all_failed", raised.exception.kind)
        self.assertEqual(
            ["error", "error"],
            [attempt.status for attempt in raised.exception.attempts],
        )

    async def test_should_continue_after_provider_timeout(self):
        slow = FakeProvider(
            [_doc("slow", "https://example.com/slow", "slow body")],
            delay=0.2,
            name="slow",
        )
        fast = FakeProvider(
            [_doc("fast", "https://example.com/fast", "fast body")],
            name="fast",
        )
        router = SearchRouter(
            registry=FakeRegistry({"slow": slow, "fast": fast}),
            timeout_seconds=0.05,
        )

        result = await router.fallback("AI Agent", ["slow", "fast"])

        self.assertEqual("fast", result.provider)
        self.assertEqual("error", result.attempts[0].status)
        self.assertEqual("ok", result.attempts[1].status)

    async def test_should_continue_after_content_parser_failure(self):
        first = FakeProvider(
            [_doc("first", "https://example.com/first", "first body")],
            name="first",
        )
        second = FakeProvider(
            [_doc("second", "https://example.com/second", "second body")],
            name="second",
        )
        router = SearchRouter(
            registry=FakeRegistry({"first": first, "second": second}),
            timeout_seconds=1,
        )
        parsed = [_doc("second", "https://example.com/second", "parsed body")]

        with patch.object(
            SearchBase,
            "parser",
            new_callable=AsyncMock,
            side_effect=[RuntimeError("parse boom"), parsed],
        ):
            result = await router.fallback(
                "AI Agent",
                ["first", "second"],
                parse_content=True,
            )

        self.assertEqual("second", result.provider)
        self.assertEqual("empty", result.attempts[0].status)
        self.assertEqual("ok", result.attempts[1].status)


class SearchRouterFanoutTest(unittest.IsolatedAsyncioTestCase):
    async def test_should_isolate_errors_and_dedupe_by_url_then_content(self):
        first = FakeProvider(
            [_doc("A", "https://example.com/a/", "same body")],
            name="first",
        )
        second = FakeProvider(
            [
                _doc("A mirror", "https://example.com/a", "mirror body"),
                _doc("B", "https://example.com/b", "same body"),
                _doc("C", "https://example.com/c", "unique body"),
            ],
            name="second",
        )
        broken = FakeProvider(error=RuntimeError("boom"), name="broken")
        router = SearchRouter(
            registry=FakeRegistry(
                {"first": first, "second": second, "broken": broken}
            ),
            timeout_seconds=1,
        )

        docs = await router.fanout(
            "AI Agent",
            ["first", "broken", "second"],
            request_id="req-2",
            limit=5,
        )

        self.assertEqual(
            ["https://example.com/a/", "https://example.com/c"],
            [doc.link for doc in docs],
        )
        self.assertEqual(5, first.calls[0]["limit"])

    async def test_should_parse_content_and_forward_jina_reader_flag(self):
        provider = FakeProvider(
            [_doc("A", "https://example.com/a", "snippet")],
            name="one",
        )
        router = SearchRouter(
            registry=FakeRegistry({"one": provider}),
            timeout_seconds=1,
        )
        parsed = [
            _doc("A", "https://example.com/a", "full article"),
        ]

        with patch.object(
            SearchBase, "parser", new_callable=AsyncMock
        ) as mock_parser:
            mock_parser.return_value = parsed
            docs = await router.fanout(
                "AI Agent",
                ["one"],
                parse_content=True,
                use_jina_reader=False,
            )

        self.assertEqual("full article", docs[0].content)
        self.assertFalse(mock_parser.await_args.kwargs["use_jina_reader"])


if __name__ == "__main__":
    unittest.main()
