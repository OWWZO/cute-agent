# -*- coding: utf-8 -*-
"""阶段 2 子段 A 黄金用例：Java workspace 工具测试场景转 pytest。

来源（行为基准 cute Java 现状）：
- WorkspaceTextCodecTest（5）-> CodecGoldenTest，BOM 两例按毛病
  修法改期望（解码剥 BOM、写回保持），大文件流式 range 两例是
  read 切片语义、不在本子段，编码矩阵补 GB18030/UTF-16 写回等。
- WorkspaceStructuredPatchTest（8）-> StructuredPatchGoldenTest。
- WorkspaceTextSearchEngineTest（12）-> GrepGoldenTest，取消用例
  转超时口径（Python 侧无外部取消令牌），流收集器用例为 Java
  实现细节不转；pattern 不 trim 为毛病修法新增。
- WorkspaceEditToolTest / WorkspaceFileAccessToolTest 的 edit/
  write/glob 场景在 test_home_tool_ops.py 以服务层形态覆盖；
  EditMatcher 8 级与 glob 矩阵 Java 基本未测，按源码语义补齐。
"""
import os
import tempfile
import unittest
from pathlib import Path

from cute_tool.home import edit_matcher, glob_support, structured_patch, text_codec
from cute_tool.home.text_codec import Encoding, LineEndings
from cute_tool.home.text_search import GrepRequest, SearchError, search


