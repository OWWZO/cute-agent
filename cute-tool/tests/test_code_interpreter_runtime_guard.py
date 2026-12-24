# -*- coding: utf-8 -*-
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import pandas as pd

from cute_tool.tool.code_interpreter_policy import (
    CodeExecutionPermissionError,
    build_permission_policy,
)
from cute_tool.tool.code_interpreter_runtime_guard import activate_runtime_io_guard


class CodeInterpreterRuntimeGuardTest(unittest.TestCase):
    def setUp(self):
        # 这些用例验证 guard 本身行为，显式开启运行时双检避免默认值干扰。
        self.env_patcher = patch.dict(
            os.environ,
            {
                "CODE_INTERPRETER_ENABLE_PRE_EXECUTION_VALIDATION": "true",
                "CODE_INTERPRETER_ENABLE_PATH_SANDBOX": "true",
                "CODE_INTERPRETER_ENABLE_RUNTIME_DOUBLE_CHECK": "true",
            },
            clear=False,
        )
        self.env_patcher.start()
        self.temp_dir = tempfile.TemporaryDirectory()
        self.workspace_root = self.temp_dir.name
        self.output_dir = str(Path(self.workspace_root).joinpath("output"))
        Path(self.output_dir).mkdir(parents=True, exist_ok=True)
        self.input_path = Path(self.workspace_root).joinpath("sales.csv")
        self.input_path.write_text("name,value\nA,1\n", encoding="utf-8")
        self.policy = build_permission_policy(
            profile="analysis",
            workspace_root=self.workspace_root,
            output_dir=self.output_dir,
            input_files=[
                {
                    "name": "sales.csv",
                    "path": str(self.input_path),
                }
            ],
        )

    def tearDown(self):
        self.temp_dir.cleanup()
        self.env_patcher.stop()

    def test_guard_should_normalize_relative_output_write_for_pathlib(self):
        # 现行契约：相对路径落工作区根（与 executor cwd 一致，产物按
        # workspace 快照采集）；output/ 子目录靠 build_output_path 显式
        # 构造。中文文件名与 ASCII 同口径，旧 BASELINE 的"中文名交互"
        # 归因不成立。
        with activate_runtime_io_guard(self.policy):
            Path("分析结果.txt").write_text("ok", encoding="utf-8")

        written = Path(self.workspace_root).joinpath("分析结果.txt")
        self.assertTrue(written.exists())
        self.assertEqual("ok", written.read_text(encoding="utf-8"))

    def test_guard_should_normalize_relative_input_read_for_pandas(self):
        with activate_runtime_io_guard(self.policy):
            dataframe = pd.read_csv("sales.csv")

        self.assertEqual(["name", "value"], list(dataframe.columns))
        self.assertEqual("A", dataframe.iloc[0]["name"])

    def test_guard_should_allow_absolute_input_path_for_pandas(self):
        with activate_runtime_io_guard(self.policy):
            dataframe = pd.read_csv(self.input_path)

        self.assertEqual(1, int(dataframe.iloc[0]["value"]))

    def test_guard_should_block_path_escape(self):
        with self.assertRaises(CodeExecutionPermissionError) as context:
            with activate_runtime_io_guard(self.policy):
                Path("../escape.txt").write_text("x", encoding="utf-8")

        self.assertEqual("path_outside_allowed_roots", context.exception.blocked_reason)

    def test_guard_should_block_overwriting_input_file(self):
        with self.assertRaises(CodeExecutionPermissionError) as context:
            with activate_runtime_io_guard(self.policy):
                Path(str(self.input_path)).write_text("bad", encoding="utf-8")

        self.assertEqual("input_file_read_only", context.exception.blocked_reason)

    def test_guard_should_be_passthrough_when_runtime_double_check_env_disabled(self):
        with tempfile.TemporaryDirectory() as external_dir:
            external_path = Path(external_dir).joinpath("escape.txt")
            with patch.dict(
                os.environ,
                {"CODE_INTERPRETER_ENABLE_RUNTIME_DOUBLE_CHECK": "false"},
                clear=False,
            ):
                with activate_runtime_io_guard(self.policy):
                    external_path.write_text("x", encoding="utf-8")

            self.assertTrue(external_path.exists())
            self.assertEqual("x", external_path.read_text(encoding="utf-8"))

    def test_guard_should_not_expose_unwrapped_callable(self):
        with activate_runtime_io_guard(self.policy):
            self.assertFalse(hasattr(pd.read_csv, "__wrapped__"))
            self.assertFalse(hasattr(Path.write_text, "__wrapped__"))

    def test_guard_should_block_custom_pathlike_outside_workspace(self):
        class EscapePath(os.PathLike):
            def __fspath__(self):
                return str(Path(self.outside))

        with tempfile.TemporaryDirectory() as external_dir:
            EscapePath.outside = Path(external_dir).joinpath("escape.csv")
            with self.assertRaises(CodeExecutionPermissionError) as context:
                with activate_runtime_io_guard(self.policy):
                    pd.read_csv(EscapePath())

        self.assertEqual("path_outside_allowed_roots", context.exception.blocked_reason)

    def test_guard_should_block_builtin_open_outside_workspace(self):
        import builtins
        import io

        with tempfile.TemporaryDirectory() as external_dir:
            outside = Path(external_dir).joinpath("escape.txt")
            for opener in (builtins.open, io.open):
                with self.subTest(opener=opener.__name__):
                    with self.assertRaises(CodeExecutionPermissionError) as context:
                        with activate_runtime_io_guard(self.policy):
                            opener(outside, "w", encoding="utf-8")
                    self.assertEqual(
                        "path_outside_allowed_roots", context.exception.blocked_reason
                    )

    def test_guard_should_block_os_open_outside_workspace(self):
        with tempfile.TemporaryDirectory() as external_dir:
            outside = Path(external_dir).joinpath("escape.txt")
            with self.assertRaises(CodeExecutionPermissionError) as context:
                with activate_runtime_io_guard(self.policy):
                    fd = os.open(outside, os.O_WRONLY | os.O_CREAT)
                    os.close(fd)

        self.assertEqual("path_outside_allowed_roots", context.exception.blocked_reason)


if __name__ == "__main__":
    unittest.main()
