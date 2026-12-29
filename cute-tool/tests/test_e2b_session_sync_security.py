# -*- coding: utf-8 -*-
import json
import os
import stat
import tempfile
import unittest
import uuid
from pathlib import Path
from types import SimpleNamespace

from cute_tool.tool.e2b_session_sync import (
    SessionWorkspaceMirror,
    WorkspaceSyncError,
    download_remote_file_to_path,
)


def _apply_malicious_snapshot(workspace, rel, produced_paths=None):
    """走真实入口 apply_remote_changes 喂恶意 snapshot 路径。"""
    files = SimpleNamespace(read=lambda path, format="bytes": b"payload")
    commands = SimpleNamespace(
        run=lambda command, cwd=None, timeout=None, **kwargs: SimpleNamespace(
            exit_code=0,
            stdout="__SESSION_SNAPSHOT__"
            + json.dumps({rel: [7, 1]})
            + "\n",
            stderr="",
        )
    )
    sandbox = SimpleNamespace(
        files=files, commands=commands, sandbox_id="sandbox"
    )
    mirror = SessionWorkspaceMirror(
        sandbox,
        workspace,
        "session",
        owner_key="owner",
        sandbox_id="sandbox",
        generation=1,
    )
    mirror._reconciled = True
    return mirror.apply_remote_changes(
        {}, produced_paths=produced_paths
    )



class E2BSessionSyncSecurityTest(unittest.TestCase):
    @unittest.skipIf(os.name == "nt", "POSIX 权限位在 Windows 上不适用")
    def test_atomic_replace_preserves_executable_bit(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            target = Path(temp_dir) / "run.sh"
            target.write_text("#!/bin/sh\n", encoding="utf-8")
            target.chmod(0o755)
            streamed = []
            files = SimpleNamespace(
                read=lambda path, format="bytes": streamed.append(path) or b"new"
            )
            sandbox = SimpleNamespace(files=files, commands=SimpleNamespace())

            download_remote_file_to_path(
                sandbox,
                "/workspace/session/skills/run.sh",
                target,
                expected_size=3,
            )

            self.assertEqual(0o755, stat.S_IMODE(target.stat().st_mode))

    def test_oversized_remote_file_is_rejected_before_write(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            target = Path(temp_dir) / "skill.py"
            streamed = []
            files = SimpleNamespace(
                read=lambda path, format="bytes": streamed.append(path) or b"x"
            )
            sandbox = SimpleNamespace(files=files, commands=SimpleNamespace())

            with self.assertRaises(ValueError):
                download_remote_file_to_path(
                    sandbox,
                    "/workspace/session/skills/big.py",
                    target,
                    expected_size=3 * 1024 * 1024 * 1024,
                    max_bytes=20 * 1024 * 1024,
                )

            self.assertEqual([], streamed)
            self.assertFalse(target.exists())

    def test_malicious_relative_path_should_not_escape_workspace(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            workspace = Path(temp_dir)
            target = workspace.parent / f"outside-{uuid.uuid4().hex}.txt"
            produced_paths = []
            with self.assertRaises(WorkspaceSyncError):
                _apply_malicious_snapshot(
                    workspace, f"../{target.name}", produced_paths
                )
            self.assertEqual([], produced_paths)
            self.assertFalse(target.exists())

    def test_absolute_remote_path_should_not_escape_workspace(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            workspace = Path(temp_dir)
            target = workspace.parent / f"outside-{uuid.uuid4().hex}.txt"
            with self.assertRaises(WorkspaceSyncError):
                _apply_malicious_snapshot(workspace, target.as_posix())
            self.assertFalse(target.exists())

    def test_backslash_path_should_not_escape_workspace(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            workspace = Path(temp_dir)
            target = workspace.parent / f"outside-{uuid.uuid4().hex}.txt"
            with self.assertRaises(WorkspaceSyncError):
                _apply_malicious_snapshot(
                    workspace, "..\\" + target.name
                )
            self.assertFalse(target.exists())

    def test_malicious_session_id_should_be_rejected_before_remote_mkdir(self):
        commands_run = []
        sandbox = SimpleNamespace(
            files=SimpleNamespace(),
            commands=SimpleNamespace(
                run=lambda command, **kwargs: commands_run.append(command)
                or SimpleNamespace(exit_code=0, stdout="", stderr="")
            ),
        )
        with tempfile.TemporaryDirectory() as temp_dir:
            with self.assertRaises(ValueError):
                SessionWorkspaceMirror(
                    sandbox,
                    Path(temp_dir),
                    "../escape",
                    owner_key="owner",
                    sandbox_id="sandbox",
                    generation=1,
                )
        self.assertEqual([], commands_run)


if __name__ == "__main__":
    unittest.main()