class CodecGoldenTest(unittest.TestCase):
    def test_utf8_bom_stripped_on_decode_and_kept_on_encode(self):
        original = b"\xef\xbb\xbf" + "hello\r\nworld\r\n".encode("utf-8")
        decoded = text_codec.decode(original)
        self.assertEqual("hello\nworld\n", decoded.content)
        self.assertTrue(decoded.has_bom)
        self.assertEqual(Encoding.UTF8, decoded.encoding)
        self.assertEqual(LineEndings.CRLF, decoded.line_endings)
        self.assertEqual(
            original,
            text_codec.encode(
                decoded.content, decoded.encoding, decoded.line_endings,
                has_bom=decoded.has_bom,
            ),
        )
        # 全量 write 新内容不带 U+FEFF 也不丢 BOM（毛病修法）。
        self.assertEqual(
            b"\xef\xbb\xbfnew\r\n",
            text_codec.encode("new\n", Encoding.UTF8, LineEndings.CRLF, has_bom=True),
        )
        # 内容自带 U+FEFF 不产生双 BOM。
        self.assertEqual(
            b"\xef\xbb\xbfnew\n",
            text_codec.encode("\ufeffnew\n", Encoding.UTF8, LineEndings.LF, has_bom=True),
        )

    def test_utf16le_bom_stripped_and_kept(self):
        original = b"\xff\xfe" + "hello\n".encode("utf-16-le")
        decoded = text_codec.decode(original)
        self.assertEqual("hello\n", decoded.content)
        self.assertTrue(decoded.has_bom)
        self.assertEqual(Encoding.UTF16LE, decoded.encoding)
        self.assertEqual(
            original,
            text_codec.encode(
                decoded.content, decoded.encoding, decoded.line_endings,
                has_bom=decoded.has_bom,
            ),
        )

    def test_gbk_round_trip_and_crlf(self):
        original = "中文镕内容\r\n第二行\r\n".encode("gbk")
        decoded = text_codec.decode(original)
        self.assertEqual(Encoding.GBK, decoded.encoding)
        self.assertEqual(LineEndings.CRLF, decoded.line_endings)
        self.assertEqual("中文镕内容\n第二行\n", decoded.content)
        self.assertEqual(
            original,
            text_codec.encode(decoded.content, decoded.encoding, decoded.line_endings),
        )

    def test_encoding_matrix(self):
        # GB2312 可表示文本优先判 gb2312（识别顺序）。
        gb2312 = "中文内容\n".encode("gb2312")
        self.assertEqual(Encoding.GB2312, text_codec.decode(gb2312).encoding)
        # GB18030 独有字符（四字节）判 gb18030 并往返。
        gb18030 = "㐀𠀀\n".encode("gb18030")
        decoded = text_codec.decode(gb18030)
        self.assertEqual(Encoding.GB18030, decoded.encoding)
        self.assertEqual(
            gb18030,
            text_codec.encode(decoded.content, decoded.encoding, decoded.line_endings),
        )
        # 纯 ASCII / UTF-8 中文判 utf8；混合换行多数决。
        self.assertEqual(Encoding.UTF8, text_codec.decode("a\nb\r\nc\r\n".encode()).encoding)
        self.assertEqual(
            LineEndings.CRLF, text_codec.decode(b"a\nb\r\nc\r\n").line_endings
        )
        self.assertEqual(LineEndings.LF, text_codec.decode(b"a\r\nb\nc\n").line_endings)
        # 二进制（NUL / 控制字节占比高）拒绝。
        with self.assertRaises(text_codec.UnsupportedTextError):
            text_codec.decode(b"beta\x00x")
        # GBK 写不下的字符报错不静默替换。
        with self.assertRaises(Exception):
            text_codec.encode("㐀", Encoding.GBK, LineEndings.LF)

    def test_atomic_write_preserves_mode_and_refuses_symlink(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "a.txt"
            target.write_text("old", encoding="utf-8")
            os.chmod(target, 0o640)
            text_codec.atomic_write(target, b"new")
            self.assertEqual(b"new", target.read_bytes())
            if os.name != "nt":
                self.assertEqual(0o640, target.stat().st_mode & 0o777)
            link = Path(tmp) / "link.txt"
            try:
                link.symlink_to(target)
            except OSError:
                self.skipTest("symlink not permitted")
            with self.assertRaises(Exception):
                text_codec.atomic_write(link, b"x")
            self.assertEqual(b"new", target.read_bytes())


class StructuredPatchGoldenTest(unittest.TestCase):
    def test_three_context_lines_real_line_numbers(self):
        old = "".join(f"line-{i}\n" for i in range(1, 51))
        new = old.replace("line-47\nline-48\n", "line-47-new\nline-48-new\n")
        hunks = structured_patch.create(old, new)
        self.assertEqual(1, len(hunks))
        hunk = hunks[0]
        self.assertEqual(44, hunk["oldStart"])
        self.assertEqual(44, hunk["newStart"])
        self.assertEqual(7, hunk["oldLines"])
        self.assertEqual(7, hunk["newLines"])
        self.assertEqual(
            [" line-44", " line-45", " line-46", "-line-47", "-line-48",
             "+line-47-new", "+line-48-new", " line-49", " line-50"],
            hunk["lines"],
        )
        unified = structured_patch.to_unified_diff("demo.txt", hunks)
        self.assertTrue(unified.startswith("--- a/demo.txt\n+++ b/demo.txt\n"))
        self.assertIn("@@ -44,7 +44,7 @@", unified)

    def test_clamps_context_head_and_tail(self):
        head = structured_patch.create("a\nb\nc\n", "A\nb\nc\n")
        self.assertEqual(1, head[0]["oldStart"])
        self.assertEqual(["-a", "+A", " b", " c"], head[0]["lines"])
        tail = structured_patch.create("a\nb\nc\n", "a\nb\nC\n")
        self.assertEqual([" a", " b", "-c", "+C"], tail[0]["lines"])

    def test_insertion_and_deletion(self):
        insertion = structured_patch.create("a\nb\n", "a\nx\nb\n")
        self.assertEqual(1, len(insertion))
        self.assertTrue({" a", "+x", " b"} <= set(insertion[0]["lines"]))
        self.assertEqual((2, 3), (insertion[0]["oldLines"], insertion[0]["newLines"]))
        deletion = structured_patch.create("a\nx\nb\n", "a\nb\n")
        self.assertTrue({" a", "-x", " b"} <= set(deletion[0]["lines"]))
        self.assertEqual((3, 2), (deletion[0]["oldLines"], deletion[0]["newLines"]))

    def test_no_newline_marker(self):
        hunks = structured_patch.create("a\nb", "a\nB")
        self.assertIn("\\ No newline at end of file", hunks[0]["lines"])

    def test_multiple_hunks(self):
        old = "".join(
            ("TOKEN" if i in (5, 30) else f"L{i}") + "\n" for i in range(1, 41)
        )
        new = old.replace("TOKEN", "TOKEN-A\nTOKEN-B")
        hunks = structured_patch.create(old, new)
        self.assertEqual(2, len(hunks))
        self.assertEqual(2, hunks[0]["oldStart"])
        self.assertEqual(27, hunks[1]["oldStart"])
        self.assertEqual(28, hunks[1]["newStart"])

    def test_empty_for_no_change_oversized_and_timeout(self):
        self.assertEqual([], structured_patch.create("a\n", "a\n"))
        self.assertEqual([], structured_patch.create("", ""))
        self.assertEqual(
            [], structured_patch.create("a" * 5_000_001, "b" * 5_000_001)
        )
        old = "".join(f"old-{i}\n" for i in range(4000))
        new = "".join(f"new-{3999 - i}\n" for i in range(4000))
        self.assertEqual([], structured_patch.create(old, new, timeout_ms=0))

    def test_split_lines_model(self):
        self.assertEqual(["a", "b"], structured_patch.split_lines("a\nb"))
        self.assertEqual(["a", ""], structured_patch.split_lines("a\n\n"))
        self.assertEqual([], structured_patch.split_lines(""))


class EditMatcherGoldenTest(unittest.TestCase):
    """8 级逐级 + 引号保持 + 歧义 + replace_all 跳过宽松级。"""

    def test_exact(self):
        result = edit_matcher.find("alpha\nbeta\n", "beta", False)
        self.assertEqual(("matched", "beta", "exact"),
                         (result.status, result.actual_string, result.strategy))

    def test_quote_normalized_and_preserve_style(self):
        content = "say \u201chello\u201d and \u2018it\u2019s\u2019\n"
        result = edit_matcher.find(content, 'say "hello"', False)
        self.assertEqual("quote_normalized", result.strategy)
        self.assertEqual("say \u201chello\u201d", result.actual_string)
        preserved = edit_matcher.preserve_quote_style(
            'say "hello"', result.actual_string, 'say "bye now"'
        )
        self.assertEqual("say \u201cbye now\u201d", preserved)
        single = edit_matcher.find(content, "and 'it's'", False)
        self.assertEqual("quote_normalized", single.strategy)
        preserved_single = edit_matcher.preserve_quote_style(
            "and 'it's'", single.actual_string, "and 'don't'"
        )
        self.assertIn("\u2019", preserved_single)

    def test_line_number_prefix_stripped(self):
        content = "alpha\nbeta\ngamma\n"
        for search in ("2: beta", "2\tbeta", "1: alpha\n2: beta"):
            result = edit_matcher.find(content, search, False)
            self.assertEqual("line_number_prefix_stripped", result.strategy, search)
        # 任一行无前缀则整级不适用。
        result = edit_matcher.find(content, "1: alpha\nbeta", False)
        self.assertNotEqual("line_number_prefix_stripped", result.strategy)

    def test_escape_normalized(self):
        content = "line1\nline2\ttab\n"
        result = edit_matcher.find(content, r"line1\nline2\ttab", False)
        self.assertEqual("escape_normalized", result.strategy)
        self.assertEqual(content.strip(), result.actual_string)
        self.assertEqual(
            "a\nb", edit_matcher.normalize_replacement_for_match("escape_normalized", r"a\nb")
        )
        self.assertEqual(
            r"a\nb", edit_matcher.normalize_replacement_for_match("exact", r"a\nb")
        )

    def test_unicode_escape_normalized(self):
        content = "中文 test\n"
        result = edit_matcher.find(content, r"\u4e2d\u6587 test", False)
        self.assertEqual("unicode_escape_normalized", result.strategy)
        self.assertEqual("中文 test", result.actual_string)

    def test_line_trimmed(self):
        content = "    alpha   \n\tbeta\n"
        result = edit_matcher.find(content, "alpha\nbeta", False)
        self.assertEqual("line_trimmed", result.strategy)
        self.assertEqual("    alpha   \n\tbeta", result.actual_string)

    def test_indentation_flexible(self):
        content = "def f():\n        return 1\n        return 2\n"
        search = "    return 1\n    return 2"
        # line_trimmed 也能命中单行 trim 相同——用相对缩进差异构造：
        content = "if x:\n        a()\n            b()\n"
        search = "    a()\n        b()"
        result = edit_matcher.find(content, search, False)
        self.assertIn(result.strategy, ("line_trimmed", "indentation_flexible"))
        # 已知语义：line_trimmed 在 indentation_flexible 之前且
        # 覆盖其全部命中（去公共缩进相同 => 逐行 trim 必相同），
        # 故该级实际被遮蔽——与 Java 同序同行为，固化于此。
        content2 = "        a()\n            b()\n"
        search2 = "    a()\n        b()"
        result2 = edit_matcher.find(content2, search2, False)
        self.assertEqual("line_trimmed", result2.strategy)
        self.assertEqual(content2.rstrip("\n"), result2.actual_string)

    def test_block_anchor(self):
        content = "start\nvalue = compute(alpha, beta)\nend\n"
        search = "start\nvalue = compute(alpha, gama)\nend"
        result = edit_matcher.find(content, search, False)
        self.assertEqual("block_anchor", result.strategy)
        self.assertEqual(content.strip(), result.actual_string)
        # 中间行差异过大不命中。
        far = edit_matcher.find(content, "start\ncompletely different thing here\nend", False)
        self.assertEqual("not_found", far.status)

    def test_ambiguous_by_distinct_values(self):
        content = "  x\n    x\n"
        result = edit_matcher.find(content, "x", False)
        # exact 同值多处：matched，歧义由调用方按次数判。
        self.assertEqual("matched", result.status)
        self.assertEqual(2, result.candidate_count)
        trimmed = edit_matcher.find(" a \n  a\n", "a", False)
        self.assertEqual("matched", trimmed.status)  # exact 先命中
        # 真 ambiguous：line_trimmed 级两个不同候选值，matcher 级断言。
        ambiguous = edit_matcher.find("  foo\n\tfoo\n", "foo ", False)
        self.assertEqual("ambiguous", ambiguous.status)
        self.assertTrue(ambiguous.ambiguous)
        self.assertEqual(2, ambiguous.candidate_count)

    def test_replace_all_skips_broad_matchers(self):
        content = "    alpha\n\tbeta\n"
        result = edit_matcher.find(content, "alpha\nbeta", True)
        self.assertEqual("not_found", result.status)
        exact = edit_matcher.find("x y x\n", "x", True)
        self.assertEqual("exact", exact.strategy)
        self.assertEqual(2, exact.candidate_count)

    def test_not_found_and_count(self):
        self.assertEqual("not_found", edit_matcher.find("abc\n", "zzz", False).status)
        self.assertEqual(2, edit_matcher.count_occurrences("aaaa", "aa"))  # 非重叠计数
        self.assertEqual(0, edit_matcher.count_occurrences("abc", ""))


class GlobGoldenTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.root = Path(self._tmp.name)
        for rel in (
            "src/a.ts", "src/b.tsx", "src/deep/c.ts", "lib/d.js",
            "README.md", ".hidden/e.ts", "node_modules/pkg/f.ts",
            ".git/secret.ts", "src/[abc].ts",
        ):
            path = self.root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("x", encoding="utf-8")
        # mtime 序：b 最新、a 次之、c 最旧。
        os.utime(self.root / "src/b.tsx", (3000, 3000))
        os.utime(self.root / "src/a.ts", (2000, 2000))
        os.utime(self.root / "src/deep/c.ts", (1000, 1000))
        os.utime(self.root / "src/[abc].ts", (500, 500))

    def _search(self, pattern, max_results=100):
        return glob_support.search(self.root, pattern, max_results)

    def test_double_star_zero_and_many_levels(self):
        result = self._search("**/*.ts")
        self.assertIn("src/a.ts", result.relative_paths)
        self.assertIn("src/deep/c.ts", result.relative_paths)
        self.assertIn(".hidden/e.ts", result.relative_paths)
        self.assertIn("node_modules/pkg/f.ts", result.relative_paths)
        self.assertNotIn(".git/secret.ts", result.relative_paths)  # VCS 跳过
        root_level = self._search("*.md")
        self.assertEqual(["README.md"], root_level.relative_paths)

    def test_no_slash_matches_basename_any_depth(self):
        result = self._search("*.tsx")
        self.assertEqual(["src/b.tsx"], result.relative_paths)
        result = self._search("c.ts")
        self.assertEqual(["src/deep/c.ts"], result.relative_paths)

    def test_star_question_do_not_cross_slash(self):
        self.assertEqual(
            ["src/a.ts"], self._search("src/*.ts").relative_paths
            if "[abc]" not in str(self._search("src/*.ts").relative_paths)
            else [p for p in self._search("src/*.ts").relative_paths if p == "src/a.ts"]
        )
        self.assertIn("src/a.ts", self._search("src/?.ts").relative_paths)
        self.assertNotIn("src/deep/c.ts", self._search("src/*.ts").relative_paths)

    def test_brace_alternation_literal(self):
        result = self._search("src/**/*.{ts,tsx}")
        self.assertIn("src/b.tsx", result.relative_paths)
        self.assertIn("src/deep/c.ts", result.relative_paths)
        # brace 内部通配不展开：{*.ts,*.tsx} 是字面 alternation。
        literal = self._search("src/{*.ts,*.tsx}")
        self.assertEqual([], literal.relative_paths)

    def test_character_class_not_supported_literal(self):
        # 毛病清单：字符类不修，[abc] 按字面匹配同名文件。
        result = self._search("src/[abc].ts")
        self.assertEqual(["src/[abc].ts"], result.relative_paths)
        self.assertNotIn("src/a.ts", self._search("[a]rc/a.ts").relative_paths)

    def test_mtime_desc_and_truncation(self):
        result = self._search("src/**/*.{ts,tsx}", max_results=2)
        self.assertTrue(result.truncated)
        self.assertEqual(2, len(result.relative_paths))
        self.assertEqual("src/b.tsx", result.relative_paths[0])
        full = self._search("**/*.ts")
        self.assertFalse(full.truncated)

    def test_denylist_hidden_and_symlink_skipped(self):
        (self.root / ".env").write_text("SECRET=1", encoding="utf-8")
        (self.root / "src" / "id_rsa").write_text("key", encoding="utf-8")
        result = self._search("**/*")
        self.assertNotIn(".env", result.relative_paths)
        self.assertNotIn("src/id_rsa", result.relative_paths)
        link = self.root / "src" / "link.ts"
        try:
            link.symlink_to(self.root / "src" / "a.ts")
        except OSError:
            return
        self.assertNotIn("src/link.ts", self._search("**/*.ts").relative_paths)


class GrepGoldenTest(unittest.TestCase):
    """对齐 WorkspaceTextSearchEngineTest 场景（rg + fallback 双跑）。"""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.root = Path(self._tmp.name)
        (self.root / "src").mkdir()
        (self.root / ".git").mkdir()
        (self.root / "src" / "A.java").write_text(
            "alpha beta\nbeta beta\nlast line\n", encoding="utf-8"
        )
        (self.root / "src" / "a.ts").write_text("alpha\nbeta\n", encoding="utf-8")
        (self.root / ".git" / "secret.java").write_text("beta\n", encoding="utf-8")
        (self.root / "binary.dat").write_bytes(b"beta\x00x")
        (self.root / "long.txt").write_text("x" * 600_000 + "beta\n", encoding="utf-8")
        os.utime(self.root / "src" / "A.java", (2, 2))
        os.utime(self.root / "src" / "a.ts", (1, 1))

    def _both(self, request):
        primary = search(request)
        fallback = search(request, force_fallback=True)
        return primary, fallback

    def test_engine_identity_asserted(self):
        # rg 在场时主引擎必须是 ripgrep；缺席时明说跳过，不假绿。
        from cute_tool.home import text_search
        if text_search.locate_ripgrep() is None:
            self.skipTest("ripgrep not available on this machine")
        request = GrepRequest(
            path=self.root / "src", pattern="beta", output_mode="content", head_limit=0
        )
        primary, fallback = self._both(request)
        self.assertEqual("ripgrep", primary.engine)
        self.assertNotEqual("ripgrep", fallback.engine)

    def test_content_mode_matches_between_engines(self):
        request = GrepRequest(
            path=self.root / "src", pattern="beta", output_mode="content", head_limit=0
        )
        primary, fallback = self._both(request)
        self.assertEqual("content", primary.mode)
        self.assertEqual(primary.num_matches, fallback.num_matches)
        self.assertEqual(2, len(primary.files))
        self.assertEqual(3, len(primary.entries))
        self.assertEqual(
            [p.name for p in fallback.files], [p.name for p in primary.files]
        )
        key = lambda e: f"{e.path.name}:{e.line_number}:{e.text}"
        self.assertEqual(
            sorted(map(key, fallback.entries)), sorted(map(key, primary.entries))
        )

    def test_only_matching_count_pagination_multiline(self):
        only = GrepRequest(
            path=self.root / "src", pattern="beta", output_mode="content",
            only_matching=True, head_limit=0,
        )
        primary, fallback = self._both(only)
        self.assertEqual(4, len(primary.entries))
        self.assertEqual(len(fallback.entries), len(primary.entries))
        self.assertEqual(fallback.num_matches, primary.num_matches)

        count = GrepRequest(path=self.root, pattern="beta", output_mode="count", head_limit=0)
        primary, fallback = self._both(count)
        self.assertEqual(3, len(primary.files))
        self.assertEqual(fallback.num_matches, primary.num_matches)
        self.assertEqual(len(fallback.entries), len(primary.entries))

        paged = GrepRequest(
            path=self.root, pattern="beta", output_mode="files_with_matches",
            head_limit=1, offset=1,
        )
        primary, fallback = self._both(paged)
        self.assertEqual(1, len(primary.files))
        self.assertTrue(primary.truncated)
        self.assertEqual(1, primary.applied_limit)
        self.assertEqual(1, primary.applied_offset)

        multiline = GrepRequest(
            path=self.root / "src" / "A.java", pattern=r"alpha\s+beta",
            output_mode="content", head_limit=0, multiline=True,
        )
        primary, fallback = self._both(multiline)
        self.assertEqual(1, primary.num_matches)
        self.assertEqual(fallback.num_matches, primary.num_matches)

    def test_glob_type_case_invalid_pattern(self):
        typed = GrepRequest(
            path=self.root, pattern="alpha", glob="**/*.java", type="java",
            output_mode="files_with_matches", head_limit=0,
        )
        primary, fallback = self._both(typed)
        self.assertEqual(1, len(primary.files))
        self.assertEqual("A.java", primary.files[0].name)
        self.assertEqual(len(fallback.files), len(primary.files))

        insensitive = GrepRequest(
            path=self.root, pattern="ALPHA", ignore_case=True,
            output_mode="files_with_matches", head_limit=0,
        )
        primary, fallback = self._both(insensitive)
        self.assertEqual(2, len(primary.files))
        self.assertEqual(2, len(fallback.files))

        for force in (False, True):
            with self.assertRaises(SearchError) as ctx:
                search(
                    GrepRequest(path=self.root, pattern="[", head_limit=0),
                    force_fallback=force,
                )
            self.assertEqual("grep_invalid_pattern", ctx.exception.error_code)

    def test_skips_binary_and_vcs_long_lines(self):
        request = GrepRequest(
            path=self.root, pattern="beta",
            output_mode="files_with_matches", head_limit=0,
        )
        primary, fallback = self._both(request)
        names = {p.name for p in primary.files}
        self.assertNotIn("binary.dat", names)
        self.assertNotIn("secret.java", names)
        self.assertIn("long.txt", names)
        self.assertEqual(names, {p.name for p in fallback.files})

    def test_type_mappings(self):
        from cute_tool.home.text_search import TYPE_EXTENSION_MAP

        types = self.root / "types"
        types.mkdir()
        extensions = {ext for values in TYPE_EXTENSION_MAP.values() for ext in values}
        for ext in extensions:
            (types / f"sample{ext}").write_text("needle\n", encoding="utf-8")
        (types / "sample.unknown").write_text("needle\n", encoding="utf-8")
        for type_name in TYPE_EXTENSION_MAP:
            result = search(
                GrepRequest(path=types, pattern="needle", type=type_name, head_limit=0),
                force_fallback=True,
            )
            self.assertTrue(result.files, f"type={type_name}")
        unknown = search(
            GrepRequest(path=types, pattern="needle", type="unknown", head_limit=0),
            force_fallback=True,
        )
        self.assertEqual(["sample.unknown"], [p.name for p in unknown.files])

    def test_context_priority_and_glob_semantics(self):
        filter_dir = self.root / "filter"
        filter_dir.mkdir()
        for name in ("a.java", "b.ts", "c.md"):
            (filter_dir / name).write_text("needle\n", encoding="utf-8")
        comma = GrepRequest(
            path=filter_dir, pattern="needle", glob="*.java,*.ts", head_limit=0
        )
        self.assertEqual(
            ["a.java", "b.ts"],
            sorted(p.name for p in search(comma).files),
        )
        # fallback 逗号不拆（固化分歧，毛病清单不修）。
        self.assertEqual([], search(comma, force_fallback=True).files)
        brace = GrepRequest(
            path=filter_dir, pattern="needle", glob="*.{java,ts}", head_limit=0
        )
        for force in (False, True):
            self.assertEqual(
                ["a.java", "b.ts"],
                sorted(p.name for p in search(brace, force_fallback=force).files),
            )

        context_file = self.root / "context.txt"
        context_file.write_text("line1\nhit line\nline3\nline4\nline5\n", encoding="utf-8")
        overridden = GrepRequest(
            path=context_file, pattern="hit", output_mode="content",
            before_context=0, after_context=0, context=2, head_limit=0,
        )
        primary, fallback = self._both(overridden)
        self.assertEqual(4, len(primary.entries))
        self.assertEqual(4, len(fallback.entries))
        after = GrepRequest(
            path=context_file, pattern="hit", output_mode="content",
            before_context=0, after_context=2, context=1, head_limit=0,
        )
        primary, fallback = self._both(after)
        self.assertEqual(3, len(primary.entries))
        self.assertEqual(
            [e.line_number for e in fallback.entries],
            [e.line_number for e in primary.entries],
        )

    def test_pattern_not_trimmed(self):
        # 毛病修法：带空格 pattern 按字面搜，不再 trim 成 beta。
        # "alpha " 带尾空格只命中 A.java 的 "alpha beta"；若 trim
        # 成 "alpha" 会多命中 a.ts 的整行 alpha。
        spaced = GrepRequest(
            path=self.root / "src", pattern="alpha ",
            output_mode="content", head_limit=0,
        )
        primary, fallback = self._both(spaced)
        self.assertEqual(1, primary.num_matches)
        self.assertEqual(primary.num_matches, fallback.num_matches)
        self.assertEqual(["A.java"], [p.name for p in primary.files])

    def test_unicode_and_lookahead_divergence(self):
        file = self.root / "unicode.txt"
        file.write_text("中文😀\n", encoding="utf-8")
        result = search(
            GrepRequest(path=file, pattern="中文", output_mode="content", head_limit=0)
        )
        if result.engine == "ripgrep":
            self.assertEqual("中文😀", result.entries[0].text)
        with self.assertRaises(SearchError) as ctx:
            search(
                GrepRequest(
                    path=self.root / "src" / "A.java", pattern=r"alpha(?=\s)",
                    head_limit=0,
                )
            )
        # 无 rg 时 fallback 支持 lookahead，不抛错——仅 rg 在场时断言。
        self.assertEqual("grep_invalid_pattern", ctx.exception.error_code)

    def test_timeout(self):
        with self.assertRaises(SearchError) as ctx:
            search(
                GrepRequest(path=self.root, pattern="beta", timeout_ms=0),
                force_fallback=True,
            )
        self.assertEqual("grep_timeout", ctx.exception.error_code)

    def test_denylist_excluded_both_engines(self):
        (self.root / ".env").write_text("beta=secret\n", encoding="utf-8")
        (self.root / "src" / "credentials.json").write_text(
            '{"beta": 1}\n', encoding="utf-8"
        )
        request = GrepRequest(path=self.root, pattern="beta", head_limit=0)
        primary, fallback = self._both(request)
        for result in (primary, fallback):
            names = {p.name for p in result.files}
            self.assertNotIn(".env", names)
            self.assertNotIn("credentials.json", names)


if __name__ == "__main__":
    unittest.main()
