# -*- coding: utf-8 -*-
"""Home write/edit/glob/grep 服务层：CAS、幂等、记账、denylist。

场景对齐 Java WorkspaceEditToolTest / WorkspaceFileAccessToolTest
的 edit/write/glob/grep 部分（read-before-edit 的会话已读状态在
Java 协议面，这里以 if-match 版本令牌形态覆盖 stale 语义）。
"""
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from cute_tool.home import HomeConflictError, HomeError, HomeSemanticError, HomeService
from cute_tool.home.config import HomeConfig
from cute_tool.home.paths import HomeResolver
from cute_tool.home.service import HomeService as _Svc
from cute_tool.home.store import HomeStore


class HomeToolOpsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        base = Path(self._tmp.name)
        self.root = base / "home-data"
        self.home = self.root / "u1" / "home"
        (self.home / "workspace").mkdir(parents=True)
        self.system_skills = base / "runtime-skills"
        (self.system_skills / "demo").mkdir(parents=True)
        (self.system_skills / "demo" / "SKILL.md").write_text("# demo", encoding="utf-8")
        config = HomeConfig(
            root=self.root,
            db_path=self.root / ".cute" / "home.db",
            system_skill_root=self.system_skills,
        )
        self.service = HomeService(
            HomeResolver.from_config(config), HomeStore(config.db_path)
        )
        self.addCleanup(self.service.close)

    def _write_file(self, rel, data):
        path = self.home / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(data, bytes):
            path.write_bytes(data)
        else:
            path.write_text(data, encoding="utf-8")
        return path

    # ---- write ---------------------------------------------------
    def test_write_create_update_and_accounting(self):
        created = self.service.write(
            "u1", "workspace/a.txt", content="hello\n", session_id="s1"
        )
        self.assertEqual("create", created["type"])
        self.assertIsNone(created["originalFile"])
        self.assertEqual([], created["structuredPatch"])
        self.assertEqual(1, created["version"])
        self.assertEqual(1, created["homeVersion"])
        self.assertTrue(created["hash"])

        updated = self.service.write(
            "u1", "workspace/a.txt", content="hello2\n", if_match=created["version"]
        )
        self.assertEqual("update", updated["type"])
        self.assertEqual("hello\n", updated["originalFile"])
        self.assertEqual(2, updated["version"])
        self.assertEqual(2, self.service.home_version("u1"))
        stat = self.service.stat("u1", "workspace/a.txt")
        self.assertEqual(updated["version"], stat["version"])
        self.assertEqual(updated["hash"], stat["hash"])
        changes = self.service.store.changes_since("u1", 0)
        self.assertEqual(["upsert", "upsert"], [c["op"] for c in changes])
        self.assertEqual("s1", changes[0]["source_session_id"])

    def test_write_conflict_no_blind_retry(self):
        created = self.service.write("u1", "workspace/a.txt", content="v1\n")
        self.service.write("u1", "workspace/a.txt", content="v2\n")
        with self.assertRaises(HomeConflictError) as ctx:
            self.service.write(
                "u1", "workspace/a.txt", content="v3\n",
                if_match=created["version"],
            )
        self.assertEqual(409, ctx.exception.status_code)
        self.assertEqual("HOME_VERSION_CONFLICT", ctx.exception.error_code)
        self.assertEqual(2, ctx.exception.details["currentVersion"])
        self.assertEqual(
            "v2\n", (self.home / "workspace/a.txt").read_text(encoding="utf-8")
        )
        # create-only（ifMatch=0）对已存在文件冲突。
        with self.assertRaises(HomeConflictError):
            self.service.write(
                "u1", "workspace/a.txt", content="x\n", if_match=0
            )

    def test_write_preserves_encoding_endings_and_bom(self):
        bom = b"\xef\xbb\xbf"
        self._write_file("workspace/bom.txt", bom + "old\r\n".encode())
        result = self.service.write("u1", "workspace/bom.txt", content="new\n")
        self.assertTrue(result["hasBom"])
        self.assertEqual(
            bom + "new\r\n".encode(),
            (self.home / "workspace/bom.txt").read_bytes(),
        )
        gbk = "中文镕\r\n".encode("gbk")
        self._write_file("workspace/gbk.txt", gbk)
        result = self.service.write("u1", "workspace/gbk.txt", content="中文镕二\n")
        self.assertEqual("gbk", result["encoding"])
        self.assertEqual(
            "中文镕二\r\n".encode("gbk"),
            (self.home / "workspace/gbk.txt").read_bytes(),
        )

    def test_write_rejections(self):
        self._write_file("workspace/dir/x.txt", "x")
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.write("u1", "workspace/dir", content="x")
        self.assertEqual("write_path_is_directory", ctx.exception.error_code)
        self._write_file("workspace/bin.dat", b"a\x00b")
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.write("u1", "workspace/bin.dat", content="x")
        self.assertEqual("write_unsupported_encoding", ctx.exception.error_code)
        with self.assertRaises(HomeError) as ctx:
            self.service.write("u1", "workspace/.env", content="SECRET=1")
        self.assertEqual("HOME_PATH_INVALID", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.write("u1", "skills/demo/SKILL.md", content="hack")
        self.assertEqual("HOME_READONLY", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.write("u1", "workspace/a.txt", content=None)
        self.assertEqual("write_content_required", ctx.exception.error_code)

    def test_write_idempotency_replay(self):
        first = self.service.write(
            "u1", "workspace/a.txt", content="v1\n", idempotency_key="k1"
        )
        replay = self.service.write(
            "u1", "workspace/a.txt", content="v1\n", idempotency_key="k1"
        )
        self.assertTrue(replay["idempotentReplay"])
        self.assertEqual(first["version"], replay["version"])
        self.assertEqual(1, self.service.home_version("u1"))  # 不重复记账
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.write(
                "u1", "workspace/other.txt", content="x", idempotency_key="k1"
            )
        self.assertEqual("HOME_IDEMPOTENCY_CONFLICT", ctx.exception.error_code)

    # ---- edit ----------------------------------------------------
    def test_edit_unique_replace_all_and_errors(self):
        self._write_file("workspace/demo.txt", "alpha\nbeta\ngamma\n")
        result = self.service.edit(
            "u1", "workspace/demo.txt", old_string="beta", new_string="BETA"
        )
        self.assertEqual("beta", result["oldString"])
        self.assertEqual("alpha\nbeta\ngamma\n", result["originalFile"])
        self.assertEqual("exact", result["matchStrategy"])
        self.assertEqual(
            "alpha\nBETA\ngamma\n",
            (self.home / "workspace/demo.txt").read_text(encoding="utf-8"),
        )
        self.assertEqual(1, len(result["structuredPatch"]))

        self._write_file("workspace/x.txt", "x y x\n")
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit("u1", "workspace/x.txt", old_string="x", new_string="z")
        self.assertEqual("AMBIGUOUS_REPLACE", ctx.exception.error_code)
        replaced = self.service.edit(
            "u1", "workspace/x.txt", old_string="x", new_string="z", replace_all=True
        )
        self.assertTrue(replaced["replaceAll"])
        self.assertEqual(
            "z y z\n", (self.home / "workspace/x.txt").read_text(encoding="utf-8")
        )
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/x.txt", old_string="not-exist", new_string="q"
            )
        self.assertEqual("OLD_STRING_NOT_FOUND", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/nope.txt", old_string="a", new_string="b"
            )
        self.assertEqual("FILE_NOT_EXIST", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/x.txt", old_string="z", new_string="z"
            )
        self.assertEqual("edit_no_change", ctx.exception.error_code)

    def test_edit_create_and_whitespace_and_delete_line(self):
        created = self.service.edit(
            "u1", "workspace/new.txt", old_string="", new_string="fresh\n"
        )
        self.assertEqual("", created["originalFile"])
        self.assertEqual(
            "fresh\n", (self.home / "workspace/new.txt").read_text(encoding="utf-8")
        )
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/new.txt", old_string="", new_string="again\n"
            )
        self.assertEqual("FILE_EXISTS_NO_OLD_STRING", ctx.exception.error_code)
        self._write_file("workspace/ws.txt", "  \n")
        self.service.edit("u1", "workspace/ws.txt", old_string="", new_string="filled\n")
        self.assertEqual(
            "filled\n", (self.home / "workspace/ws.txt").read_text(encoding="utf-8")
        )
        # 删除连尾随换行。
        self._write_file("workspace/del.txt", "a\nb\nc\n")
        self.service.edit("u1", "workspace/del.txt", old_string="b", new_string="")
        self.assertEqual(
            "a\nc\n", (self.home / "workspace/del.txt").read_text(encoding="utf-8")
        )

    def test_edit_preserves_bom_crlf_and_quote_style(self):
        bom = b"\xef\xbb\xbf"
        self._write_file("workspace/bom.txt", bom + "alpha\r\nbeta\r\n".encode())
        self.service.edit(
            "u1", "workspace/bom.txt", old_string="beta", new_string="BETA"
        )
        self.assertEqual(
            bom + "alpha\r\nBETA\r\n".encode(),
            (self.home / "workspace/bom.txt").read_bytes(),
        )
        self._write_file(
            "workspace/q.txt", "say \u201chello\u201d\n".encode("utf-8")
        )
        result = self.service.edit(
            "u1", "workspace/q.txt",
            old_string='say "hello"', new_string='say "bye"',
        )
        self.assertEqual("quote_normalized", result["matchStrategy"])
        self.assertEqual(
            "say \u201cbye\u201d\n",
            (self.home / "workspace/q.txt").read_text(encoding="utf-8"),
        )

    def test_edit_cas_reapply_on_version_conflict(self):
        created = self.service.write(
            "u1", "workspace/a.txt", content="alpha\nbeta\n"
        )
        # 另一会话先改了文件（版本推进），旧 ifMatch 编辑应重读重应用。
        self.service.edit(
            "u1", "workspace/a.txt", old_string="alpha", new_string="ALPHA"
        )
        result = self.service.edit(
            "u1", "workspace/a.txt", old_string="beta", new_string="BETA",
            if_match=created["version"],
        )
        self.assertTrue(result["casRetried"])
        self.assertEqual(
            "ALPHA\nBETA\n",
            (self.home / "workspace/a.txt").read_text(encoding="utf-8"),
        )
        # 重应用时 old_string 已不存在：如实报 not found，不覆盖。
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/a.txt", old_string="beta", new_string="X",
                if_match=created["version"],
            )
        self.assertEqual("OLD_STRING_NOT_FOUND", ctx.exception.error_code)
        self.assertTrue(ctx.exception.details["casRetried"])

    def test_edit_conflict_copy_after_repeated_races(self):
        self._write_file("workspace/a.txt", "alpha\n")
        with patch.object(_Svc, "_unchanged", return_value=False):
            with self.assertRaises(HomeConflictError) as ctx:
                self.service.edit(
                    "u1", "workspace/a.txt", old_string="alpha", new_string="ALPHA"
                )
        self.assertEqual(3, ctx.exception.details["attempts"])
        conflict_path = ctx.exception.details["conflictPath"]
        self.assertIn(".conflict-", conflict_path)
        self.assertEqual(
            "ALPHA\n", (self.home / conflict_path).read_text(encoding="utf-8")
        )
        self.assertEqual(
            "alpha\n", (self.home / "workspace/a.txt").read_text(encoding="utf-8")
        )

    def test_edit_idempotency_and_ipynb_and_symlink(self):
        self._write_file("workspace/a.txt", "alpha\n")
        first = self.service.edit(
            "u1", "workspace/a.txt", old_string="alpha", new_string="ALPHA",
            idempotency_key="e1",
        )
        replay = self.service.edit(
            "u1", "workspace/a.txt", old_string="alpha", new_string="ALPHA",
            idempotency_key="e1",
        )
        self.assertTrue(replay["idempotentReplay"])
        self.assertEqual(first["version"], replay["version"])
        self._write_file("workspace/nb.ipynb", "{}\n")
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/nb.ipynb", old_string="{}", new_string="[]"
            )
        self.assertEqual("NOTEBOOK_FILE", ctx.exception.error_code)
        link = self.home / "workspace" / "link.txt"
        try:
            link.symlink_to(self.home / "workspace" / "a.txt")
        except OSError:
            return
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/link.txt", old_string="ALPHA", new_string="x"
            )
        self.assertEqual("edit_symlink_refused", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.write("u1", "workspace/link.txt", content="x")
        self.assertEqual("write_symlink_refused", ctx.exception.error_code)

    # ---- glob / grep ---------------------------------------------
    def test_glob_service(self):
        for rel in ("workspace/src/a.ts", "workspace/src/b.tsx",
                    "workspace/.git/secret.ts", "workspace/.env"):
            self._write_file(rel, "x")
        result = self.service.glob("u1", "**/*.{ts,tsx}", "workspace")
        self.assertEqual(
            {"workspace/src/a.ts", "workspace/src/b.tsx"},
            set(result["filenames"]),
        )
        self.assertFalse(result["truncated"])
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.glob("u1", "  ", "workspace")
        self.assertEqual("glob_invalid_pattern", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.glob("u1", "*.ts", "workspace/src/a.ts")
        self.assertEqual("glob_invalid_path", ctx.exception.error_code)

    def test_grep_service_modes_and_no_trim(self):
        self._write_file("workspace/A.java", "alpha beta\nbeta beta\n")
        self._write_file("workspace/a.ts", "alpha\nbeta\n")
        self._write_file("workspace/.env", "beta=secret\n")
        files = self.service.grep("u1", "beta", "workspace")
        self.assertEqual(
            {"workspace/A.java", "workspace/a.ts"}, set(files["filenames"])
        )
        content = self.service.grep(
            "u1", "beta", "workspace", output_mode="content", head_limit=0
        )
        self.assertIn("workspace/A.java:1:alpha beta", content["content"])
        self.assertEqual(3, content["numLines"])
        count = self.service.grep(
            "u1", "beta", "workspace", output_mode="count", head_limit=0
        )
        self.assertIn("workspace/A.java:2", count["content"])
        spaced = self.service.grep(
            "u1", "alpha ", "workspace", output_mode="content", head_limit=0
        )
        self.assertEqual(1, spaced["numMatches"])
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.grep("u1", "", "workspace")
        self.assertEqual("grep_invalid_pattern", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.grep("u1", "beta", "workspace", output_mode="bogus")
        self.assertEqual("grep_invalid_pattern", ctx.exception.error_code)
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.grep("u1", "beta", "workspace/missing")
        self.assertEqual("grep_invalid_path", ctx.exception.error_code)
        self.assertNotIn(str(self.home), ctx.exception.message)


    # ---- stale 漏检修复（阶段2验收） ------------------------------
    def test_read_indexes_unindexed_file_and_external_change_stale_write(self):
        # 存量文件未索引：read 必须建版，后续 write 才有 CAS 基线。
        self._write_file("workspace/legacy.txt", "v1\n")
        read = self.service.read("u1", "workspace/legacy.txt", offset_line=1, limit_lines=10)
        self.assertIsNotNone(read["version"])
        self.assertTrue(read["hash"])
        # 外部编辑器改文件（不经 Home API、不推进 version）。
        self._write_file("workspace/legacy.txt", "v2-external\n")
        with self.assertRaises(HomeConflictError):
            self.service.write(
                "u1", "workspace/legacy.txt", content="v3\n",
                if_match=read["version"],
            )
        self.assertEqual(
            "v2-external\n",
            (self.home / "workspace/legacy.txt").read_text(encoding="utf-8"),
        )

    def test_external_change_edit_reapplies_on_new_content(self):
        self._write_file("workspace/legacy.txt", "alpha\nbeta\n")
        read = self.service.read("u1", "workspace/legacy.txt", offset_line=1, limit_lines=10)
        self._write_file("workspace/legacy.txt", "alpha\nbeta\ngamma\n")
        result = self.service.edit(
            "u1", "workspace/legacy.txt",
            old_string="beta", new_string="BETA", if_match=read["version"],
        )
        self.assertTrue(result["casRetried"])
        self.assertEqual(
            "alpha\nBETA\ngamma\n",
            (self.home / "workspace/legacy.txt").read_text(encoding="utf-8"),
        )

    def test_external_change_edit_old_string_gone_not_overwritten(self):
        # 定性钉死：旧 ifMatch 的 edit 成功不是漏检，是 by-design
        # 重读重应用（casRetried 标记）；外部改动把 old_string
        # 改没时如实报 not found，外部内容原样保留、不被覆盖。
        self._write_file("workspace/legacy.txt", "alpha\nbeta\n")
        read = self.service.read("u1", "workspace/legacy.txt", offset_line=1, limit_lines=10)
        self._write_file("workspace/legacy.txt", "alpha\ngamma-external\n")
        with self.assertRaises(HomeSemanticError) as ctx:
            self.service.edit(
                "u1", "workspace/legacy.txt",
                old_string="beta", new_string="BETA", if_match=read["version"],
            )
        self.assertEqual("OLD_STRING_NOT_FOUND", ctx.exception.error_code)
        self.assertTrue(ctx.exception.details["casRetried"])
        self.assertEqual(
            "alpha\ngamma-external\n",
            (self.home / "workspace/legacy.txt").read_text(encoding="utf-8"),
        )

    def test_unindexed_positive_if_match_conflicts(self):
        self._write_file("workspace/legacy.txt", "v1\n")
        with self.assertRaises(HomeConflictError):
            self.service.write(
                "u1", "workspace/legacy.txt", content="v2\n", if_match=1,
            )

    # ---- read 编码/BOM 闭环（阶段2验收） --------------------------
    def test_read_lines_gbk_and_utf16le_large(self):
        gbk = ("中文行\n" * 5).encode("gbk")
        self._write_file("workspace/gbk.txt", gbk)
        read = self.service.read("u1", "workspace/gbk.txt", offset_line=2, limit_lines=2)
        self.assertEqual("中文行\n中文行\n", read["content"])
        self.assertNotIn("\ufffd", read["content"])
        utf16 = b"\xff\xfe" + "first\nsecond\nthird\n".encode("utf-16-le")
        self._write_file("workspace/utf16.txt", utf16)
        read = self.service.read("u1", "workspace/utf16.txt", offset_line=1, limit_lines=2)
        self.assertEqual("first\nsecond\n", read["content"])
        self.assertNotIn("\x00", read["content"])
        self.assertNotIn("\ufeff", read["content"])

    def test_read_bytes_gbk_decodes_and_edit_preserves_encoding(self):
        # 字节模式 read（无行参数）须与 edit 同口径解码 GBK，
        # 不能回 content=None/encoding=base64 让上层当二进制。
        self._write_file("workspace/gbk.txt", "中文镕\r\n第二行\r\n".encode("gbk"))
        read = self.service.read("u1", "workspace/gbk.txt")
        self.assertEqual("中文镕\r\n第二行\r\n", read["content"])
        self.assertEqual("gbk", read["encoding"])
        self.assertIsNone(read["contentBase64"])
        # 写回保持原编码与 CRLF。
        result = self.service.edit(
            "u1", "workspace/gbk.txt",
            old_string="第二行", new_string="第三行", if_match=read["version"],
        )
        self.assertEqual("gbk", result["encoding"])
        self.assertEqual(
            "中文镕\r\n第三行\r\n".encode("gbk"),
            (self.home / "workspace/gbk.txt").read_bytes(),
        )
    def test_read_strips_bom_so_first_line_exact_matches(self):
        self._write_file("workspace/bom.txt", b"\xef\xbb\xbf" + "hello\nworld\n".encode())
        read = self.service.read("u1", "workspace/bom.txt", offset_line=1, limit_lines=10)
        self.assertFalse(read["content"].startswith("\ufeff"))
        first_line = read["content"].splitlines()[0]
        result = self.service.edit(
            "u1", "workspace/bom.txt",
            old_string=first_line, new_string="HELLO", if_match=read["version"],
        )
        self.assertEqual("exact", result["matchStrategy"])
        raw = (self.home / "workspace/bom.txt").read_bytes()
        self.assertTrue(raw.startswith(b"\xef\xbb\xbf"))  # BOM 写回保持


if __name__ == "__main__":
    unittest.main()
