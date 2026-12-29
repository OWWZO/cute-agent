# -*- coding: utf-8 -*-
"""全 Home 同步范围谓词回归（阶段 4 步骤 1）。

黑名单 = 密钥 denylist ∪ 依赖 ∪ 编译产物 ∪ .cute 临时区 ∪
执行瞬态源；.cute/artifacts 与一般隐藏文件放行。远端注入源码
与本地谓词对同一语料双跑，防两边语义漂移。
"""
import json
import unittest

from cute_tool.home.sync_scope import (
    is_syncable,
    is_syncable_dir,
    remote_predicate_source,
    sync_scope_constants,
)

SYNCABLE = (
    "a.txt",
    "workspace/proj/main.py",
    ".hidden",
    ".config/app/settings.json",
    ".cute/artifacts/tool/shot.png",
    ".cute/artifacts/nested/deep.bin",
    "skills/demo/SKILL.md",
    "workspace/.cute/tmp/note.txt",  # .cute 临时区只锚定 Home 根
    "dist-notes/readme.md",
    "build123/output.txt",
    "my-node_modules.txt",
    "venv-notes.md",
    "targeting/plan.md",
)

NOT_SYNCABLE = (
    # 密钥类（denylist 并集）
    ".env",
    "workspace/.env.local",
    "workspace/cert.pem",
    "workspace/private.key",
    "workspace/my-secret.txt",
    ".ssh/id_rsa",
    ".aws/credentials",
    ".gnupg/gpg.conf",
    # 依赖（任意层级）
    "node_modules/react/index.js",
    "workspace/node_modules/react/index.js",
    ".venv/lib/python3.11/site.py",
    "workspace/.venv/pyvenv.cfg",
    "venv/bin/python",
    "a/b/venv/lib/x.py",
    # 编译/构建产物（任意层级）
    "target/classes/Main.class",
    "workspace/target/app.jar",
    "__pycache__/mod.cpython-311.pyc",
    "pkg/__pycache__/mod.pyc",
    ".git/config",
    "workspace/.git/HEAD",
    ".cache/pip/wheel.bin",
    ".pytest_cache/v/cache/lastfailed",
    ".mypy_cache/3.11/mod.json",
    "dist/bundle.js",
    "workspace/dist/bundle.js",
    "build/output.o",
    "workspace/build/output.o",
    # Home 根 .cute 临时区
    ".cute/tmp/scratch.txt",
    ".cute/trash/old.txt",
    ".cute/worktrees/wt1/file.txt",
    # 执行瞬态源（任意层级）
    "__last_source__.py",
    "workspace/__last_source__.py",
    "__code_execution__.py",
    "workspace/__code_execution__.py",
    # 大小写与 Windows 绕过形态
    "NODE_MODULES/react/index.js",
    "Node_Modules/react/index.js",
    ".CUTE/TMP/scratch.txt",
    "node_modules./react/index.js",
    "workspace/.env:ads",
    "__LAST_SOURCE__.PY",
    # 非法/根
    "",
    ".",
    "../escape.txt",
    "a/../../escape.txt",
)


class HomeSyncScopeTest(unittest.TestCase):
    def test_syncable_paths(self):
        for path in SYNCABLE:
            with self.subTest(path=path):
                self.assertTrue(is_syncable(path), path)

    def test_blocked_paths(self):
        for path in NOT_SYNCABLE:
            with self.subTest(path=path):
                self.assertFalse(is_syncable(path), path)

    def test_dir_pruning(self):
        # 根与 .cute 本身要进入（artifacts 在里面）。
        for path in ("", ".", ".cute", ".cute/artifacts", "workspace",
                     ".hidden-dir", ".config"):
            with self.subTest(path=path):
                self.assertTrue(is_syncable_dir(path), path)
        for path in (
            ".cute/tmp",
            ".cute/trash",
            ".cute/worktrees",
            "node_modules",
            "workspace/node_modules",
            ".venv",
            ".git",
            "dist",
            "build",
            ".ssh",
            "../outside",
        ):
            with self.subTest(path=path):
                self.assertFalse(is_syncable_dir(path), path)

    def test_dir_pruning_consistent_with_files(self):
        # 被剪目录的子树文件全部不可同步；可进入目录不保证文件可同步
        # （.cute 可进，但 .cute/tmp/x 不可），只断言剪枝方向。
        for directory in (".cute/tmp", "node_modules", "a/.venv", ".ssh"):
            self.assertFalse(is_syncable_dir(directory))
            self.assertFalse(is_syncable(directory + "/child.txt"))

    def test_constants_json_serializable(self):
        constants = sync_scope_constants()
        round_tripped = json.loads(json.dumps(constants))
        self.assertEqual(constants, round_tripped)
        self.assertIn("node_modules", constants["skip_dir_names"])
        self.assertIn(".env*", constants["denied_name_patterns"])
        self.assertIn([".cute", "tmp"], constants["cute_skip_prefixes"])

    def test_remote_predicate_parity(self):
        namespace: dict = {}
        exec(remote_predicate_source(), namespace)
        remote_file = namespace["is_syncable_rel"]
        remote_dir = namespace["is_syncable_dir_rel"]
        corpus = SYNCABLE + NOT_SYNCABLE + (
            ".cute",
            ".cute/artifacts",
            ".cute/tmp",
            "workspace",
            "a\\b\\c.txt",
            "node_modules\\react\\index.js",
        )
        for path in corpus:
            with self.subTest(path=path):
                self.assertEqual(is_syncable(path), remote_file(path), path)
                self.assertEqual(
                    is_syncable_dir(path), remote_dir(path), path
                )


if __name__ == "__main__":
    unittest.main()
