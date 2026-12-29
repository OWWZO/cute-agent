# -*- coding: utf-8 -*-
"""Home 路径解析/守卫与只读服务（stat/list/tree/read）回归。"""
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from cute_tool.home import HomeResolver, HomeService, HomeStore
from cute_tool.home.config import HomeConfig, home_db_path, home_root, system_skill_root
from cute_tool.home.models import (
    HomeIsDirError,
    HomeNotDirError,
    HomeNotFoundError,
    HomePathError,
    HomeTooLargeError,
)


class HomePathsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        self.home = self.root / "u1" / "home"
        (self.home / "workspace" / "proj").mkdir(parents=True)
        (self.home / "workspace" / "a.txt").write_bytes(b"hello\nworld\n")
        (self.home / "workspace" / "proj" / "b.bin").write_bytes(b"\xff\x00\x01")
        self.system_skills = base / "runtime-skills"
        (self.system_skills / "demo").mkdir(parents=True)
        (self.system_skills / "demo" / "SKILL.md").write_text(
            "# system demo", encoding="utf-8"
        )
        self.resolver = HomeResolver(self.root, self.system_skills)
        self.store = HomeStore(self.root / ".cute" / "home.db")
        self.addCleanup(self.store.close)
        self.service = HomeService(self.resolver, self.store)

    def test_owner_validation_and_home_layout(self):
        resolved = self.resolver.resolve("u1", "workspace/a.txt")
        self.assertEqual("workspace/a.txt", resolved.logical_path)
        self.assertEqual(self.home / "workspace" / "a.txt", resolved.absolute_path)
        self.assertFalse(resolved.readonly)
        for bad_owner in ("", "../u1", "a/b", "a b", "用户", ".hidden"):
            with self.assertRaises(HomePathError, msg=bad_owner):
                self.resolver.resolve(bad_owner, "x")

    def test_cwd_relative_and_dotdot_within_home(self):
        resolved = self.resolver.resolve("u1", "../a.txt", cwd="workspace/proj")
        self.assertEqual("workspace/a.txt", resolved.logical_path)
        resolved = self.resolver.resolve("u1", "./proj/../a.txt", cwd="workspace")
        self.assertEqual("workspace/a.txt", resolved.logical_path)

    def test_home_root_relative_heads_ignore_cwd(self):
        # workspace/memory/.cute/skills/MEMORY.md are Home-root relative
        # (same rule as frontend homePreviewUrl), never cwd-joined.
        for raw, expected in (
            ("workspace/agent-artifact.txt", "workspace/agent-artifact.txt"),
            ("workspace", "workspace"),
            ("memory/notes.md", "memory/notes.md"),
            (".cute/artifacts/x.png", ".cute/artifacts/x.png"),
            ("MEMORY.md", "MEMORY.md"),
        ):
            resolved = self.resolver.resolve("u1", raw, cwd="workspace")
            self.assertEqual(expected, resolved.logical_path, raw)
        resolved = self.resolver.resolve(
            "u1", "workspace/a.txt", cwd="workspace/proj"
        )
        self.assertEqual("workspace/a.txt", resolved.logical_path)

    def test_dot_slash_prefix_is_explicit_cwd_relative(self):
        # Ambiguity escape hatch: ./workspace/... means a real workspace
        # subdirectory under cwd.
        resolved = self.resolver.resolve(
            "u1", "./workspace/nested.txt", cwd="workspace"
        )
        self.assertEqual("workspace/workspace/nested.txt", resolved.logical_path)
        resolved = self.resolver.resolve("u1", "./MEMORY.md", cwd="workspace")
        self.assertEqual("workspace/MEMORY.md", resolved.logical_path)

    def test_list_tree_hide_sync_skip_and_denied(self):
        ws = self.home / "workspace"
        (ws / ".env").write_text("SECRET=x", encoding="utf-8")
        for name in ("node_modules", "target", ".git", ".venv"):
            (ws / name).mkdir()
            (ws / name / "inner.txt").write_text("x", encoding="utf-8")
        (self.home / ".cute" / "tmp").mkdir(parents=True)
        (self.home / ".cute" / "artifacts").mkdir(parents=True)
        listed = self.service.list("u1", "workspace")
        names = [e["name"] for e in listed["entries"]]
        for hidden in (".env", "node_modules", "target", ".git", ".venv"):
            self.assertNotIn(hidden, names)
        tree = self.service.tree("u1", "")
        paths = [e["path"] for e in tree["entries"]]
        self.assertFalse(any(".env" in p for p in paths), paths)
        self.assertFalse(any("node_modules" in p for p in paths), paths)
        self.assertFalse(any("/target" in p for p in paths), paths)
        self.assertNotIn(".cute/tmp", paths)
        self.assertIn(".cute/artifacts", paths)
        # Explicit navigation into a skip dir still lists its contents.
        inner = self.service.list("u1", "workspace/target")
        self.assertEqual(["inner.txt"], [e["name"] for e in inner["entries"]])

    def test_rejects_absolute_drive_unc_tilde_nul_and_escape(self):
        for bad in (
            "/etc/passwd",
            "\\windows\\win.ini",
            "C:/secret.txt",
            "C:secret.txt",
            "\\\\server\\share\\x",
            "~/secret",
            "~",
            "a\x00b",
            "../outside",
            "workspace/../../outside",
        ):
            with self.assertRaises(HomePathError, msg=bad):
                self.resolver.resolve("u1", bad)
        with self.assertRaises(HomePathError):
            self.resolver.resolve("u1", "a.txt", cwd="../outside")

    def test_segment_names_preserved(self):
        target = self.home / "workspace" / "My File 中文.TXT"
        target.write_text("x", encoding="utf-8")
        resolved = self.resolver.resolve("u1", "workspace/My File 中文.TXT")
        self.assertEqual("workspace/My File 中文.TXT", resolved.logical_path)
        self.assertTrue(resolved.absolute_path.exists())

    def test_skills_fallback_system_readonly_and_home_wins(self):
        resolved = self.resolver.resolve(
            "u1", "skills/demo/SKILL.md", cwd="workspace"
        )
        self.assertTrue(resolved.readonly)
        self.assertEqual("system_skill", resolved.source)
        self.assertEqual(
            self.system_skills / "demo" / "SKILL.md", resolved.absolute_path
        )

        user_skill = self.home / "skills" / "demo"
        user_skill.mkdir(parents=True)
        (user_skill / "SKILL.md").write_text("# user demo", encoding="utf-8")
        resolved = self.resolver.resolve("u1", "skills/demo/SKILL.md")
        self.assertFalse(resolved.readonly)
        self.assertEqual(user_skill / "SKILL.md", resolved.absolute_path)

        missing = self.resolver.resolve("u1", "skills/nope/SKILL.md")
        self.assertFalse(missing.readonly)
        self.assertFalse(missing.absolute_path.exists())

    def test_readable_roots_home_plus_system(self):
        roots = self.resolver.readable_roots("u1")
        self.assertEqual(["home", "system_skill"], [r.kind for r in roots])
        self.assertEqual([False, True], [r.readonly for r in roots])

    def test_symlink_escape_rejected(self):
        outside = Path(self._tmp.name) / "outside"
        outside.mkdir()
        (outside / "outside.txt").write_text("s", encoding="utf-8")
        link = self.home / "workspace" / "link"
        try:
            os.symlink(outside, link, target_is_directory=True)
        except (OSError, NotImplementedError) as error:
            self.skipTest(f"symlink unavailable: {error}")
        with self.assertRaises(HomePathError):
            self.resolver.resolve("u1", "workspace/link/outside.txt")

    def test_stat_missing_and_indexed_hash_version(self):
        missing = self.service.stat("u1", "workspace/nope.txt")
        self.assertFalse(missing["exists"])
        self.assertEqual(0, missing["homeVersion"])

        before = self.service.stat("u1", "workspace/a.txt")
        self.assertTrue(before["exists"])
        self.assertIsNone(before["hash"])  # 未索引不现场算哈希
        self.assertIsNone(before["version"])

        self.store.record_upsert(
            "u1", "workspace/a.txt", size=12, mtime_ns=1, file_hash="abc123"
        )
        after = self.service.stat("u1", "workspace/a.txt")
        self.assertEqual("abc123", after["hash"])
        self.assertEqual(1, after["version"])
        self.assertEqual(1, after["homeVersion"])

    def test_list_dirs_first_cursor_pagination(self):
        for name in ("c.txt", "d.txt"):
            (self.home / "workspace" / name).write_text(name, encoding="utf-8")
        first = self.service.list("u1", "workspace", limit=2)
        self.assertEqual(
            ["proj", "a.txt"], [e["name"] for e in first["entries"]]
        )
        self.assertIsNotNone(first["nextCursor"])
        second = self.service.list(
            "u1", "workspace", limit=2, cursor=first["nextCursor"]
        )
        self.assertEqual(["c.txt", "d.txt"], [e["name"] for e in second["entries"]])
        self.assertIsNone(second["nextCursor"])
        with self.assertRaises(HomePathError):
            self.service.list("u1", "workspace", cursor="not-a-cursor")
        with self.assertRaises(HomeNotDirError):
            self.service.list("u1", "workspace/a.txt")
        with self.assertRaises(HomeNotFoundError):
            self.service.list("u1", "workspace/nope")

    def test_tree_flat_truncated_and_known_version(self):
        tree = self.service.tree("u1", "workspace")
        self.assertEqual(
            ["workspace/proj", "workspace/proj/b.bin", "workspace/a.txt"],
            [e["path"] for e in tree["entries"]],
        )
        self.assertFalse(tree["truncated"])

        limited = self.service.tree("u1", "workspace", max_entries=1)
        self.assertEqual(1, len(limited["entries"]))
        self.assertTrue(limited["truncated"])

        shallow = self.service.tree("u1", "workspace", max_depth=1)
        self.assertEqual(
            ["workspace/proj", "workspace/a.txt"],
            [e["path"] for e in shallow["entries"]],
        )
        self.assertTrue(shallow["truncated"])

        self.assertIsNone(
            self.service.tree("u1", "workspace", known_version=tree["homeVersion"])
        )

    def test_read_byte_slice_binary_and_limits(self):
        text = self.service.read("u1", "a.txt", "workspace", offset=6, limit_bytes=5)
        self.assertEqual("world", text["content"])
        self.assertEqual("utf-8", text["encoding"])
        self.assertTrue(text["truncated"])
        self.assertEqual(11, text["nextOffset"])

        binary = self.service.read("u1", "workspace/proj/b.bin")
        self.assertIsNone(binary["content"])
        self.assertEqual("base64", binary["encoding"])
        self.assertEqual("/wAB", binary["contentBase64"])

        with self.assertRaises(HomeTooLargeError):
            self.service.read("u1", "workspace/a.txt", limit_bytes=17 * 1024 * 1024)
        with self.assertRaises(HomeIsDirError):
            self.service.read("u1", "workspace")
        with self.assertRaises(HomeNotFoundError):
            self.service.read("u1", "workspace/nope.txt")

    def test_read_line_slice(self):
        result = self.service.read(
            "u1", "workspace/a.txt", offset_line=2, limit_lines=1
        )
        self.assertEqual("world\n", result["content"])
        self.assertEqual(2, result["totalLines"])
        self.assertEqual(2, result["endLine"])
        self.assertFalse(result["truncated"])
        self.assertIsNone(result["nextOffsetLine"])

    def test_config_reads_env_at_call_time(self):
        with mock.patch.dict(
            os.environ,
            {
                "CUTE_HOME_ROOT": str(self.root),
                "SKILL_LIBRARY_ROOT": str(self.system_skills),
            },
        ):
            os.environ.pop("CUTE_HOME_DB_PATH", None)
            os.environ.pop("SKILL_DIR", None)
            self.assertEqual(self.root.resolve(), home_root())
            self.assertEqual(
                (self.root / ".cute" / "home.db").resolve(), home_db_path()
            )
            self.assertEqual(self.system_skills.resolve(), system_skill_root())
            config = HomeConfig.from_env()
            self.assertEqual(self.root.resolve(), config.root)

        with mock.patch.dict(
            os.environ, {"SKILL_DIR": str(self.system_skills)}, clear=False
        ):
            os.environ.pop("SKILL_LIBRARY_ROOT", None)
            self.assertEqual(self.system_skills.resolve(), system_skill_root())


if __name__ == "__main__":
    unittest.main()
