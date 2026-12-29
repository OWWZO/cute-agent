# -*- coding: utf-8 -*-
import asyncio
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from cute_tool.db.file_table_op import (
    FileDB,
    FileInfoOp,
    _allowed_local_file_roots,
    _is_path_under_allowed_root,
    normalize_stored_file_name,
    normalize_stored_relative_path,
)
from cute_tool.util.file_name import normalize_report_file_name
from cute_tool.model.protocal import get_file_id


class FileNameSafetyTest(unittest.TestCase):
    def test_should_sanitize_long_windows_file_name_before_writing(self):
        raw_name = (
            "researchandcompare<>multi-agent:collaboration/architectures?"
            "decision_framework" * 12 + ".txt"
        )

        with tempfile.TemporaryDirectory(prefix="file-name-safety-") as temp_dir:
            with patch.object(FileDB, "_work_dir", temp_dir):
                saved_path = asyncio.run(FileDB.save(raw_name, "content", "session-1"))

            saved_name = Path(saved_path).name
            self.assertTrue(Path(saved_path).is_file())
            self.assertLessEqual(len(saved_name), 120)
            self.assertEqual(".txt", Path(saved_name).suffix)
            self.assertFalse(any(char in saved_name for char in '<>:"/\\|?*'))

    def test_should_reject_empty_file_name(self):
        with self.assertRaises(ValueError):
            normalize_stored_file_name("   ")

    def test_should_limit_utf8_file_name_bytes_without_cutting_a_character(self):
        normalized = normalize_stored_file_name("测" * 120 + ".txt")

        self.assertLessEqual(len(normalized.encode("utf-8")), 240)
        self.assertTrue(normalized.endswith(".txt"))
        normalized.encode("utf-8").decode("utf-8")

    def test_should_apply_deepsearch_report_name_limit(self):
        self.assertEqual(
            "数据分析报告.md",
            normalize_report_file_name("测" * 40, "数据分析报告.md"),
        )
        self.assertEqual(
            "a_b.md",
            normalize_report_file_name("a/b", "数据分析报告.md"),
        )

    def test_should_keep_relative_directories(self):
        self.assertEqual(
            "site/css/style.css",
            normalize_stored_relative_path("./site/css/style.css"),
        )
        self.assertNotEqual(
            get_file_id("session-1", normalize_stored_relative_path("a/style.css")),
            get_file_id("session-1", normalize_stored_relative_path("b/style.css")),
        )

    def test_should_reject_relative_path_escape(self):
        with self.assertRaises(ValueError):
            normalize_stored_relative_path("../secret.txt")

    def test_should_reject_absolute_and_unc_relative_paths(self):
        for value in ("/tmp/secret.txt", "C:/secret.txt", "//server/share/secret.txt"):
            with self.subTest(value=value):
                with self.assertRaises(ValueError):
                    normalize_stored_relative_path(value)

    def test_should_reject_parent_directory_as_storage_scope(self):
        with tempfile.TemporaryDirectory(prefix="file-scope-safety-") as temp_dir:
            with patch.object(FileDB, "_work_dir", temp_dir):
                with self.assertRaises(ValueError):
                    asyncio.run(FileDB.save("report.txt", "content", ".."))
                with self.assertRaises(ValueError):
                    asyncio.run(FileDB.save("report.txt", "content", "../escape"))

    def test_should_store_missing_scope_directly_in_work_dir(self):
        with tempfile.TemporaryDirectory(prefix="file-scope-safety-") as temp_dir:
            with patch.object(FileDB, "_work_dir", temp_dir):
                saved_path = asyncio.run(FileDB.save("report.txt", "content", None))

            self.assertEqual(Path(temp_dir), Path(saved_path).parent)
            self.assertFalse((Path(temp_dir) / "None").exists())


class HomeRegisterRootTest(unittest.TestCase):
    """共享 Home 产物登记：CUTE_HOME_ROOT 必须在 register 允许根内。"""

    def test_home_root_in_allowed_roots_and_register_succeeds(self):
        with tempfile.TemporaryDirectory(prefix="home-register-") as temp_dir:
            home_file = Path(temp_dir) / "u1" / "home" / "workspace" / "report.md"
            home_file.parent.mkdir(parents=True)
            home_file.write_text("# report", encoding="utf-8")
            with patch.dict(os.environ, {"CUTE_HOME_ROOT": temp_dir}):
                roots = _allowed_local_file_roots()
                self.assertIn(os.path.realpath(temp_dir), roots)
                self.assertTrue(_is_path_under_allowed_root(str(home_file)))
                from cute_tool.util.file_util import _local_file_storage_roots

                self.assertIn(
                    Path(temp_dir).resolve(), _local_file_storage_roots()
                )
                captured = {}

                async def fake_add(file_info):
                    captured["file_info"] = file_info
                    return file_info

                with patch.object(FileInfoOp, "add", side_effect=fake_add):
                    info = asyncio.run(
                        FileInfoOp.add_by_existing_path(
                            filename="workspace/report.md",
                            local_path=str(home_file),
                            file_id="fid-1",
                            request_id="session-1",
                        )
                    )
                self.assertEqual(str(home_file.resolve()), info.file_path)
                self.assertEqual(len("# report"), info.file_size)


if __name__ == "__main__":
    unittest.main()
