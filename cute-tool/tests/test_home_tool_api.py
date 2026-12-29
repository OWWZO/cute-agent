# -*- coding: utf-8 -*-
"""Home 工具语义端点契约：/v1/home/{write,edit,glob,grep}（阶段 2 子段 A）。"""
import os
import tempfile
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.home import router as home_router


class HomeToolApiTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        self.home = self.root / "u1" / "home"
        (self.home / "workspace").mkdir(parents=True)
        (self.home / "workspace" / "a.txt").write_bytes(b"alpha\nbeta\n")
        system_skills = base / "runtime-skills"
        system_skills.mkdir(parents=True)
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

    def test_write_edit_glob_grep_happy_path(self):
        write = self.client.post(
            "/v1/home/write",
            json={"ownerId": "u1", "path": "workspace/b.txt",
                  "content": "hello beta\n", "idempotencyKey": "w1"},
        )
        self.assertEqual(200, write.status_code, write.text)
        data = write.json()["data"]
        self.assertEqual("create", data["type"])
        self.assertEqual(1, data["homeVersion"])

        replay = self.client.post(
            "/v1/home/write",
            json={"ownerId": "u1", "path": "workspace/b.txt",
                  "content": "hello beta\n", "idempotencyKey": "w1"},
        )
        self.assertTrue(replay.json()["data"]["idempotentReplay"])

        edit = self.client.post(
            "/v1/home/edit",
            json={"ownerId": "u1", "path": "b.txt", "cwd": "workspace",
                  "oldString": "beta", "newString": "BETA",
                  "ifMatch": data["version"]},
        )
        self.assertEqual(200, edit.status_code, edit.text)
        self.assertEqual("exact", edit.json()["data"]["matchStrategy"])
        self.assertEqual(2, edit.json()["data"]["homeVersion"])

        glob = self.client.post(
            "/v1/home/glob",
            json={"ownerId": "u1", "pattern": "*.txt", "path": "workspace"},
        )
        self.assertEqual(200, glob.status_code, glob.text)
        self.assertEqual(
            {"workspace/a.txt", "workspace/b.txt"},
            set(glob.json()["data"]["filenames"]),
        )

        grep = self.client.post(
            "/v1/home/grep",
            json={"ownerId": "u1", "pattern": "beta", "path": "workspace",
                  "outputMode": "content"},
        )
        self.assertEqual(200, grep.status_code, grep.text)
        self.assertIn("workspace/a.txt:2:beta", grep.json()["data"]["content"])

        # snake_case 工具参数形态同样接受（子段 B 透传便利）。
        snake = self.client.post(
            "/v1/home/edit",
            json={"ownerId": "u1", "path": "workspace/a.txt",
                  "old_string": "alpha", "new_string": "ALPHA",
                  "replace_all": False},
        )
        self.assertEqual(200, snake.status_code, snake.text)

    def test_conflict_and_semantic_error_shapes(self):
        write = self.client.post(
            "/v1/home/write",
            json={"ownerId": "u1", "path": "workspace/c.txt", "content": "v1\n"},
        )
        version = write.json()["data"]["version"]
        self.client.post(
            "/v1/home/write",
            json={"ownerId": "u1", "path": "workspace/c.txt", "content": "v2\n"},
        )
        conflict = self.client.post(
            "/v1/home/write",
            json={"ownerId": "u1", "path": "workspace/c.txt",
                  "content": "v3\n", "ifMatch": version},
        )
        self.assertEqual(409, conflict.status_code)
        body = conflict.json()
        self.assertEqual("HOME_VERSION_CONFLICT", body["errorCode"])
        self.assertEqual(version + 1, body["details"]["currentVersion"])

        not_found = self.client.post(
            "/v1/home/edit",
            json={"ownerId": "u1", "path": "workspace/c.txt",
                  "oldString": "zzz", "newString": "q"},
        )
        self.assertEqual(400, not_found.status_code)
        self.assertEqual("OLD_STRING_NOT_FOUND", not_found.json()["errorCode"])

        denied = self.client.post(
            "/v1/home/write",
            json={"ownerId": "u1", "path": "workspace/.env", "content": "x"},
        )
        self.assertEqual(400, denied.status_code)
        self.assertEqual("HOME_PATH_INVALID", denied.json()["errorCode"])

        grep_bad = self.client.post(
            "/v1/home/grep",
            json={"ownerId": "u1", "pattern": "[", "path": "workspace"},
        )
        self.assertEqual(400, grep_bad.status_code)
        self.assertEqual("grep_invalid_pattern", grep_bad.json()["errorCode"])


if __name__ == "__main__":
    unittest.main()
