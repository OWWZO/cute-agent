# -*- coding: utf-8 -*-
import json
import os
import unittest
from unittest.mock import patch

from cute_tool.tool.search_component.providers.anysearch import (
    AnySearchSearchProvider,
)
from cute_tool.tool.search_component.providers.brave import BraveSearchProvider
from cute_tool.tool.search_component.providers.common import join_url
from cute_tool.tool.search_component.providers.diffbot import (
    DiffbotSearchProvider,
)
from cute_tool.tool.search_component.providers.firecrawl import (
    FirecrawlSearchProvider,
)
from cute_tool.tool.search_component.providers.gpt import GptSearchProvider
from cute_tool.tool.search_component.providers.grok import GrokSearchProvider
from cute_tool.tool.search_component.providers.langsearch import (
    LangSearchSearchProvider,
)
from cute_tool.tool.search_component.providers.mcp import (
    KeylessMcpSearchProvider,
)
from cute_tool.tool.search_component.providers.tavily import (
    TavilySearchProvider,
)


class FakeResponse:
    def __init__(self, text: str, status_code: int = 200):
        self.text = text
        self.status_code = status_code


class FakeClient:
    def __init__(self, response: FakeResponse):
        self.response = response
        self.calls = []

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        return False

    async def request(
        self,
        method,
        url,
        headers=None,
        json=None,
        params=None,
    ):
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


def _fake_http(response: FakeResponse):
    client = FakeClient(response)
    return (
        patch(
            "cute_tool.tool.search_component.providers.common.httpx.AsyncClient",
            lambda **kwargs: client,
        ),
        client,
    )


class RestProviderTest(unittest.IsolatedAsyncioTestCase):
    async def test_tavily_key_should_send_bearer_and_parse_results(self):
        response = FakeResponse(
            '{"results":[{"title":"T","url":"https://t.example","content":"body"}]}'
        )
        patcher, client = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"TAVILY_API_KEY": "tvly-test"},
            clear=False,
        ):
            docs = await TavilySearchProvider().search(
                "AI",
                limit=3,
                allowed_domains=["example.com"],
            )

        self.assertEqual(1, len(docs))
        self.assertEqual("body", docs[0].content)
        self.assertEqual(
            "Bearer tvly-test",
            client.calls[0]["headers"]["Authorization"],
        )
        self.assertEqual("AI", client.calls[0]["json"]["query"])
        self.assertEqual(
            ["example.com"],
            client.calls[0]["json"]["include_domains"],
        )
        self.assertEqual(3, client.calls[0]["json"]["max_results"])

    async def test_tavily_keyless_should_send_access_mode_header(self):
        response = FakeResponse('{"results":[]}')
        patcher, client = _fake_http(response)
        with patcher:
            await TavilySearchProvider(api_key="", name="tavily-keyless").search(
                "AI"
            )

        self.assertEqual(
            "keyless",
            client.calls[0]["headers"]["X-Tavily-Access-Mode"],
        )
        self.assertNotIn("Authorization", client.calls[0]["headers"])

    async def test_tavily_chinese_query_should_boost_china_and_keep_score(self):
        response = FakeResponse(
            '{"results":[{"title":"厦门天气","url":"https://t.example/x",'
            '"content":"厦门明天多云","score":0.91}]}'
        )
        patcher, client = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"TAVILY_API_KEY": "tvly-test"},
            clear=False,
        ):
            docs = await TavilySearchProvider().search("厦门明天天气怎么样")

        body = client.calls[0]["json"]
        self.assertEqual("china", body["country"])
        self.assertEqual("zh", body["language"])
        self.assertEqual("general", body["topic"])
        self.assertEqual(0.91, docs[0].data["score"])

    async def test_tavily_english_query_should_not_force_china(self):
        response = FakeResponse('{"results":[]}')
        patcher, client = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"TAVILY_API_KEY": "tvly-test"},
            clear=False,
        ):
            await TavilySearchProvider().search("OpenAI latest model")

        body = client.calls[0]["json"]
        self.assertNotIn("country", body)
        self.assertNotIn("language", body)

    async def test_firecrawl_should_parse_v2_web_results(self):
        response = FakeResponse(
            '{"data":{"web":[{"title":"F","url":"https://f.example",'
            '"description":"v2 body"}]}}'
        )
        patcher, _ = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"FIRECRAWL_API_KEY": "fc-test"},
            clear=False,
        ):
            docs = await FirecrawlSearchProvider().search("AI")

        self.assertEqual(1, len(docs))
        self.assertEqual("https://f.example", docs[0].link)
        self.assertEqual("v2 body", docs[0].content)

    async def test_firecrawl_should_parse_legacy_data_array(self):
        response = FakeResponse(
            '{"data":[{"title":"F","url":"https://f.example",'
            '"snippet":"legacy body"}]}'
        )
        patcher, _ = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"FIRECRAWL_API_KEY": "fc-test"},
            clear=False,
        ):
            docs = await FirecrawlSearchProvider().search("AI")

        self.assertEqual("legacy body", docs[0].content)

    async def test_firecrawl_should_mark_truncated_provider_content(self):
        response = FakeResponse(
            json.dumps(
                {
                    "data": {
                        "web": [
                            {
                                "title": "F",
                                "url": "https://f.example",
                                "description": "x" * 600,
                            }
                        ]
                    }
                }
            )
        )
        patcher, _ = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"FIRECRAWL_API_KEY": "fc-test"},
            clear=False,
        ):
            docs = await FirecrawlSearchProvider().search("AI")

        self.assertEqual(500, len(docs[0].content))
        self.assertTrue(docs[0].data["content_truncated"])

    async def test_anysearch_should_parse_data_results(self):
        response = FakeResponse(
            '{"data":{"results":[{"title":"A","url":"https://a.example",'
            '"snippet":"any body"}]}}'
        )
        patcher, client = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"ANYSEARCH_API_KEY": "as-test"},
            clear=False,
        ):
            docs = await AnySearchSearchProvider().search("AI")

        self.assertEqual("any body", docs[0].content)
        self.assertEqual(
            "Bearer as-test",
            client.calls[0]["headers"]["Authorization"],
        )

    async def test_langsearch_should_parse_webpages_value(self):
        response = FakeResponse(
            '{"data":{"webPages":{"value":[{"name":"L",'
            '"url":"https://l.example","snippet":"lang body"}]}}}'
        )
        patcher, _ = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"LANGSEARCH_API_KEY": "lang-test"},
            clear=False,
        ):
            docs = await LangSearchSearchProvider().search("AI")

        self.assertEqual("lang body", docs[0].content)

    async def test_diffbot_should_parse_search_results(self):
        response = FakeResponse(
            '{"search_results":[{"title":"D","pageUrl":"https://d.example",'
            '"content":"diff body"}]}'
        )
        patcher, client = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"DIFFBOT_API_KEY": "diff-test"},
            clear=False,
        ):
            docs = await DiffbotSearchProvider().search("AI", limit=4)

        self.assertEqual("diff body", docs[0].content)
        self.assertEqual(4, client.calls[0]["params"]["size"])
        self.assertEqual(
            "Bearer diff-test",
            client.calls[0]["headers"]["Authorization"],
        )

    async def test_brave_should_parse_web_results(self):
        response = FakeResponse(
            '{"web":{"results":[{"title":"B","url":"https://b.example",'
            '"description":"brave body"}]}}'
        )
        patcher, client = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"BRAVE_SEARCH_API_KEY": "brave-test"},
            clear=False,
        ):
            docs = await BraveSearchProvider().search("AI")

        self.assertEqual("brave body", docs[0].content)
        self.assertEqual(
            "brave-test",
            client.calls[0]["headers"]["X-Subscription-Token"],
        )


