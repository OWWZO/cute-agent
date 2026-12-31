# -*- coding: utf-8 -*-
"""Home archive 流式打包 + mkdir 幂等契约（Java 直读 Home 迁移第一批）。

archive：POST /v1/home/archive 按 owner + Home 相对路径流式输出 zip，
黑名单与文件面板同口径（denylist 密钥类 + sync_scope 跳过目录 +
.cute/tmp|trash|worktrees），.cute/artifacts 可打包；相对结构保持；
symlink 不打包（防借链接带出 Home 外文件）。
mkdir：POST /v1/home/mkdir 幂等建目录，已存在目录不报错，
已存在文件/只读系统技能路径报错。
"""
import io
import os
import tempfile
import unittest
import zipfile
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.home import router as home_router


class HomeArchiveMkdirTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        self.home = self.root / "u1" / "home"
        (self.home / "workspace" / "sub").mkdir(parents=True)
        (self.home / "workspace" / "a.txt").write_bytes(b"hello")
        (self.home / "workspace" / "sub" / "b.txt").write_bytes(b"world")
        (self.home / "MEMORY.md").write_bytes(b"memo")
        # 黑名单：依赖/构建目录、密钥文件、.cute 临时区
        (self.home / "workspace" / "node_modules" / "pkg").mkdir(parents=True)
        (self.home / "workspace" / "node_modules" / "pkg" / "index.js").write_bytes(b"x")
        (self.home / "workspace" / "target").mkdir()
        (self.home / "workspace" / "target" / "out.class").write_bytes(b"x")
        (self.home / "workspace" / ".env").write_bytes(b"SECRET=1")
        (self.home / ".cute" / "tmp").mkdir(parents=True)
        (self.home / ".cute" / "tmp" / "scratch.txt").write_bytes(b"x")
        (self.home / ".cute" / "artifacts").mkdir(parents=True)
        (self.home / ".cute" / "artifacts" / "chart.png").write_bytes(b"png")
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

    def _archive_names(self, body):
        resp = self.client.post("/v1/home/archive", json=body)
        self.assertEqual(200, resp.status_code, resp.text[:500])
        self.assertIn("application/zip", resp.headers["content-type"])
        with zipfile.ZipFile(io.BytesIO(resp.content)) as zf:
            return zf.namelist(), zf.read("workspace/a.txt") \
                if "workspace/a.txt" in zf.namelist() else None

    def test_archive_whole_home_excludes_blacklist_keeps_structure(self):
        names, content = self._archive_names({"ownerId": "u1", "path": ""})
        self.assertIn("workspace/a.txt", names)
        self.assertIn("workspace/sub/b.txt", names)
        self.assertIn("MEMORY.md", names)
        self.assertIn(".cute/artifacts/chart.png", names)
        self.assertEqual(b"hello", content)
        for denied in (
            "workspace/node_modules/pkg/index.js",
            "workspace/target/out.class",
            "workspace/.env",
            ".cute/tmp/scratch.txt",
        ):
            self.assertNotIn(denied, names)

    def test_archive_subdir_relative_to_subdir(self):
        resp = self.client.post(
            "/v1/home/archive", json={"ownerId": "u1", "path": "workspace/sub"})
        self.assertEqual(200, resp.status_code, resp.text[:500])
        with zipfile.ZipFile(io.BytesIO(resp.content)) as zf:
            self.assertEqual(["b.txt"], zf.namelist())
            self.assertEqual(b"world", zf.read("b.txt"))

    def test_archive_missing_home_returns_empty_zip(self):
        resp = self.client.post(
            "/v1/home/archive", json={"ownerId": "ghost", "path": ""})
        self.assertEqual(200, resp.status_code, resp.text[:500])
        with zipfile.ZipFile(io.BytesIO(resp.content)) as zf:
            self.assertEqual([], zf.namelist())

    def test_archive_symlink_not_packed(self):
        outside = Path(self._tmp.name) / "outside.txt"
        outside.write_bytes(b"outside")
        link = self.home / "workspace" / "link.txt"
        try:
            os.symlink(outside, link)
        except (OSError, NotImplementedError):
            self.skipTest("symlink not permitted")
        names, _ = self._archive_names({"ownerId": "u1", "path": ""})
        self.assertNotIn("workspace/link.txt", names)

    def test_archive_denied_path_rejected(self):
        resp = self.client.post(
            "/v1/home/archive", json={"ownerId": "u1", "path": "workspace/.env"})
        self.assertEqual(400, resp.status_code)

    def test_mkdir_idempotent_creates_parents(self):
        first = self.client.post(
            "/v1/home/mkdir",
            json={"ownerId": "u2", "path": "workspace/projects/demo"})
        self.assertEqual(200, first.status_code, first.text[:500])
        data = first.json()["data"]
        self.assertEqual("workspace/projects/demo", data["path"])
        self.assertTrue(data["created"])
        self.assertTrue(
            (self.root / "u2" / "home" / "workspace" / "projects" / "demo").is_dir())

        second = self.client.post(
            "/v1/home/mkdir",
            json={"ownerId": "u2", "path": "workspace/projects/demo"})
        self.assertEqual(200, second.status_code, second.text[:500])
        self.assertFalse(second.json()["data"]["created"])

    def test_mkdir_existing_file_rejected(self):
        resp = self.client.post(
            "/v1/home/mkdir", json={"ownerId": "u1", "path": "workspace/a.txt"})
        self.assertEqual(400, resp.status_code)

    def test_mkdir_escape_and_denied_rejected(self):
        for path in ("../evil", "workspace/.env", "/abs"):
            resp = self.client.post(
                "/v1/home/mkdir", json={"ownerId": "u1", "path": path})
            self.assertEqual(400, resp.status_code, path)


if __name__ == "__main__":
    unittest.main()
