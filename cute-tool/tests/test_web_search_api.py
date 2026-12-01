# -*- coding: utf-8 -*-
import unittest
from unittest.mock import AsyncMock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.tool import router
from cute_tool.model.document import Doc
from cute_tool.tool.search_component.core.base import SearchProviderError
from cute_tool.tool.search_component.core.router import (
    SearchAttempt,
    SearchResult,
    SearchRouter,
)


class FakeRegistry:
    def __init__(self, providers=None, error=None):
        self.providers = providers or []
        self.error = error
        self.modes = []

    def resolve_mode(self, mode):
        self.modes.append(mode)
        if self.error is not None:
            raise self.error
        return list(self.providers)


def _client() -> TestClient:
    app = FastAPI()
    app.include_router(router)
    return TestClient(app)


class WebSearchApiTest(unittest.TestCase):
    def test_auto_should_return_data_provider_and_attempts(self):
        registry = FakeRegistry(["tavily", "exa"])
        result = SearchResult(
            docs=[
                Doc(
                    doc_type="web_page",
                    title="T",
                    link="https://t.example",
                    content="x" * 600,
                )
            ],
            provider="tavily",
            attempts=[
                SearchAttempt(
                    provider="tavily",
                    status="ok",
                    hits=1,
                    duration_ms=12,
                )
            ],
        )
        with patch(
            "cute_tool.tool.search_component.core.registry."
            "get_default_registry",
            return_value=registry,
        ), patch.object(
            SearchRouter,
            "fallback",
            new_callable=AsyncMock,
            return_value=result,
        ) as fallback:
            resp = _client().post(
                "/web_search",
                json={"requestId": "r1", "query": "AI"},
            )

        self.assertEqual(200, resp.status_code)
        body = resp.json()
        self.assertEqual("tavily", body["provider"])
        self.assertEqual("r1", body["requestId"])
        self.assertEqual("tavily", body["attempts"][0]["provider"])
        self.assertEqual(500, len(body["data"][0]["snippet"]))
        self.assertEqual(["tavily", "exa"], fallback.await_args.kwargs["providers"])
        self.assertEqual(["auto"], registry.modes)

    def test_explicit_mode_should_forward_single_provider(self):
        registry = FakeRegistry(["ddgs"])
        result = SearchResult(
            docs=[],
            provider="ddgs",
            attempts=[
                SearchAttempt(provider="ddgs", status="empty", duration_ms=3)
            ],
        )
        with patch(
            "cute_tool.tool.search_component.core.registry."
            "get_default_registry",
            return_value=registry,
        ), patch.object(
            SearchRouter,
            "fallback",
            new_callable=AsyncMock,
            return_value=result,
        ) as fallback:
            resp = _client().post(
                "/web_search",
                json={"requestId": "r2", "query": "AI", "mode": "ddgs"},
            )

        self.assertEqual(200, resp.status_code)
        self.assertEqual(["ddgs"], fallback.await_args.kwargs["providers"])
        self.assertEqual("ddgs", registry.modes[0])

    def test_both_domain_filters_should_return_400(self):
        registry = FakeRegistry(["tavily"])
        with patch(
            "cute_tool.tool.search_component.core.registry."
            "get_default_registry",
            return_value=registry,
        ):
            resp = _client().post(
                "/web_search",
                json={
                    "requestId": "r3",
                    "query": "AI",
                    "allowedDomains": ["a.com"],
                    "blockedDomains": ["b.com"],
                },
            )

        self.assertEqual(400, resp.status_code)
        self.assertIn("不能同时指定", resp.json()["message"])

    def test_unknown_mode_should_return_400(self):
        registry = FakeRegistry(error=KeyError("unknown"))
        with patch(
            "cute_tool.tool.search_component.core.registry."
            "get_default_registry",
            return_value=registry,
        ):
            resp = _client().post(
                "/web_search",
                json={"requestId": "r4", "query": "AI", "mode": "nope"},
            )

        self.assertEqual(400, resp.status_code)
        self.assertIn("unknown search mode", resp.json()["message"])

    def test_no_configured_provider_should_return_502(self):
        registry = FakeRegistry([])
        with patch(
            "cute_tool.tool.search_component.core.registry."
            "get_default_registry",
            return_value=registry,
        ):
            resp = _client().post(
                "/web_search",
                json={"requestId": "r5", "query": "AI", "mode": "auto"},
            )

        self.assertEqual(502, resp.status_code)
        self.assertIn("no configured provider", resp.json()["message"])

    def test_all_provider_errors_should_return_502_with_attempts(self):
        registry = FakeRegistry(["tavily"])
        error = SearchProviderError(
            "all search providers failed",
            kind="all_failed",
            attempts=[
                SearchAttempt(
                    provider="tavily",
                    status="error",
                    error="boom",
                    duration_ms=9,
                )
            ],
        )
        with patch(
            "cute_tool.tool.search_component.core.registry."
            "get_default_registry",
            return_value=registry,
        ), patch.object(
            SearchRouter,
            "fallback",
            new_callable=AsyncMock,
            side_effect=error,
        ):
            resp = _client().post(
                "/web_search",
                json={"requestId": "r6", "query": "AI", "mode": "tavily"},
            )

        self.assertEqual(502, resp.status_code)
        body = resp.json()
        self.assertEqual("all search providers failed", body["message"])
        self.assertEqual("error", body["attempts"][0]["status"])


if __name__ == "__main__":
    unittest.main()