class ProviderCommonTest(unittest.TestCase):
    def test_join_url_should_not_duplicate_v1(self):
        self.assertEqual(
            "https://x.example/v1/chat/completions",
            join_url("https://x.example/v1", "/v1/chat/completions"),
        )
        self.assertEqual(
            "https://x.example/v1/responses",
            join_url("https://x.example/v1", "/responses"),
        )
        self.assertEqual(
            "https://x.example/v1/chat/completions",
            join_url(
                "https://x.example/v1/chat/completions",
                "/responses",
            ),
        )


class McpProviderTest(unittest.IsolatedAsyncioTestCase):
    async def test_exa_mcp_should_parse_sse_text_blocks(self):
        payload = (
            "event: message\n"
            'data: {"jsonrpc":"2.0","id":1,"result":{"content":['
            '{"type":"text","text":"Title: E\\nURL: https://e.example\\n'
            'Highlights: exa body"}]}}\n'
        )
        patcher, client = _fake_http(FakeResponse(payload))
        with patcher:
            docs = await KeylessMcpSearchProvider(
                "exa-mcp",
                "web_search_exa",
                "https://mcp.exa.ai/mcp",
                "EXA_MCP_URL",
            ).search("AI", limit=1)

        self.assertEqual("exa body", docs[0].content)
        self.assertIn(
            "text/event-stream",
            client.calls[0]["headers"]["Accept"],
        )

    async def test_parallel_mcp_should_parse_json_results(self):
        text = (
            '{"results":[{"title":"P","url":"https://p.example",'
            '"excerpts":["one","two"]}]}'
        )
        payload = (
            '{"jsonrpc":"2.0","id":1,"result":{"content":['
            '{"type":"text","text":'
            + json.dumps(text)
            + "}]}}"
        )
        patcher, _ = _fake_http(FakeResponse(payload))
        with patcher:
            docs = await KeylessMcpSearchProvider(
                "parallel-mcp",
                "web_search",
                "https://search.parallel.ai/mcp",
                "PARALLEL_MCP_URL",
            ).search("AI")

        self.assertEqual("one two", docs[0].content)


class LlmProviderTest(unittest.IsolatedAsyncioTestCase):
    async def test_grok_should_fall_back_to_search_parameters_and_parse_links(self):
        responses = [
            FakeResponse('{"error":{"message":"server tool unsupported"}}'),
            FakeResponse(
                '{"choices":[{"message":{"content":'
                '"See [Example](https://example.com/a)."}}]}'
            ),
        ]
        clients = [FakeClient(item) for item in responses]
        with patch(
            "cute_tool.tool.search_component.providers.common.httpx.AsyncClient",
            side_effect=lambda **kwargs: clients.pop(0),
        ), patch.dict(
            os.environ,
            {
                "GROK_API_KEY": "grok-test",
                "GROK_BASE_URL": "https://grok.example/v1",
            },
            clear=False,
        ):
            docs = await GrokSearchProvider().search("AI")

        self.assertEqual("https://example.com/a", docs[0].link)
        self.assertEqual("Example", docs[0].title)

    async def test_gpt_should_parse_url_citations(self):
        response = FakeResponse(
            '{"output":[{"content":[{"type":"output_text","text":"summary",'
            '"annotations":[{"type":"url_citation","title":"G",'
            '"url":"https://g.example"}]}]}]}'
        )
        patcher, _ = _fake_http(response)
        with patcher, patch.dict(
            os.environ,
            {"GPT_API_KEY": "gpt-test"},
            clear=False,
        ):
            docs = await GptSearchProvider().search("AI")

        self.assertEqual("https://g.example", docs[0].link)
        self.assertEqual("summary", docs[0].content)


if __name__ == "__main__":
    unittest.main()
