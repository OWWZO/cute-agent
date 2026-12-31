import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from import_legacy_curated_memory import apply_writes, plan_writes  # noqa: E402


class ImportLegacyTest(unittest.TestCase):
    ENTRIES = [
        {"owner_id": "u1", "scope": "user", "content": "称呼他为王",
         "create_time": "2026-12-01 10:00:00", "update_time": "2026-12-02 10:00:00"},
        {"owner_id": "u1", "scope": "curated", "content": "项目用 Maven 构建",
         "create_time": "2026-12-03 10:00:00"},
        {"owner_id": "u1", "scope": "user", "content": "已删除条目", "status": "DELETED"},
    ]

    def test_user_to_core_curated_to_topic_time_preserved(self):
        with tempfile.TemporaryDirectory() as root:
            report = apply_writes(plan_writes(self.ENTRIES), root, dry_run=False)
            with open(os.path.join(root, "u1/home/MEMORY.md"), encoding="utf-8") as f:
                core = f.read()
            with open(os.path.join(root, "u1/home/memory/topics/legacy-curated.md"),
                      encoding="utf-8") as f:
                topic = f.read()
            self.assertIn("称呼他为王", core)
            self.assertIn("first_seen=2026-12-01T10:00:00", core)
            self.assertNotIn("已删除条目", core)
            self.assertIn("项目用 Maven 构建", topic)
            self.assertEqual(report["appended"], 2)

    def test_idempotent_rerun(self):
        with tempfile.TemporaryDirectory() as root:
            apply_writes(plan_writes(self.ENTRIES), root, dry_run=False)
            again = apply_writes(plan_writes(self.ENTRIES), root, dry_run=False)
            self.assertEqual(again["appended"], 0)
            self.assertEqual(again["skipped_duplicate"], 2)


if __name__ == "__main__":
    unittest.main()
