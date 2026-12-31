# -*- coding: utf-8 -*-
import unittest
from unittest.mock import AsyncMock, patch

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.tool import router as tool_router
from cute_tool.model.document import Doc
from cute_tool.model.research import ResearchAction, ResearchState
from cute_tool.tool.deepsearch import ChapterState, DeepSearch
from cute_tool.tool.search_component.core.router import (
    SearchAttempt,
    SearchResult,
    SearchRouter,
)
from cute_tool.tool.search_component.providers.brave import BraveSearchProvider
from cute_tool.tool.search_component.providers.firecrawl import (
    FirecrawlSearchProvider,
)
from cute_tool.tool.search_component.providers.tavily import TavilySearchProvider
from cute_tool.tool.search_component.reviewer import review_research
from cute_tool.tool.search_component.source_ledger import SourceLedger
from cute_tool.tool.search_component.time_filter import (
    build_image_result,
    build_time_filter,
    capability,
    date_scope_match,
    relative_window,
    resolve_search_scope,
    time_filter_mode,
)


class _FakeResponse:
    def __init__(self, text: str, status_code: int = 200):
        self.text = text
        self.status_code = status_code


class _SequenceClient:
    def __init__(self, responses):
        self.responses = list(responses)
        self.calls = []

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        return False

    async def request(
        self, method, url, headers=None, json=None, params=None
    ):
        self.calls.append(
            {
                "method": method,
                "url": url,
                "headers": headers or {},
                "json": dict(json) if isinstance(json, dict) else json,
                "params": dict(params) if isinstance(params, dict) else (params or {}),
            }
        )
        return self.responses.pop(0)


def _patch_http(responses):
    client = _SequenceClient(responses)
    return (
        patch(
            "cute_tool.tool.search_component.providers.common.httpx.AsyncClient",
            lambda **kwargs: client,
        ),
        client,
    )


def test_relative_window_matches_day_week_month_year_only():
    assert relative_window("2026-12-20", "2026-12-20") == "day"
    assert relative_window("2026-12-14", "2026-12-20") == "week"
    assert relative_window("2026-11-01", "2026-11-30") == "month"
    assert relative_window("2026-01-01", "2026-12-31") == "year"
    assert relative_window("2026-12-01", "2026-12-10") is None
    assert relative_window("2026-12-01", None) is None


def test_capability_matrix_and_engine_aliases():
    assert time_filter_mode("tavily", "2026-12-14", "2026-12-20") == "provider"
    assert time_filter_mode("ddg", "2026-12-14", "2026-12-20") == "provider"
    assert time_filter_mode("ddg", "2026-12-01", "2026-12-20") == "query"
    assert time_filter_mode("exa-mcp", "2026-12-14", "2026-12-20") == "query"
    assert capability("search_pro_jina")["supports_query_hint"] is True
    assert capability("bing-search")["provider"] == "bing"
    assert capability("serper")["provider"] == "serp"
    assert time_filter_mode("unknown-provider", "2026-12-14", "2026-12-20") == "unsupported"

    assert build_image_result("tavily", True)["applied"] is True
    assert build_image_result("brave", True)["applied"] is False
    assert build_image_result("tavily", False)["mode"] == "disabled"
    assert build_time_filter("ddg", "2026-12-01", "2026-12-20")["mode"] == "query"


def test_source_record_preserves_metadata_and_document_projection():
    ledger = SourceLedger()
    doc = Doc(
        doc_type="web_page",
        title="官方公告",
        link="https://example.com/news?utm_source=x",
        content="正文内容",
        data={
            "publishedDate": "2026-12-18",
            "author": "官方编辑",
            "faviconUrl": "https://example.com/favicon.ico",
            "images": ["https://example.com/a.png"],
            "timeFilter": {"applied": True, "mode": "provider"},
            "dateScope": {"startDate": "2026-12-14", "endDate": "2026-12-20"},
            "dateScopeMatch": "inside",
        },
    )
    records = ledger.add_documents([doc], round_no=1, default_query="测试")

    assert records[0].url == "https://example.com/news"
    assert records[0].published_date == "2026-12-18"
    assert records[0].author == "官方编辑"
    assert records[0].favicon_url == "https://example.com/favicon.ico"
    assert records[0].time_filter == {"applied": True, "mode": "provider"}
    assert ledger.source_index()[0]["publishedDate"] == "2026-12-18"
    assert "2026-12-18" in ledger.build_evidence_context(records)

    html = doc.to_html()
    assert "发布时间:2026-12-18" in html
    payload = doc.to_dict()
    assert payload["publishedDate"] == "2026-12-18"
    assert payload["author"] == "官方编辑"
    assert payload["faviconUrl"] == "https://example.com/favicon.ico"


