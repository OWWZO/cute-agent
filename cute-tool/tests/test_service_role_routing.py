# -*- coding: utf-8 -*-
import os
import unittest

from server import resolve_worker_count
from cute_tool.service_role import get_sandbox_base_url, get_service_role, sandbox_requires_single_worker


class ServiceRoleRoutingTest(unittest.TestCase):
    def setUp(self):
        self._prev_role = os.environ.get("CUTE_TOOL_ROLE")
        self._prev_url = os.environ.get("CUTE_SANDBOX_URL")

    def tearDown(self):
        self._restore("CUTE_TOOL_ROLE", self._prev_role)
        self._restore("CUTE_SANDBOX_URL", self._prev_url)

    @staticmethod
    def _restore(key: str, value):
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value

    def test_default_role_is_all(self):
        os.environ.pop("CUTE_TOOL_ROLE", None)
        self.assertEqual("all", get_service_role())

    def test_sandbox_forces_single_worker(self):
        os.environ["CUTE_TOOL_ROLE"] = "sandbox"
        self.assertTrue(sandbox_requires_single_worker())
        self.assertEqual(
            1,
            resolve_worker_count(4, reload_enabled=False, force_single_worker=True),
        )

    def test_api_router_proxies_sandbox_paths(self):
        os.environ["CUTE_TOOL_ROLE"] = "api"
        os.environ["CUTE_SANDBOX_URL"] = "http://127.0.0.1:1602"
        from cute_tool.api import build_api_router

        router = build_api_router()
        paths = {getattr(r, "path", None) for r in router.routes}
        # bash 单发端点已由 shell session 路由取代：api 角色反代
        # /v1/shell/{path:path}，sandbox 工具反代 /v1/tool/code_execution。
        self.assertIn("/v1/shell/{path:path}", paths)
        self.assertTrue(any(p and p.endswith("/code_execution") for p in paths), paths)
        self.assertEqual("http://127.0.0.1:1602", get_sandbox_base_url())

    def test_sandbox_router_only_sandbox_tools(self):
        os.environ["CUTE_TOOL_ROLE"] = "sandbox"
        from cute_tool.api import build_api_router

        router = build_api_router()
        paths = sorted(p for p in (getattr(r, "path", None) for r in router.routes) if p)
        self.assertTrue(any(p.startswith("/v1/shell/") for p in paths), paths)
        self.assertTrue(any(p.endswith("/code_execution") for p in paths), paths)
        self.assertFalse(any("file_tool" in p for p in paths), paths)

    def test_api_and_all_routers_include_home_routes(self):
        from cute_tool.api import build_api_router

        expected = {
            "/v1/home/stat",
            "/v1/home/list",
            "/v1/home/tree",
            "/v1/home/read",
        }
        for role in ("api", "all"):
            os.environ["CUTE_TOOL_ROLE"] = role
            router = build_api_router()
            paths = {getattr(r, "path", None) for r in router.routes}
            self.assertTrue(expected <= paths, (role, sorted(p for p in paths if p)))

    def test_sandbox_router_excludes_home_routes(self):
        os.environ["CUTE_TOOL_ROLE"] = "sandbox"
        from cute_tool.api import build_api_router

        router = build_api_router()
        paths = {getattr(r, "path", None) for r in router.routes}
        self.assertFalse(any(p and p.startswith("/v1/home/") for p in paths), paths)


if __name__ == "__main__":
    unittest.main()
