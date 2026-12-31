# -*- coding: utf-8 -*-
import asyncio
import os
import unittest
from unittest.mock import AsyncMock, patch

from cute_tool.model.document import Doc
from cute_tool.model.research import ResearchAction
from cute_tool.tool.deepsearch import DeepSearch
from cute_tool.tool.search_component.core.router import (
    SearchAttempt,
    SearchResult,
    SearchRouter,
)
from cute_tool.tool.search_component.search_engine import DDGSearch


class DeepSearchEngineSelectionTest(unittest.IsolatedAsyncioTestCase):
    def test_should_default_to_auto_when_env_is_empty(self):
        with patch.dict(os.environ, {"USE_SEARCH_ENGINE": ""}, clear=False):
            search = DeepSearch()
        self.assertEqual(["auto"], search.engines)

    def test_should_respect_explicit_search_engines_argument(self):
        search = DeepSearch(engines=["ddg"])
        self.assertEqual(["ddg"], search.engines)

    async def _run_search_without_blocking(self):
        search = DeepSearch(engines=["ddg"])

        async def fake_search(query, request_id):
            await asyncio.sleep(0.08)
            return [Doc(doc_type="web_page", title=query, content=query)]

        search._search_single_query = fake_search
        search_finished_at = None
        heartbeat_at = None

        async def heartbeat():
            nonlocal heartbeat_at
            await asyncio.sleep(0.02)
            heartbeat_at = asyncio.get_running_loop().time()

        search_task = asyncio.create_task(
            search._search_actions_and_dedup(
                [ResearchAction(type="search", tool="web_search", query="query")],
                request_id="req-1",
            )
        )
        heartbeat_task = asyncio.create_task(heartbeat())
        await search_task
        search_finished_at = asyncio.get_running_loop().time()
        await heartbeat_task

        return heartbeat_at, search_finished_at

    def test_search_should_not_block_event_loop(self):
        heartbeat_at, search_finished_at = asyncio.run(self._run_search_without_blocking())

        self.assertLess(heartbeat_at, search_finished_at)

    async def test_search_queries_should_use_router_fanout(self):
        search = DeepSearch(engines=["ddg"])
        provider_doc = Doc(
            doc_type="web_page",
            title="query A",
            link="https://example.com/a",
            content="query " + "x" * 1500,
            data={"search_engine": "ddg", "content_source": "provider"},
        )

        with patch.object(
            DDGSearch, "search", new_callable=AsyncMock
        ) as mock_search, patch.object(
            search._url_fetch_cache, "get", new_callable=AsyncMock
        ) as mock_fetch:
            mock_search.return_value = [provider_doc]
            docs, groups = await search._search_actions_and_dedup(
                [ResearchAction(type="search", tool="web_search", query="query")],
                request_id="req-1",
            )

        mock_fetch.assert_not_awaited()
        self.assertEqual(1, len(docs))
        self.assertEqual("https://example.com/a", docs[0].link)
        self.assertEqual("query", docs[0].data["search_query"])
        self.assertEqual("provider", docs[0].data["content_source"])
        self.assertEqual(1, len(groups))
        self.assertEqual("req-1", mock_search.await_args.kwargs["request_id"])

    async def test_empty_provider_content_reaches_web_fetch_through_router(self):
        search = DeepSearch(engines=["ddg"])
        provider_doc = Doc(
            doc_type="web_page",
            title="query Empty",
            link="https://example.com/empty",
            content="",
            data={"search_engine": "ddg", "content_source": "provider"},
        )
        fetched_doc = Doc(
            doc_type="web_page",
            title="Fetched",
            link="https://example.com/empty",
            content="query full page content",
            data={"content_source": "trafilatura"},
        )

        with patch.object(
            DDGSearch, "search", new_callable=AsyncMock
        ) as mock_search, patch.object(
            search._url_fetch_cache,
            "get",
            new_callable=AsyncMock,
            return_value=fetched_doc,
        ) as mock_fetch:
            mock_search.return_value = [provider_doc]
            docs, _ = await search._search_actions_and_dedup(
                [ResearchAction(type="search", tool="web_search", query="query")],
                request_id="req-empty",
            )

        mock_fetch.assert_awaited_once()
        self.assertEqual("query full page content", docs[0].content)
        self.assertEqual("trafilatura", docs[0].data["content_source"])

    async def test_auto_mode_should_use_ordered_fallback(self):
        search = DeepSearch(engines=["auto"])
        result = SearchResult(
            docs=[
                Doc(
                    doc_type="web_page",
                    title="A",
                    link="https://example.com/a",
                    content="x" * 1500,
                    data={"content_source": "provider"},
                )
            ],
            provider="exa",
            attempts=[
                SearchAttempt(
                    provider="exa",
                    status="ok",
                    hits=1,
                    duration_ms=5,
                )
            ],
        )

        with patch.object(
            SearchRouter,
            "auto_providers",
            return_value=["exa", "tavily"],
        ), patch.object(
            SearchRouter,
            "fallback",
            new_callable=AsyncMock,
            return_value=result,
        ) as fallback:
            docs = await search._search_single_query(
                query="query", request_id="req-auto"
            )

        self.assertEqual(1, len(docs))
        self.assertEqual(["exa", "tavily"], fallback.await_args.kwargs["providers"])
        self.assertEqual(
            search._enrich_search_docs,
            fallback.await_args.kwargs["content_resolver"],
        )
        self.assertNotIn("parse_content", fallback.await_args.kwargs)
        self.assertNotIn("use_jina_reader", fallback.await_args.kwargs)

    async def test_explicit_engines_should_use_fanout_with_content_resolver(self):
        search = DeepSearch(engines=["ddg"])
        docs = [
            Doc(
                doc_type="web_page",
                title="A",
                link="https://example.com/a",
                content="x" * 1500,
            )
        ]

        with patch.object(
            search._search_router,
            "fanout",
            new_callable=AsyncMock,
            return_value=docs,
        ) as fanout:
            result = await search._search_single_query(
                query="query", request_id="req-fanout"
            )

        self.assertEqual(docs, result)
        self.assertEqual(["ddg"], fanout.await_args.kwargs["providers"])
        self.assertEqual(
            search._enrich_search_docs,
            fanout.await_args.kwargs["content_resolver"],
        )

    async def test_should_reuse_sufficient_provider_content_without_web_fetch(self):
        search = DeepSearch(engines=["ddg"])
        doc = Doc(
            doc_type="web_page",
            title="A",
            link="https://example.com/a",
            content="x" * 1500,
            data={"content_source": "provider"},
        )

        with patch.object(
            search._url_fetch_cache, "get", new_callable=AsyncMock
        ) as mock_fetch:
            docs = await search._enrich_search_docs([doc], request_id="req")

        mock_fetch.assert_not_awaited()
        self.assertEqual("x" * 1500, docs[0].content)
        self.assertEqual("provider", docs[0].data["content_source"])

    async def test_should_web_fetch_all_short_empty_or_truncated_urls(self):
        search = DeepSearch(engines=["ddg"])
        short_doc = Doc(
            doc_type="web_page",
            title="Short",
            link="https://example.com/short",
            content="snippet",
            data={"content_source": "provider"},
        )
        empty_doc = Doc(
            doc_type="web_page",
            title="Empty",
            link="https://example.com/empty",
            content="",
            data={"content_source": "provider"},
        )
        truncated_doc = Doc(
            doc_type="web_page",
            title="Truncated",
            link="https://example.com/truncated",
            content="x" * 1500,
            data={
                "content_source": "provider",
                "content_truncated": True,
            },
        )
        sufficient_doc = Doc(
            doc_type="web_page",
            title="Enough",
            link="https://example.com/enough",
            content="y" * 1500,
            data={"content_source": "provider"},
        )

        async def fake_get(url, **kwargs):
            return Doc(
                doc_type="web_page",
                title=f"Fetched {url}",
                link=url,
                content=f"full content for {url}",
                data={
                    "content_source": "trafilatura",
                    "content_format": "markdown",
                    "word_count": 4,
                    "status_code": 200,
                    "final_url": url + "/final",
                    "link_candidates": [{"url": url + "/next"}],
                },
            )

        with patch.object(
            search._url_fetch_cache, "get", new_callable=AsyncMock
        ) as mock_fetch:
            mock_fetch.side_effect = fake_get
            docs = await search._enrich_search_docs(
                [short_doc, empty_doc, truncated_doc, sufficient_doc],
                request_id="req",
            )

        self.assertEqual(
            [
                "https://example.com/short",
                "https://example.com/empty",
                "https://example.com/truncated",
            ],
            [call.args[0] for call in mock_fetch.await_args_list],
        )
        self.assertEqual("full content for https://example.com/short", docs[0].content)
        self.assertEqual("full content for https://example.com/empty", docs[1].content)
        self.assertEqual(
            "full content for https://example.com/truncated", docs[2].content
        )
        self.assertEqual("y" * 1500, docs[3].content)
        self.assertEqual("trafilatura", docs[0].data["content_source"])
        self.assertEqual("markdown", docs[0].data["content_format"])
        self.assertEqual(
            "https://example.com/short/final", docs[0].data["final_url"]
        )
        self.assertEqual(
            [{"url": "https://example.com/short/next"}],
            docs[0].data["link_candidates"],
        )

    async def test_should_keep_provider_content_when_web_fetch_fails(self):
        search = DeepSearch(engines=["ddg"])
        doc = Doc(
            doc_type="web_page",
            title="A",
            link="https://example.com/a",
            content="snippet",
            data={"content_source": "provider"},
        )

        with patch.object(
            search._url_fetch_cache,
            "get",
            new_callable=AsyncMock,
            side_effect=RuntimeError("fetch failed"),
        ):
            docs = await search._enrich_search_docs([doc], request_id="req")

        self.assertEqual("snippet", docs[0].content)
        self.assertEqual("provider", docs[0].data["content_source"])
        self.assertEqual("fetch failed", docs[0].data["fetch_error"])

    async def test_should_web_fetch_every_insufficient_url_without_top_n_cap(self):
        search = DeepSearch(engines=["ddg"])
        docs = [
            Doc(
                doc_type="web_page",
                title=f"Page {index}",
                link=f"https://example.com/{index}",
                content="short",
                data={"content_source": "provider"},
            )
            for index in range(9)
        ]

        async def fake_get(url, **kwargs):
            return Doc(
                doc_type="web_page",
                title=url,
                link=url,
                content=f"full content for {url}",
            )

        with patch.object(
            search._url_fetch_cache, "get", new_callable=AsyncMock
        ) as mock_fetch:
            mock_fetch.side_effect = fake_get
            enriched = await search._enrich_search_docs(docs, request_id="req")

        self.assertEqual(9, mock_fetch.await_count)
        self.assertEqual(
            {f"https://example.com/{index}" for index in range(9)},
            {call.args[0] for call in mock_fetch.await_args_list},
        )
        self.assertTrue(
            all(doc.content.startswith("full content for ") for doc in enriched)
        )


if __name__ == "__main__":
    unittest.main()