def test_date_scope_resolution_and_match():
    scope = {"startDate": "2026-01-01", "endDate": "2026-12-31"}
    action = ResearchAction(type="search", tool="web_search", query="q")
    assert resolve_search_scope(action, scope) == scope
    explicit = ResearchAction(
        type="search",
        tool="web_search",
        query="q",
        start_date="2026-03-01",
        end_date="2026-03-31",
    )
    assert resolve_search_scope(explicit, scope) == {
        "startDate": "2026-03-01",
        "endDate": "2026-03-31",
    }
    assert date_scope_match(scope, "2026-06-01") == "inside"
    assert date_scope_match(scope, "2025-06-01") == "outside"
    assert date_scope_match(scope, "unknown") == "unknown"
    assert date_scope_match(None, "2026-06-01") is None


class ProviderRequestTest(unittest.IsolatedAsyncioTestCase):
    async def test_tavily_sends_exact_dates_images_and_parses_metadata(self):
        response = _FakeResponse(
            '{"results":[{"title":"T","url":"https://t.example",'
            '"content":"body","published_date":"2026-12-18",'
            '"author":"Alice","favicon":"https://t.example/favicon.ico",'
            '"images":["https://t.example/a.png"]}],'
            '"images":["https://t.example/shared.png"]}'
        )
        patcher, client = _patch_http([response])
        with patcher:
            docs = await TavilySearchProvider(api_key="tvly-test").search(
                "AI",
                start_date="2026-12-14",
                end_date="2026-12-20",
                include_images=True,
            )

        body = client.calls[0]["json"]
        self.assertEqual("2026-12-14", body["start_date"])
        self.assertEqual("2026-12-20", body["end_date"])
        self.assertTrue(body["include_images"])
        data = docs[0].data
        self.assertEqual("2026-12-18", data["publishedDate"])
        self.assertEqual("Alice", data["author"])
        self.assertEqual("https://t.example/favicon.ico", data["faviconUrl"])
        self.assertEqual(["https://t.example/a.png"], data["images"])
        self.assertEqual("provider", data["timeFilter"]["mode"])
        self.assertTrue(data["imageResult"]["applied"])

    async def test_brave_single_date_falls_back_to_query_mode(self):
        response = _FakeResponse(
            '{"web":{"results":[{"title":"B","url":"https://b.example",'
            '"description":"body","page_age":"2026-12-18T08:00:00Z",'
            '"meta_url":{"favicon":"https://b.example/favicon.ico"}}]}}'
        )
        patcher, client = _patch_http([response])
        with patcher:
            docs = await BraveSearchProvider(api_key="brave-test").search(
                "AI", start_date="2026-12-14"
            )

        params = client.calls[0]["params"]
        self.assertNotIn("freshness", params)
        self.assertIn("published on or after 2026-12-14", params["q"])
        data = docs[0].data
        self.assertEqual("2026-12-18", data["publishedDate"])
        self.assertEqual("query", data["timeFilter"]["mode"])
        self.assertTrue(data["timeFilter"]["applied"])
        self.assertEqual("https://b.example/favicon.ico", data["faviconUrl"])

    async def test_firecrawl_degrades_image_sources_but_keeps_dates(self):
        rejected = _FakeResponse('{"error":"sources unsupported"}', 400)
        ok = _FakeResponse(
            '{"success":true,"data":{"web":[{"title":"F",'
            '"url":"https://f.example","description":"body",'
            '"metadata":{"publishedDate":"2026-12-18","author":"Bob",'
            '"favicon":"https://f.example/favicon.ico"}}]}}'
        )
        patcher, client = _patch_http([rejected, ok])
        with patcher:
            docs = await FirecrawlSearchProvider(api_key="fc-test").search(
                "AI",
                start_date="2026-12-14",
                end_date="2026-12-20",
                include_images=True,
            )

        self.assertIn("sources", client.calls[0]["json"])
        self.assertNotIn("sources", client.calls[1]["json"])
        self.assertIn("cd_min:12/14/2026", client.calls[0]["json"]["tbs"])
        data = docs[0].data
        self.assertEqual("2026-12-18", data["publishedDate"])
        self.assertEqual("Bob", data["author"])
        self.assertEqual("provider", data["timeFilter"]["mode"])
        self.assertTrue(data["imageResult"]["requested"])
        self.assertFalse(data["imageResult"]["applied"])


