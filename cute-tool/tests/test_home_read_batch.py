# -*- coding: utf-8 -*-
"""Home 批量读契约：/v1/home/read-batch 一次多文件、逐项失败不整批失败。"""
import os
import tempfile
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api import home_batch
from cute_tool.api.home_batch import router as batch_router


class HomeReadBatchTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        home = self.root / "u1" / "home"
        (home / "workspace").mkdir(parents=True)
        (home / "workspace" / "a.txt").write_bytes(b"hello\n")
        (home / "workspace" / "b.txt").write_bytes(b"world\n")
        self._prev = os.environ.get("CUTE_HOME_ROOT")
        os.environ["CUTE_HOME_ROOT"] = str(self.root)
        os.environ.pop("CUTE_HOME_DB_PATH", None)
        self.addCleanup(self._restore)
        app = FastAPI()
        app.include_router(batch_router, prefix="/v1/home")
        self.client = TestClient(app)

    def _restore(self):
        if self._prev is None:
            os.environ.pop("CUTE_HOME_ROOT", None)
        else:
            os.environ["CUTE_HOME_ROOT"] = self._prev

    def test_batch_reads_many_and_marks_missing_per_item(self):
        resp = self.client.post("/v1/home/read-batch", json={
            "ownerId": "u1",
            "paths": ["workspace/a.txt", "workspace/nope.txt", "workspace/b.txt"],
        })
        self.assertEqual(200, resp.status_code)
        files = resp.json()["data"]["files"]
        self.assertEqual(3, len(files))
        self.assertEqual("hello\n", files[0]["content"])
        self.assertFalse(files[1]["exists"])
        self.assertIn("errorCode", files[1])
        self.assertEqual("world\n", files[2]["content"])


    def test_batch_total_bytes_cap_rejected_explicitly(self):
        # 总量护栏：逐项整串驻留超限整批 413，不静默截断
        original = home_batch.MAX_BATCH_TOTAL_BYTES
        home_batch.MAX_BATCH_TOTAL_BYTES = 8
        self.addCleanup(setattr, home_batch, "MAX_BATCH_TOTAL_BYTES", original)
        resp = self.client.post("/v1/home/read-batch", json={
            "ownerId": "u1",
            "paths": ["workspace/a.txt", "workspace/b.txt"],
        })
        self.assertEqual(413, resp.status_code, resp.text)
        self.assertEqual("HOME_BATCH_TOO_LARGE", resp.json()["errorCode"])


if __name__ == "__main__":
    unittest.main()
