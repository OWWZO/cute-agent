# -*- coding: utf-8 -*-
"""Home 只读 API 契约：/v1/home/{stat,list,tree,read}、错误码、304。"""
import os
import tempfile
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.home import router as home_router
from cute_tool.home import HomeStore


class HomeApiTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        home = self.root / "u1" / "home"
        (home / "workspace").mkdir(parents=True)
        (home / "workspace" / "a.txt").write_bytes(b"hello\nworld\n")
        system_skills = base / "runtime-skills"
        (system_skills / "demo").mkdir(parents=True)
        (system_skills / "demo" / "SKILL.md").write_text("# demo", encoding="utf-8")

        self._prev_env = {
            key: os.environ.get(key)
            for key in ("CUTE_HOME_ROOT", "CUTE_HOME_DB_PATH", "SKILL_LIBRARY_ROOT")
        }
        os.environ["CUTE_HOME_ROOT"] = str(self.root)
        os.environ.pop("CUTE_HOME_DB_PATH", None)
        os.environ["SKILL_LIBRARY_ROOT"] = str(system_skills)
        self.addCleanup(self._restore_env)

        app = FastAPI()
        app.include_router(home_router, prefix="/v1/home")
        self.client = TestClient(app)

    def _restore_env(self):
        for key, value in self._prev_env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value

    def test_stat_list_tree_read_happy_path(self):
        stat = self.client.post(
            "/v1/home/stat", json={"ownerId": "u1", "path": "workspace/a.txt"}
        )
        self.assertEqual(200, stat.status_code)
        data = stat.json()["data"]
        self.assertTrue(data["exists"])
        self.assertEqual("workspace/a.txt", data["path"])
        self.assertIsNone(data["hash"])

        missing = self.client.post(
            "/v1/home/stat", json={"ownerId": "u1", "path": "workspace/nope.txt"}
        )
        self.assertEqual(200, missing.status_code)
        self.assertFalse(missing.json()["data"]["exists"])

        listing = self.client.post(
            "/v1/home/list", json={"ownerId": "u1", "path": "workspace"}
        )
        self.assertEqual(
            ["a.txt"], [e["name"] for e in listing.json()["data"]["entries"]]
        )

        tree = self.client.post(
            "/v1/home/tree", json={"ownerId": "u1", "path": "workspace"}
        )
        self.assertEqual(200, tree.status_code)
        self.assertEqual('"0"', tree.headers["etag"])
        self.assertEqual(0, tree.json()["data"]["homeVersion"])

        read = self.client.post(
            "/v1/home/read",
            json={"ownerId": "u1", "path": "a.txt", "cwd": "workspace"},
        )
        self.assertEqual("hello\nworld\n", read.json()["data"]["content"])

        skill = self.client.post(
            "/v1/home/read",
            json={"ownerId": "u1", "path": "skills/demo/SKILL.md"},
        )
        self.assertTrue(skill.json()["data"]["readonly"])
        self.assertEqual("# demo", skill.json()["data"]["content"])

    def test_tree_known_version_304_and_etag_after_change(self):
        store = HomeStore(self.root / ".cute" / "home.db")
        try:
            store.record_upsert("u1", "workspace/a.txt", file_hash="abc")
        finally:
            store.close()

        not_modified = self.client.post(
            "/v1/home/tree",
            json={"ownerId": "u1", "path": "workspace", "knownVersion": 1},
        )
        self.assertEqual(304, not_modified.status_code)
        self.assertEqual('"1"', not_modified.headers["etag"])

        changed = self.client.post(
            "/v1/home/tree",
            json={"ownerId": "u1", "path": "workspace", "knownVersion": 0},
        )
        self.assertEqual(200, changed.status_code)
        self.assertEqual('"1"', changed.headers["etag"])
        entry = changed.json()["data"]["entries"][0]
        self.assertEqual("abc", entry["hash"])
        self.assertEqual(1, entry["version"])

    def test_error_shape_and_codes(self):
        cases = [
            (
                "/v1/home/stat",
                {"ownerId": "../evil", "path": "x"},
                400,
                "HOME_PATH_INVALID",
            ),
            (
                "/v1/home/read",
                {"ownerId": "u1", "path": "../outside"},
                400,
                "HOME_PATH_INVALID",
            ),
            (
                "/v1/home/read",
                {"ownerId": "u1", "path": "workspace/nope.txt"},
                404,
                "HOME_NOT_FOUND",
            ),
            (
                "/v1/home/list",
                {"ownerId": "u1", "path": "workspace/a.txt"},
                400,
                "HOME_NOT_DIR",
            ),
            (
                "/v1/home/read",
                {"ownerId": "u1", "path": "workspace"},
                400,
                "HOME_IS_DIR",
            ),
            (
                "/v1/home/read",
                {
                    "ownerId": "u1",
                    "path": "workspace/a.txt",
                    "limitBytes": 17 * 1024 * 1024,
                },
                413,
                "HOME_TOO_LARGE",
            ),
        ]
        for url, payload, status, error_code in cases:
            with self.subTest(url=url, error_code=error_code):
                response = self.client.post(url, json=payload)
                self.assertEqual(status, response.status_code)
                body = response.json()
                self.assertEqual(status, body["code"])
                self.assertEqual(error_code, body["errorCode"])
                self.assertTrue(body["message"])