class _RouterProvider:
    def __init__(self, name: str, docs):
        self._engine = name
        self._docs = docs
        self.calls = []

    async def search(self, query, **kwargs):
        self.calls.append(kwargs)
        return list(self._docs)


class _RouterRegistry:
    def __init__(self, providers):
        self._providers = providers

    def create(self, name):
        return self._providers[name]


class RouterDateFallbackTest(unittest.IsolatedAsyncioTestCase):
    async def test_fallback_prefers_exact_date_provider_before_query_provider(self):
        query_doc = Doc(
            doc_type="web_page",
            title="query",
            link="https://q.example/a",
            content="AI query body",
            data={
                "timeFilter": build_time_filter(
                    "ddg", "2026-12-01", "2026-12-20"
                )
            },
        )
        exact_doc = Doc(
            doc_type="web_page",
            title="exact",
            link="https://e.example/a",
            content="AI exact body",
            data={
                "timeFilter": build_time_filter(
                    "tavily", "2026-12-01", "2026-12-20"
                )
            },
        )
        query_provider = _RouterProvider("ddg", [query_doc])
        exact_provider = _RouterProvider("tavily", [exact_doc])
        router = SearchRouter(
            registry=_RouterRegistry(
                {"ddg": query_provider, "tavily": exact_provider}
            ),
            timeout_seconds=1,
        )

        result = await router.fallback(
            "AI",
            ["ddg", "tavily"],
            start_date="2026-12-01",
            end_date="2026-12-20",
        )

        self.assertEqual("tavily", result.provider)
        self.assertEqual([], query_provider.calls)
        self.assertEqual(
            "provider", result.time_filter["mode"]
        )

    async def test_fallback_reports_query_mode_when_exact_provider_fails(self):
        query_doc = Doc(
            doc_type="web_page",
            title="query",
            link="https://q.example/a",
            content="AI query body",
            data={
                "timeFilter": build_time_filter(
                    "ddg", "2026-12-01", "2026-12-20"
                )
            },
        )
        query_provider = _RouterProvider("ddg", [query_doc])

        class FailingProvider:
            _engine = "tavily"

            async def search(self, query, **kwargs):
                raise RuntimeError("no key")

        router = SearchRouter(
            registry=_RouterRegistry(
                {"ddg": query_provider, "tavily": FailingProvider()}
            ),
            timeout_seconds=1,
        )
        result = await router.fallback(
            "AI",
            ["ddg", "tavily"],
            start_date="2026-12-01",
            end_date="2026-12-20",
        )

        self.assertEqual("ddg", result.provider)
        self.assertEqual("query", result.time_filter["mode"])


