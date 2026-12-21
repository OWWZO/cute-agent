# -*- coding: utf-8 -*-
"""docread 导入不应在用户 home 下创建目录。"""

from __future__ import annotations

import importlib
from pathlib import Path


def test_importing_docread_service_does_not_create_home_directories(
    monkeypatch, tmp_path
):
    import cute_tool.util.file_paths as file_paths
    import cute_tool.tool.docread.service as service

    for name in (
        "CUTE_DOCGEN_HOME",
        "LEAGENT_HOME",
        "CUTE_DOCGEN_UPLOAD_DIR",
        "CUTE_DOCGEN_KNOWLEDGE_DIR",
        "CUTE_DOCGEN_OUTPUT_DIR",
    ):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(Path, "home", classmethod(lambda cls: tmp_path))

    importlib.reload(file_paths)
    importlib.reload(service)

    assert not (tmp_path / ".cute-docgen").exists()