if __name__ == "__main__":
    unittest.main()


class HomeListLazyLayerTest(unittest.TestCase):
    """懒加载一层（阶段5追加）：childCount/hasChildren、黑名单不展示、分页。"""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        home = self.root / "u1" / "home"
        (home / "workspace" / "deep" / "inner").mkdir(parents=True)
        (home / "workspace" / "deep" / "inner" / "leaf.txt").write_text("x")
        (home / "workspace" / "empty").mkdir()
        (home / "workspace" / ".env").write_text("SECRET=1")
        (home / "workspace" / "a.txt").write_text("a")
        self._prev = os.environ.get("CUTE_HOME_ROOT")
        os.environ["CUTE_HOME_ROOT"] = str(self.root)
        self.addCleanup(self._restore)
        app = FastAPI()
        app.include_router(home_router, prefix="/v1/home")
        self.client = TestClient(app)

    def _restore(self):
        if self._prev is None:
            os.environ.pop("CUTE_HOME_ROOT", None)
        else:
            os.environ["CUTE_HOME_ROOT"] = self._prev

    def test_list_one_layer_child_counts_and_denylist_hidden(self):
        resp = self.client.post(
            "/v1/home/list", json={"ownerId": "u1", "path": "workspace", "cwd": ""}
        )
        self.assertEqual(200, resp.status_code)
        entries = {e["name"]: e for e in resp.json()["data"]["entries"]}
        self.assertNotIn(".env", entries)
        self.assertEqual(1, entries["deep"]["childCount"])
        self.assertTrue(entries["deep"]["hasChildren"])
        self.assertEqual(0, entries["empty"]["childCount"])
        self.assertFalse(entries["empty"]["hasChildren"])
        self.assertIsNone(entries["a.txt"]["childCount"])

    def test_list_pagination_cursor(self):
        first = self.client.post(
            "/v1/home/list",
            json={"ownerId": "u1", "path": "workspace", "cwd": "", "limit": 2},
        ).json()["data"]
        self.assertEqual(2, len(first["entries"]))
        self.assertIsNotNone(first["nextCursor"])
        second = self.client.post(
            "/v1/home/list",
            json={
                "ownerId": "u1",
                "path": "workspace",
                "cwd": "",
                "limit": 2,
                "cursor": first["nextCursor"],
            },
        ).json()["data"]
        names = [e["name"] for e in first["entries"] + second["entries"]]
        self.assertEqual(len(names), len(set(names)))
        self.assertEqual(3, len(names))