class DeepSearchDateScopeTest(unittest.IsolatedAsyncioTestCase):
    async def test_execute_actions_inherit_chapter_scope_and_keep_explicit_dates(self):
        search = DeepSearch(engines=["auto"])
        chapter = ChapterState(
            chapter_id="C1",
            title="研究",
            content="研究",
            order=1,
            date_scope={"startDate": "2024-01-01", "endDate": "2024-12-31"},
        )
        captured = []

        async def fake_search(**kwargs):
            captured.append(kwargs)
            return [
                Doc(
                    doc_type="web_page",
                    title=kwargs["query"],
                    link=f"https://example.com/{kwargs['query']}",
                    content="x" * 1500,
                    data={
                        "publishedDate": "2024-06-01",
                        "author": "Alice",
                        "faviconUrl": "https://example.com/favicon.ico",
                        "timeFilter": {"applied": True, "mode": "provider"},
                    },
                )
            ]

        search._search_single_query = fake_search

        async def fake_url_get(url, **kwargs):
            return Doc(
                doc_type="web_page",
                title="seed",
                link=url,
                content="seed content",
                data={
                    "publishedDate": "2024-04-01",
                    "origin": "seed",
                },
            )

        search._url_fetch_cache.get = fake_url_get
        docs = await search._execute_research_actions(
            chapter=chapter,
            actions=[
                ResearchAction(type="search", tool="web_search", query="inherit"),
                ResearchAction(
                    type="search",
                    tool="web_search",
                    query="explicit",
                    start_date="2024-03-01",
                    end_date="2024-03-31",
                ),
                ResearchAction(
                    type="fetch_url",
                    tool="web_fetch",
                    url="https://example.com/seed",
                ),
            ],
            request_id="req",
            allowed_urls={"https://example.com/seed"},
            initial=True,
        )

        by_query = {call["query"]: call for call in captured}
        self.assertEqual("2024-01-01", by_query["inherit"]["start_date"])
        self.assertEqual("2024-12-31", by_query["inherit"]["end_date"])
        self.assertEqual("2024-03-01", by_query["explicit"]["start_date"])
        self.assertEqual("2024-03-31", by_query["explicit"]["end_date"])
        self.assertTrue(all(doc.data["dateScopeMatch"] == "inside" for doc in docs))
        self.assertTrue(all(
            doc.data["timeFilter"]
            for doc in docs
            if doc.data.get("origin") == "search"
        ))

    async def test_merge_fetched_content_only_fills_missing_metadata(self):
        search_doc = Doc(
            doc_type="web_page",
            title="搜索标题",
            link="https://example.com/a",
            content="snippet",
            data={
                "publishedDate": "unknown",
                "author": "unknown",
                "faviconUrl": None,
                "timeFilter": {"applied": True, "mode": "query"},
                "dateScope": {"startDate": "2024-01-01", "endDate": "2024-12-31"},
            },
        )
        fetched_doc = Doc(
            doc_type="web_page",
            title="抓取标题",
            link="https://example.com/a",
            content="完整正文",
            data={
                "publishedDate": "2024-06-01",
                "author": "Bob",
                "faviconUrl": "https://example.com/favicon.ico",
                "timeFilter": {"applied": True, "mode": "provider"},
                "content_source": "trafilatura",
            },
        )

        merged = DeepSearch._merge_fetched_content(search_doc, fetched_doc)

        self.assertEqual("完整正文", merged.content)
        self.assertEqual("2024-06-01", merged.data["publishedDate"])
        self.assertEqual("Bob", merged.data["author"])
        self.assertEqual(
            "https://example.com/favicon.ico", merged.data["faviconUrl"]
        )
        self.assertEqual("query", merged.data["timeFilter"]["mode"])
        self.assertEqual("inside", merged.data["dateScopeMatch"])

    async def test_light_reflection_inherits_chapter_date_scope(self):
        search = DeepSearch(engines=["auto"])
        captured = []

        async def fake_search_single(**kwargs):
            captured.append(kwargs)
            return [
                Doc(
                    doc_type="web_page",
                    title="结果",
                    link=f"https://example.com/{kwargs['query']}",
                    content="x" * 1500,
                    data={
                        "publishedDate": "2024-06-01",
                        "timeFilter": {"applied": True, "mode": "provider"},
                    },
                )
            ]

        search._search_single_query = fake_search_single
        docs, _ = await search._search_actions_and_dedup(
            search_actions=[
                ResearchAction(
                    type="search",
                    tool="web_search",
                    query="补搜",
                    start_date="2024-01-01",
                    end_date="2024-12-31",
                )
            ],
            request_id="req",
        )
        self.assertEqual("2024-01-01", captured[0]["start_date"])
        self.assertEqual("2024-12-31", captured[0]["end_date"])
        self.assertEqual("inside", docs[0].data["dateScopeMatch"])


