# -*- coding: utf-8 -*-
import os
import unittest
from unittest.mock import AsyncMock, Mock, patch

from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.router import SearchRouter
from cute_tool.tool.search_component.core.base import SearchProviderError
from cute_tool.tool.search_component.search_engine import (
    DDGSearch,
    ExaSearch,
    MixSearch,
)


class SearchEngineIntegrationTest(unittest.IsolatedAsyncioTestCase):
    @patch("cute_tool.tool.search_component.search_engine.DDGS")
    async def test_should_normalize_ddg_results_into_docs(self, mock_ddgs):
        mock_client = Mock()
        mock_client.text.return_value = [
            {
                "title": "Result A",
                "href": "https://example.com/a",
                "body": "snippet a",
            }
        ]
        mock_ddgs.return_value = mock_client

        with patch.dict(
            os.environ,
            {"PROXY": "http://127.0.0.1:7890"},
            clear=False,
        ):
            docs = await DDGSearch().search(
                "deepsearch 替换搜索引擎", request_id="req-1"
            )

        self.assertEqual(1, len(docs))
        self.assertEqual("Result A", docs[0].title)
        self.assertEqual("https://example.com/a", docs[0].link)
        self.assertEqual("snippet a", docs[0].content)
        self.assertEqual("ddg", docs[0].data["search_engine"])
        self.assertEqual(
            "http://127.0.0.1:7890",
            mock_ddgs.call_args.kwargs["proxy"],
        )

    async def test_exa_402_should_raise_quota_error_for_circuit_breaker(self):
        class FakeResponse:
            status = 402

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return False

        class FakeSession:
            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                return False

            def post(self, *args, **kwargs):
                return FakeResponse()

        with patch(
            "cute_tool.tool.search_component.search_engine.aiohttp.ClientSession",
            return_value=FakeSession(),
        ):
            with self.assertRaises(SearchProviderError) as raised:
                await ExaSearch().search("厦门天气", request_id="req-exa")

        self.assertEqual("quota", raised.exception.kind)
        self.assertEqual("exa", raised.exception.provider)

    @patch.object(DDGSearch, "search", new_callable=AsyncMock)
    async def test_search_and_dedup_should_drop_empty_and_duplicate_content(
        self, mock_search
    ):
        docs = [
            Doc(
                doc_type="web_page",
                title="A",
                link="https://example.com/a",
                content="AI Agent same",
            ),
            Doc(
                doc_type="web_page",
                title="B",
                link="https://example.com/b",
                content="AI Agent same",
            ),
            Doc(
                doc_type="web_page", title="AI Agent C", link="https://example.com/c", content=""
            ),
        ]
        mock_search.return_value = docs

        deduped = await DDGSearch().search_and_dedup("AI Agent", request_id="req-2")

        self.assertEqual(1, len(deduped))
        self.assertEqual("https://example.com/a", deduped[0].link)

    @patch.object(DDGSearch, "search", new_callable=AsyncMock)
    async def test_search_and_dedup_should_degrade_to_empty_on_provider_error(
        self, mock_search
    ):
        mock_search.side_effect = RuntimeError("boom")

        deduped = await DDGSearch().search_and_dedup(
            "AI Agent", request_id="req-3"
        )

        self.assertEqual([], deduped)

    @patch.object(DDGSearch, "search", new_callable=AsyncMock)
    async def test_mix_search_should_delegate_to_ddg_when_enabled(self, mock_ddg):
        mock_ddg.return_value = [
            Doc(
                doc_type="web_page",
                title="A",
                link="https://example.com/a",
                content="AI Agent body",
            )
        ]

        docs = await MixSearch().search(
            query="AI Agent",
            use_ddg=True,
            use_bing=False,
            use_jina=False,
            use_sogou=False,
            use_serp=False,
            use_exa=False,
        )

        self.assertEqual(1, len(docs))
        self.assertEqual("https://example.com/a", docs[0].link)
        self.assertEqual("AI Agent", mock_ddg.await_args.kwargs["query"])

    @patch.object(SearchRouter, "fanout", new_callable=AsyncMock)
    async def test_mix_search_should_forward_providers_to_router(self, mock_fanout):
        mock_fanout.return_value = [
            Doc(
                doc_type="web_page",
                title="A",
                link="https://example.com/a",
                content="AI Agent body",
            )
        ]

        await MixSearch().search_and_dedup(
            query="AI Agent",
            use_ddg=True,
            use_bing=False,
            use_jina=False,
            use_sogou=False,
            use_serp=False,
            use_exa=False,
        )

        self.assertEqual(["ddg"], mock_fanout.await_args.kwargs["providers"])
        self.assertNotIn("parse_content", mock_fanout.await_args.kwargs)
        self.assertNotIn("use_jina_reader", mock_fanout.await_args.kwargs)


if __name__ == "__main__":
    unittest.main()
