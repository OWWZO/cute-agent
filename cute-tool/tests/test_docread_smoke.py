# -*- coding: utf-8 -*-
"""Smoke tests for docread tools."""

from __future__ import annotations

import tempfile
from pathlib import Path

import pytest


def test_image_ocr_validates_extension_and_empty():
    from cute_tool.tool.docread.image_ocr import run_image_ocr_sync

    tmp = Path(tempfile.mkdtemp())
    bad = tmp / "a.txt"
    bad.write_text("not image", encoding="utf-8")
    try:
        run_image_ocr_sync(str(bad))
        assert False, "expected ValueError"
    except ValueError as e:
        assert "Unsupported image type" in str(e)

    empty = tmp / "empty.png"
    empty.write_bytes(b"")
    try:
        run_image_ocr_sync(str(empty))
        assert False, "expected ValueError"
    except ValueError as e:
        assert "empty" in str(e).lower()


def test_docread_finds_persistent_file_store_after_release_switch(
    monkeypatch, tmp_path
):
    from cute_tool.tool.docread.service import resolve_input_path

    persistent_root = tmp_path / "data" / "file_db_dir"
    session_root = persistent_root / "session-release-switch"
    session_root.mkdir(parents=True)
    source = session_root / "logs.csv"
    source.write_text("name\nvalue\n", encoding="utf-8")

    monkeypatch.setenv("FILE_SAVE_PATH", str(persistent_root))
    (tmp_path / "new-release").mkdir()
    monkeypatch.chdir(tmp_path / "new-release")

    assert (
        resolve_input_path(
            "logs.csv",
            request_id="session-release-switch",
        )
        == source.resolve()
    )


def test_image_ocr_uses_mock_backend(monkeypatch):
    from cute_tool.tool import docread
    from cute_tool.tool.docread import image_ocr as image_ocr_mod

    tmp = Path(tempfile.mkdtemp())
    img = tmp / "shot.png"
    # minimal valid-enough file for size checks (not decoded by OCR when mocked)
    img.write_bytes(b"\x89PNG\r\n\x1a\n" + b"\x00" * 64)

    class _Fake:
        def ocr(self, path: str) -> str:
            assert path.endswith("shot.png")
            return "  hello from cloud ocr  "

    import cute_tool.tool.mrag.utils.ocr_utils as ocr_utils

    monkeypatch.setattr(ocr_utils, "get_ocr_model", lambda: _Fake())
    monkeypatch.setenv("OCR_TYPE", "vlm-ocr")
    data = image_ocr_mod.run_image_ocr_sync(str(img))
    assert data["text"] == "hello from cloud ocr"
    assert data["char_count"] == len("hello from cloud ocr")
    assert data["ocr_type"] == "vlm-ocr"
