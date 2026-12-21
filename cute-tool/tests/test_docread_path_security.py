# -*- coding: utf-8 -*-
import unittest
import tempfile
from pathlib import Path

from cute_tool.tool.docread.service import (
    _safe_segment,
    resolve_input_path,
)


class DocreadPathSecurityTest(unittest.TestCase):
    def test_existing_absolute_path_outside_roots_should_be_rejected(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            outside = Path(temp_dir) / "outside.txt"
            outside.write_text("secret", encoding="utf-8")
            with self.assertRaises(FileNotFoundError):
                resolve_input_path(
                    str(outside), request_id="session-path-security"
                )

    def test_request_id_dot_dot_should_not_be_a_safe_segment(self):
        with self.assertRaises(ValueError):
            _safe_segment("..")


if __name__ == "__main__":
    unittest.main()