@pytest.mark.asyncio
async def test_reviewer_inherits_scope_and_drops_out_of_scope_dates(monkeypatch):
    async def fake_ask_llm(**kwargs):
        yield (
            '{"base_version":0,"sufficient":false,"gaps":['
            '{"gap_id":"G1","description":"缺口","priority":"normal"}],'
            '"actions":['
            '{"type":"search","tool":"web_search","query":"继承查询",'
            '"start_date":null,"end_date":null},'
            '{"type":"search","tool":"web_search","query":"越界查询",'
            '"start_date":"2023-01-01","end_date":"2023-12-31"},'
            '{"type":"search","tool":"web_search","query":"范围内查询",'
            '"start_date":"2024-03-01","end_date":"2024-03-31"}'
            '],"reason":"补充"}'
        )

    monkeypatch.setattr(
        "cute_tool.tool.search_component.reviewer.ask_llm", fake_ask_llm
    )
    state = ResearchState(
        summary="当前总结",
        date_scope={"startDate": "2024-01-01", "endDate": "2024-12-31"},
    )
    result = await review_research(
        query="问题",
        chapter_title="章节",
        chapter_content="任务",
        state=state,
        source_ledger=SourceLedger(),
    )
    actions = {action.query: action for action in result.actions}
    assert set(actions) == {"继承查询", "范围内查询"}
    assert actions["继承查询"].start_date == "2024-01-01"
    assert actions["继承查询"].end_date == "2024-12-31"
    assert actions["范围内查询"].start_date == "2024-03-01"
    assert actions["范围内查询"].end_date == "2024-03-31"


@pytest.mark.asyncio
async def test_outline_prompt_injects_date_timezone_and_date_fields(monkeypatch):
    from cute_tool.tool.search_component import query_process

    captured = []

    async def fake_ask_llm(**kwargs):
        captured.append(kwargs)
        yield '[{"title":"章节","content":"任务","search_queries":["查询"]}]'

    monkeypatch.setattr(query_process, "ask_llm", fake_ask_llm)
    await query_process.query_decompose("最近一周的新闻")
    prompt = captured[0]["messages"][0]["content"]
    assert "当前时区" in prompt
    assert "start_date" in prompt
    assert "end_date" in prompt
    assert "fetch_url 动作不允许填写日期" in prompt


@pytest.mark.asyncio
async def test_reasoning_prompt_injects_date_scope(monkeypatch):
    from cute_tool.tool.search_component import reasoning

    captured = []

    async def fake_ask_llm(**kwargs):
        captured.append(kwargs)
        yield '{"is_answer":1,"rewrite_query":"","reason":"ok"}'

    monkeypatch.setattr(reasoning, "ask_llm", fake_ask_llm)
    await reasoning.search_reasoning(
        request_id="req",
        query="问题",
        content="摘要",
        history_query_list=["查询"],
        date_scope={"startDate": "2024-01-01", "endDate": "2024-12-31"},
    )
    prompt = captured[0]["messages"]
    assert "章节日期范围" in prompt
    assert "2024-01-01" in prompt
    assert "2024-12-31" in prompt


def test_web_search_api_returns_top_level_time_and_image_state():
    app = FastAPI()
    app.include_router(tool_router)
    client = TestClient(app)
    result = SearchResult(
        docs=[
            Doc(
                doc_type="web_page",
                title="T",
                link="https://t.example",
                content="x" * 600,
                data={
                    "publishedDate": "2026-12-18",
                    "author": "Alice",
                    "faviconUrl": "https://t.example/favicon.ico",
                    "images": ["https://t.example/a.png"],
                    "timeFilter": {"applied": True, "mode": "provider"},
                    "imageResult": {"requested": True, "applied": True, "mode": "provider"},
                },
            )
        ],
        provider="tavily",
        attempts=[
            SearchAttempt(provider="tavily", status="ok", hits=1, duration_ms=5)
        ],
        time_filter={"applied": True, "mode": "provider"},
        image_result={"requested": True, "applied": True, "mode": "provider"},
    )

    class Registry:
        def resolve_mode(self, mode):
            return ["tavily"]

    with patch(
        "cute_tool.tool.search_component.core.registry.get_default_registry",
        return_value=Registry(),
    ), patch.object(
        SearchRouter, "fallback", new=AsyncMock(return_value=result)
    ):
        resp = client.post(
            "/web_search",
            json={
                "requestId": "r1",
                "query": "AI",
                "startDate": "2026-12-14",
                "endDate": "2026-12-20",
                "includeImages": True,
            },
        )

    assert resp.status_code == 200
    body = resp.json()
    assert body["timeFilter"]["mode"] == "provider"
    assert body["imageResult"]["applied"] is True
    hit = body["data"][0]
    assert len(hit["snippet"]) == 500
    assert hit["publishedDate"] == "2026-12-18"
    assert hit["author"] == "Alice"
    assert hit["images"] == ["https://t.example/a.png"]
