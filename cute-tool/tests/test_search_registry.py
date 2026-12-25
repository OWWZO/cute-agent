# -*- coding: utf-8 -*-
import os
import unittest
from unittest.mock import patch

from cute_tool.tool.search_component.core.registry import (
    AUTO_PROVIDER_ORDER,
    SearchRegistry,
)


ALL_KEYS = {
    "EXA_API_KEY": "exa",
    "TAVILY_API_KEY": "tavily",
    "FIRECRAWL_API_KEY": "firecrawl",
    "ANYSEARCH_API_KEY": "anysearch",
    "LANGSEARCH_API_KEY": "langsearch",
    "DIFFBOT_API_KEY": "diffbot",
    "KEENABLE_API_KEY": "keenable",
    "BRAVE_SEARCH_API_KEY": "brave",
    "GROK_API_KEY": "grok",
    "GROK_BASE_URL": "https://grok.example/v1",
    "GPT_API_KEY": "gpt",
    "KEYLESS_FALLBACK_ENABLED": "true",
    "TAVILY_KEYLESS_ENABLED": "true",
}


class SearchRegistryTest(unittest.TestCase):
    def _registry(self, extra=None):
        env = dict(ALL_KEYS)
        if extra:
            env.update(extra)
        patcher = patch.dict(os.environ, env, clear=False)
        spec_patcher = patch(
            "cute_tool.tool.search_component.core.registry."
            "importlib.util.find_spec",
            return_value=object(),
        )
        patcher.start()
        spec_patcher.start()
        self.addCleanup(patcher.stop)
        self.addCleanup(spec_patcher.stop)
        return SearchRegistry()

    def test_auto_order_should_match_java(self):
        registry = self._registry()
        self.assertEqual(list(AUTO_PROVIDER_ORDER), registry.auto_order())

    def test_keyless_group_should_be_removed_when_disabled(self):
        registry = self._registry({"KEYLESS_FALLBACK_ENABLED": "false"})
        order = registry.auto_order()
        for keyless in (
            "tavily-keyless",
            "ddg",
            "exa-mcp",
            "parallel-mcp",
        ):
            self.assertNotIn(keyless, order)
        self.assertEqual("brave", order[-3])
        self.assertEqual("grok", order[-2])
        self.assertEqual("gpt", order[-1])

    def test_tavily_keyless_switch_should_only_remove_that_provider(self):
        registry = self._registry({"TAVILY_KEYLESS_ENABLED": "false"})
        order = registry.auto_order()
        self.assertNotIn("tavily-keyless", order)
        self.assertIn("ddg", order)
        self.assertIn("exa-mcp", order)
        self.assertIn("parallel-mcp", order)

    def test_explicit_ddgs_should_ignore_keyless_auto_gate(self):
        registry = self._registry({"KEYLESS_FALLBACK_ENABLED": "false"})
        self.assertEqual(["ddg"], registry.resolve_mode("ddgs"))

    def test_mode_aliases_should_resolve(self):
        registry = self._registry()
        self.assertEqual(["grok"], registry.resolve_mode("xai"))
        self.assertEqual(["gpt"], registry.resolve_mode("openai"))
        self.assertEqual(
            ["tavily-keyless"],
            registry.resolve_mode("tavily_keyless"),
        )

    def test_unknown_mode_should_raise(self):
        registry = self._registry()
        with self.assertRaises(KeyError):
            registry.resolve_mode("nope")

    def test_auto_order_should_skip_unconfigured_provider(self):
        registry = self._registry({"BRAVE_SEARCH_API_KEY": ""})
        self.assertNotIn("brave", registry.auto_order())


if __name__ == "__main__":
    unittest.main()
