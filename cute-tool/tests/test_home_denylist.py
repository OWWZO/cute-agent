# -*- coding: utf-8 -*-
"""Home denylist 回归：密钥类文件 stat/list/tree/read 拒绝与隐藏。

规则见 ``cute_tool/home/denylist.py``。直接命中拒绝（400 /
HOME_PATH_INVALID，与既有契约同码），list/tree 子项命中隐藏。
"""
import os
import tempfile
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.home import router as home_router
from cute_tool.home import HomeForbiddenError, HomeResolver, HomeService, HomeStore
from cute_tool.home.denylist import is_denied_logical

DENIED_PATHS = (
    "workspace/.env",
    "workspace/.ENV",
    "workspace/proj/.env.local",
    "workspace/nested/deep/.env",
    "workspace/id_rsa",
    "workspace/ID_RSA",
    "workspace/id_ed25519",
    "workspace/credentials.json",
    "workspace/Credentials.JSON",
    ".ssh/config",
    ".SSH/config",
    ".aws/credentials",
    ".gnupg/gpg.conf",
    "workspace/cert.pem",
    "workspace/Cert.PEM",
    "workspace/private.key",
    "workspace/my-secret.txt",
    ".netrc",
    ".git-credentials",
)


class HomeDenylistTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        self.home = self.root / "u1" / "home"
        (self.home / "workspace" / "proj").mkdir(parents=True)
        (self.home / "workspace" / "nested" / "deep").mkdir(parents=True)
        (self.home / ".ssh").mkdir(parents=True)
        (self.home / ".aws").mkdir(parents=True)
        (self.home / ".gnupg").mkdir(parents=True)
        for rel in (
            "workspace/.env",
            "workspace/proj/.env.local",
            "workspace/nested/deep/.env",
            "workspace/id_rsa",
            "workspace/id_ed25519",
            "workspace/credentials.json",
            ".ssh/config",
            ".aws/credentials",
            ".gnupg/gpg.conf",
            "workspace/cert.pem",
            "workspace/private.key",
            "workspace/my-secret.txt",
            ".netrc",
            ".git-credentials",
        ):
            (self.home / rel).write_text("sensitive", encoding="utf-8")
        (self.home / "workspace" / "a.txt").write_bytes(b"hello\n")
        (self.home / "workspace" / "keynotes.md").write_text("k", encoding="utf-8")
        (self.home / "workspace" / "environment.md").write_text(
            "e", encoding="utf-8"
        )
        (self.home / "workspace" / "proj" / "readme.md").write_text(
            "r", encoding="utf-8"
        )
        self.system_skills = base / "runtime-skills"
        (self.system_skills / "demo").mkdir(parents=True)
        (self.system_skills / "demo" / "SKILL.md").write_text(
            "# demo", encoding="utf-8"
        )
        (self.system_skills / "demo" / ".env").write_text(
            "sensitive", encoding="utf-8"
        )
        self.resolver = HomeResolver(self.root, self.system_skills)
        self.store = HomeStore(self.root / ".cute" / "home.db")
        self.addCleanup(self.store.close)
        self.service = HomeService(self.resolver, self.store)

    def test_denied_logical_rules(self):
        for path in DENIED_PATHS + (
            ".envrc",
            "a/b/.netrc.",
            "a/cert.pem:ads",
            "workspace/secretary.md",  # *secret* glob 的既定误伤面
            "secrets/readme.md",  # 命中段的子树整体拒绝
        ):
            self.assertTrue(is_denied_logical(path), path)
        for path in (
            "",
            "workspace/a.txt",
            "workspace/keynotes.md",
            "workspace/environment.md",
            "workspace/env.txt",
            "workspace/config.json",
            "skills/demo/SKILL.md",
            ".cute/artifacts/tool/x.png",
        ):
            self.assertFalse(is_denied_logical(path), path)

    def test_read_and_stat_rejected(self):
        for path in DENIED_PATHS:
            with self.subTest(path=path):
                with self.assertRaises(HomeForbiddenError) as caught:
                    self.service.read("u1", path)
                self.assertEqual(400, caught.exception.status_code)
                self.assertEqual(
                    "HOME_PATH_INVALID", caught.exception.error_code
                )
                with self.assertRaises(HomeForbiddenError):
                    self.service.stat("u1", path)
        # 不存在也拒绝：不给存在性 oracle。
        with self.assertRaises(HomeForbiddenError):
            self.service.stat("u1", "workspace/nope/.env")
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "workspace/nope/.env")

    def test_case_insensitive_nested_and_cwd_tricks(self):
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", ".ENV", cwd="workspace")
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "../.env", cwd="workspace/proj")
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "config", cwd=".ssh")
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "proj/.env.local", cwd="workspace")
        with self.assertRaises(HomeForbiddenError):
            self.service.list("u1", ".ssh")
        with self.assertRaises(HomeForbiddenError):
            self.service.tree("u1", ".ssh")

    def test_list_and_tree_hide_denied(self):
        listing = self.service.list("u1", "workspace")
        self.assertEqual(
            ["nested", "proj", "a.txt", "environment.md", "keynotes.md"],
            [e["name"] for e in listing["entries"]],
        )
        root_listing = self.service.list("u1", "")
        self.assertEqual(
            ["workspace"], [e["name"] for e in root_listing["entries"]]
        )
        tree = self.service.tree("u1", "")
        paths = [e["path"] for e in tree["entries"]]
        self.assertIn("workspace/a.txt", paths)
        self.assertIn("workspace/proj/readme.md", paths)
        for path in paths:
            self.assertFalse(is_denied_logical(path), path)

    def test_list_pagination_not_consumed_by_hidden(self):
        seen = []
        cursor = None
        while True:
            page = self.service.list(
                "u1", "workspace", cursor=cursor, limit=2
            )
            seen.extend(e["name"] for e in page["entries"])
            cursor = page["nextCursor"]
            if cursor is None:
                break
        self.assertEqual(
            ["nested", "proj", "a.txt", "environment.md", "keynotes.md"],
            seen,
        )

    def test_tree_truncated_ignores_hidden_only_children(self):
        only_hidden = self.home / "workspace" / "onlyhidden"
        only_hidden.mkdir()
        (only_hidden / ".env").write_text("sensitive", encoding="utf-8")
        tree = self.service.tree("u1", "workspace/onlyhidden")
        self.assertEqual([], tree["entries"])
        self.assertFalse(tree["truncated"])
        shallow = self.service.tree("u1", "workspace", max_depth=1)
        self.assertIn(
            "workspace/onlyhidden", [e["path"] for e in shallow["entries"]]
        )

    def test_normal_files_unaffected(self):
        self.assertEqual(
            "hello\n", self.service.read("u1", "workspace/a.txt")["content"]
        )
        self.assertTrue(self.service.stat("u1", "workspace/a.txt")["exists"])
        self.assertEqual(
            "k", self.service.read("u1", "workspace/keynotes.md")["content"]
        )
        self.assertEqual(
            ["readme.md"],
            [
                e["name"]
                for e in self.service.list("u1", "workspace/proj")["entries"]
            ],
        )

    def test_skills_denied_but_skill_md_ok(self):
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "skills/demo/.env")
        result = self.service.read("u1", "skills/demo/SKILL.md")
        self.assertTrue(result["readonly"])
        self.assertEqual("# demo", result["content"])

    def test_symlink_alias_to_denied_rejected_and_hidden(self):
        link = self.home / "workspace" / "link.txt"
        dir_link = self.home / "workspace" / "sshlink"
        try:
            os.symlink(self.home / "workspace" / ".env", link)
            os.symlink(
                self.home / ".ssh", dir_link, target_is_directory=True
            )
        except (OSError, NotImplementedError) as error:
            self.skipTest(f"symlink unavailable: {error}")
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "workspace/link.txt")
        with self.assertRaises(HomeForbiddenError):
            self.service.stat("u1", "workspace/link.txt")
        with self.assertRaises(HomeForbiddenError):
            self.service.read("u1", "workspace/sshlink/config")
        names = [
            e["name"]
            for e in self.service.list("u1", "workspace")["entries"]
        ]
        self.assertNotIn("link.txt", names)
        self.assertNotIn("sshlink", names)


class HomeDenylistApiTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        home = self.root / "u1" / "home"
        (home / "workspace").mkdir(parents=True)
        (home / "workspace" / "a.txt").write_bytes(b"hello\n")
        (home / "workspace" / ".env").write_text("sensitive", encoding="utf-8")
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

    def test_api_denied_and_hidden(self):
        for url in ("/v1/home/read", "/v1/home/stat"):
            with self.subTest(url=url):
                response = self.client.post(
                    url,
                    json={"ownerId": "u1", "path": "workspace/.env"},
                )
                self.assertEqual(400, response.status_code)
                body = response.json()
                self.assertEqual("HOME_PATH_INVALID", body["errorCode"])
                self.assertIn("denylist", body["message"])
        listing = self.client.post(
            "/v1/home/list", json={"ownerId": "u1", "path": "workspace"}
        )
        self.assertEqual(
            ["a.txt"],
            [e["name"] for e in listing.json()["data"]["entries"]],
        )
        tree = self.client.post(
            "/v1/home/tree", json={"ownerId": "u1", "path": "workspace"}
        )
        self.assertEqual(
            ["workspace/a.txt"],
            [e["path"] for e in tree.json()["data"]["entries"]],
        )


if __name__ == "__main__":
    unittest.main()
