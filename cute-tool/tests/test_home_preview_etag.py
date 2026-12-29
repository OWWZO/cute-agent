# -*- coding: utf-8 -*-
"""阶段5预览防旧版：ETag + no-cache 复核，未变 304、改了必拿新内容。"""
import os
import tempfile
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.home_transfer import router as transfer_router
from cute_tool.home.transfer import mint_ticket

SECRET = "test-secret-for-preview-etag"


class HomePreviewEtagTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        self.home = self.root / "u1" / "home"
        (self.home / "workspace").mkdir(parents=True)
        self._prev = {k: os.environ.get(k) for k in
                      ("CUTE_HOME_ROOT", "CUTE_HOME_DB_PATH",
                       "SKILL_LIBRARY_ROOT", "CUTE_TOOL_SHARED_SECRET")}
        os.environ["CUTE_HOME_ROOT"] = str(self.root)
        os.environ.pop("CUTE_HOME_DB_PATH", None)
        os.environ["SKILL_LIBRARY_ROOT"] = str(base / "sys-skills")
        os.environ["CUTE_TOOL_SHARED_SECRET"] = SECRET
        self.addCleanup(self._restore)
        app = FastAPI()
        app.include_router(transfer_router, prefix="/v1/home")
        self.client = TestClient(app)

    def _restore(self):
        for k, v in self._prev.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v

    def _preview(self, headers=None):
        ticket = mint_ticket({"kind": "preview", "ownerId": "u1",
                              "homePath": "workspace/a.txt"}, SECRET)
        return self.client.get(
            f"/v1/home/transfer/preview?ticket={ticket}&v=1",
            headers=headers or {})

    def test_etag_revalidation_304_then_changed_content(self):
        target = self.home / "workspace" / "a.txt"
        target.write_bytes(b"v1")
        resp = self._preview()
        self.assertEqual(200, resp.status_code, resp.text)
        self.assertEqual(b"v1", resp.content)
        etag = resp.headers["etag"]
        self.assertIn("no-cache", resp.headers["cache-control"])

        # 未变：带 If-None-Match 复核回 304，不重传正文。
        resp2 = self._preview({"If-None-Match": etag})
        self.assertEqual(304, resp2.status_code)
        self.assertEqual(etag, resp2.headers["etag"])

        # 文件改了：旧 ETag 复核必须回 200 新内容，不能看旧版。
        target.write_bytes(b"v2-longer")
        resp3 = self._preview({"If-None-Match": etag})
        self.assertEqual(200, resp3.status_code)
        self.assertEqual(b"v2-longer", resp3.content)
        self.assertNotEqual(etag, resp3.headers["etag"])


if __name__ == "__main__":
    unittest.main()
