# -*- coding: utf-8 -*-
import asyncio
import unittest

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import (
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
            [_doc("A", "https://example.com/a", "AI Agent body a")],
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
            [_doc("slow", "https://example.com/slow", "AI Agent slow body")],
            delay=0.2,
            name="slow",
        )
        fast = FakeProvider(
            [_doc("fast", "https://example.com/fast", "AI Agent fast body")],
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

    async def test_should_keep_empty_content_for_resolver(self):
        provider = FakeProvider(
            [_doc("AI Agent empty", "https://example.com/empty", "")],
            name="empty",
        )
        router = SearchRouter(
            registry=FakeRegistry({"empty": provider}),
            timeout_seconds=1,
        )

        async def resolver(docs, *, request_id=None):
            self.assertEqual("req-resolve", request_id)
            docs[0].content = "AI Agent resolved body"
            return docs

        result = await router.fallback(
            "AI Agent",
            ["empty"],
            request_id="req-resolve",
            content_resolver=resolver,
        )

        self.assertEqual("empty", result.provider)
        self.assertEqual("AI Agent resolved body", result.docs[0].content)


class SearchRouterFanoutTest(unittest.IsolatedAsyncioTestCase):
    async def test_should_isolate_errors_and_dedupe_by_url_then_content(self):
        first = FakeProvider(
            [_doc("A", "https://example.com/a/", "AI Agent same body")],
            name="first",
        )
        second = FakeProvider(
            [
                _doc("A mirror", "https://example.com/a", "AI Agent mirror body"),
                _doc("B", "https://example.com/b", "AI Agent same body"),
                _doc("C", "https://example.com/c", "AI Agent unique body"),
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

    async def test_should_apply_content_resolver_to_fanout_docs(self):
        provider = FakeProvider(
            [_doc("A", "https://example.com/a", "AI Agent snippet")],
            name="one",
        )
        router = SearchRouter(
            registry=FakeRegistry({"one": provider}),
            timeout_seconds=1,
        )

        async def resolver(docs, *, request_id=None):
            self.assertEqual("req-fanout", request_id)
            docs[0].content = "AI Agent full article"
            return docs

        docs = await router.fanout(
            "AI Agent",
            ["one"],
            request_id="req-fanout",
            content_resolver=resolver,
        )

        self.assertEqual("AI Agent full article", docs[0].content)


class SearchRouterQuotaCircuitTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        from cute_tool.tool.search_component.core.router import (
            reset_quota_circuit,
        )

        reset_quota_circuit()

    def tearDown(self):
        from cute_tool.tool.search_component.core.router import (
            reset_quota_circuit,
        )

        reset_quota_circuit()

    async def test_quota_error_trips_circuit_and_skips_provider_next_time(self):
        exa = FakeProvider(
            error=SearchProviderError(
                "exa HTTP 402: quota exhausted",
                provider="exa",
                kind="quota",
                retryable=False,
            ),
            name="exa",
        )
        tavily = FakeProvider(
            [_doc("T", "https://example.com/t", "AI Agent tavily body")],
            name="tavily",
        )
        router = SearchRouter(
            registry=FakeRegistry({"exa": exa, "tavily": tavily}),
            timeout_seconds=1,
        )

        first = await router.fallback("AI Agent", ["exa", "tavily"])
        second = await router.fallback("AI Agent", ["exa", "tavily"])

        self.assertEqual("tavily", first.provider)
        self.assertEqual("tavily", second.provider)
        self.assertEqual(1, len(exa.calls))
        self.assertEqual(
            ["circuit_open", "ok"],
            [attempt.status for attempt in second.attempts],
        )


class SearchRouterRelevanceGateTest(unittest.IsolatedAsyncioTestCase):
    async def test_zero_relevant_docs_moves_to_next_provider(self):
        tavily = FakeProvider(
            [
                _doc(
                    "北京天气预报",
                    "https://example.com/beijing",
                    "北京今天晴，最高气温 20 度。",
                ),
                _doc(
                    "上海天气预报",
                    "https://example.com/shanghai",
                    "上海今天多云，最高气温 22 度。",
                ),
            ],
            name="tavily",
        )
        keenable = FakeProvider(
            [
                _doc(
                    "厦门天气预报",
                    "https://example.com/xiamen",
                    "厦门明天多云转晴，最高气温 28 度。",
                )
            ],
            name="keenable",
        )
        router = SearchRouter(
            registry=FakeRegistry(
                {"tavily": tavily, "keenable": keenable}
            ),
            timeout_seconds=1,
        )

        result = await router.fallback(
            "厦门明天天气怎么样", ["tavily", "keenable"]
        )

        self.assertEqual("keenable", result.provider)
        self.assertEqual(
            ["https://example.com/xiamen"],
            [doc.link for doc in result.docs],
        )
        self.assertEqual(
            ["irrelevant", "ok"],
            [attempt.status for attempt in result.attempts],
        )

    async def test_irrelevant_docs_are_dropped_from_hit_batch(self):
        tavily = FakeProvider(
            [
                _doc(
                    "厦门天气预报",
                    "https://example.com/xiamen",
                    "厦门明天多云转晴。",
                ),
                _doc(
                    "北京天气预报",
                    "https://example.com/beijing",
                    "北京明天晴。",
                ),
            ],
            name="tavily",
        )
        router = SearchRouter(
            registry=FakeRegistry({"tavily": tavily}),
            timeout_seconds=1,
        )

        result = await router.fallback("厦门明天天气怎么样", ["tavily"])

        self.assertEqual(
            ["https://example.com/xiamen"],
            [doc.link for doc in result.docs],
        )


if __name__ == "__main__":
    unittest.main()
