# -*- coding: utf-8 -*-
import os
import asyncio
import unittest
from unittest.mock import AsyncMock, patch

from cute_tool.model.document import Doc
from cute_tool.tool.deepsearch import DeepSearch
from cute_tool.tool.search_component.core.router import (
    SearchAttempt,
    SearchResult,
    SearchRouter,
)
from cute_tool.tool.search_component.search_engine import DDGSearch, SearchBase


class DeepSearchEngineSelectionTest(unittest.IsolatedAsyncioTestCase):
    def test_should_default_to_auto_when_env_is_empty(self):
        with patch.dict(os.environ, {"USE_SEARCH_ENGINE": ""}, clear=False):
            search = DeepSearch()
        self.assertEqual(["auto"], search.engines)

    def test_should_respect_explicit_search_engines_argument(self):
        search = DeepSearch(engines=["ddg"])
        self.assertEqual(["ddg"], search.engines)

    def test_should_disable_jina_reader_for_deepsearch_by_default(self):
        search = DeepSearch(engines=["ddg"])
        self.assertFalse(search._search_single_query.keywords["use_jina_reader"])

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
            search._search_queries_and_dedup(["query"], request_id="req-1")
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

        with patch.object(
            DDGSearch, "search", new_callable=AsyncMock
        ) as mock_search, patch.object(
            SearchBase, "parser", new_callable=AsyncMock
        ) as mock_parser:
            mock_search.return_value = [
                Doc(
                    doc_type="web_page",
                    title="A",
                    link="https://example.com/a",
                    content="body",
                )
            ]
            mock_parser.side_effect = lambda docs=None, **kwargs: docs
            docs, groups = await search._search_queries_and_dedup(
                ["query"], request_id="req-1"
            )

        self.assertEqual(1, len(docs))
        self.assertEqual("https://example.com/a", docs[0].link)
        self.assertEqual("query", docs[0].data["search_query"])
        self.assertEqual(1, len(groups))
        self.assertEqual("req-1", mock_search.await_args.kwargs["request_id"])

    async def test_auto_mode_should_use_ordered_fallback(self):
        search = DeepSearch(engines=["auto"])
        result = SearchResult(
            docs=[
                Doc(
                    doc_type="web_page",
                    title="A",
                    link="https://example.com/a",
                    content="body",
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
        self.assertTrue(fallback.await_args.kwargs["parse_content"])
        self.assertFalse(fallback.await_args.kwargs["use_jina_reader"])


if __name__ == "__main__":
    unittest.main()
