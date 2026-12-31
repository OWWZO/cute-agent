# -*- coding: utf-8 -*-
"""api/tool 路由层契约回归。

这一组测试固化"路由集合 + 各类响应形状 + 状态码"，避免文件工具与调度器重构时
出现 payload 少键、错误状态码等回归。

补丁打在 ``service.RUNNERS`` 表里的 runner 上（路由按名字从该表取值），
所以这里必须把 runner 名与方法原型对齐。
"""
import unittest
from unittest.mock import AsyncMock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.tool import _post_docread, _tool_params, router
from cute_tool.model.protocal import DocgenRequest


def _build_client() -> TestClient:
    app = FastAPI()
    app.include_router(router)
    return TestClient(app)


class ToolRouterContractTest(unittest.TestCase):
    def test_all_tool_routes_are_registered(self):
        """路由集合必须与当前工具集一致。"""
        paths = {route.path for route in router.routes}
        expected = {
            "/auto_analysis", "/cal_engine", "/code_interpreter",
            "/deepsearch", "/embedding/text",
            "/image_ocr", "/mragQuery", "/nl2sql",
            "/script_runner", "/sopRecall",
            "/table_rag", "/web_fetch",
            "/web_search",
        }
        self.assertEqual(paths, expected)

    def test_tool_params_strips_transport_only_fields(self):
        rid, params = _tool_params(DocgenRequest(requestId="r1", format="pdf", extra="x"))
        self.assertEqual(rid, "r1")
        self.assertNotIn("extra", params)
        self.assertNotIn("request_id", params)
        self.assertEqual(params["format"], "pdf")

    def test_docread_keeps_owner_for_image_ocr(self):
        client = _build_client()
        seen = {}

        async def fake_runner(request_id, params):
            seen.update(params)
            return {"success": True, "message": "ok", "data": {}}

        with patch.dict(
            "cute_tool.tool.docread.service.RUNNERS",
            {"image_ocr": AsyncMock(side_effect=fake_runner)},
        ):
            resp = client.post(
                "/image_ocr",
                json={
                    "requestId": "rid-workspace",
                    "owner_id": "user-1",
                    "cwd": "workspace",
                    "workspace_root": "C:/tmp/workspace",
                    "file_path": "shot.png",
                },
            )

        self.assertEqual(resp.status_code, 200)
        self.assertEqual(seen.get("owner_id"), "user-1")
        self.assertEqual(seen.get("cwd"), "workspace")
        self.assertNotIn("workspace_root", seen)
        self.assertEqual(seen.get("file_path"), "shot.png")

    def test_image_ocr_failure_uses_400(self):
        client = _build_client()
        result = {"success": False, "message": "no such file", "data": None}
        with patch.dict(
            "cute_tool.tool.docread.service.RUNNERS",
            {"image_ocr": AsyncMock(return_value=result)},
        ):
            resp = client.post("/image_ocr", json={"requestId": "rid-c"})
        self.assertEqual(resp.status_code, 400)
        body = resp.json()
        self.assertEqual(body["success"], False)
        self.assertEqual(body["message"], "no such file")
        self.assertEqual(body["data"], None)
        self.assertEqual(body["requestId"], "rid-c")

    def test_image_ocr_success_normalizes_file_info(self):
        client = _build_client()
        result = {
            "success": True,
            "data": {"text": "hello"},
            "file_info": [
                {
                    "file_name": "ocr.txt",
                    "oss_url": "http://oss/ocr.txt",
                    "domain_url": "http://dom/ocr.txt",
                    "download_url": "http://dl/ocr.txt",
                    "file_size": 12,
                }
            ],
        }
        with patch.dict(
            "cute_tool.tool.docread.service.RUNNERS",
            {"image_ocr": AsyncMock(return_value=result)},
        ):
            resp = client.post("/image_ocr", json={"requestId": "rid-f"})
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(
            body["fileInfo"],
            [
                {
                    "fileName": "ocr.txt",
                    "ossUrl": "http://oss/ocr.txt",
                    "domainUrl": "http://dom/ocr.txt",
                    "downloadUrl": "http://dl/ocr.txt",
                    "fileSize": 12,
                }
            ],
        )
        self.assertEqual(body["data"], {"text": "hello"})

    def test_image_ocr_failure_uses_400_and_shares_payload_shape(self):
        client = _build_client()
        result = {"success": False, "message": "bad column", "data": None}
        with patch.dict(
            "cute_tool.tool.docread.service.RUNNERS",
            {"image_ocr": AsyncMock(return_value=result)},
        ):
            resp = client.post("/image_ocr", json={"requestId": "rid-d"})
        self.assertEqual(resp.status_code, 400)
        body = resp.json()
        self.assertEqual(body["message"], "bad column")
        self.assertEqual(set(body), {"requestId", "success", "message", "data", "fileInfo"})

    def test_unknown_tool_returns_404(self):
        """registry 里没有的 tool 必须 404，而不是 KeyError 变 500。"""
        import asyncio

        body = DocgenRequest(requestId="rid-404")
        for coro in (_post_docread("nope_tool", body),):
            resp = asyncio.run(coro)
            self.assertEqual(resp.status_code, 404)


if __name__ == "__main__":
    unittest.main()
