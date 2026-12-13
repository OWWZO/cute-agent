# -*- coding: utf-8 -*-
"""Docread service: run image OCR and normalize payloads."""

from __future__ import annotations

import json
from typing import Any

from loguru import logger

from cute_tool.tool.docread.paths import resolve_input_path

_MAX_JSON_CHARS = 200_000


def _truncate(data: Any, limit: int = _MAX_JSON_CHARS) -> Any:
    try:
        raw = json.dumps(data, ensure_ascii=False, default=str)
    except (TypeError, ValueError):
        raw = str(data)
    if len(raw) <= limit:
        return data
    return {
        "truncated": True,
        "original_chars": len(raw),
        "preview": raw[:limit] + f"...[truncated {len(raw) - limit} chars]",
    }


def _workspace(params: dict[str, Any]) -> str | None:
    wr = params.get("workspace_root") or params.get("workspaceRoot")
    return str(wr).strip() if wr else None


def _strip_internal(params: dict[str, Any]) -> dict[str, Any]:
    out = dict(params)
    for k in ("request_id", "requestId", "workspace_root", "workspaceRoot"):
        out.pop(k, None)
    return out


def _ok(data: Any) -> dict[str, Any]:
    return {"success": True, "message": "ok", "data": _truncate(data)}


def _fail(message: str) -> dict[str, Any]:
    return {"success": False, "message": message, "data": None}


async def run_image_ocr(request_id: str, params: dict[str, Any]) -> dict[str, Any]:
    from cute_tool.tool.docread.image_ocr import run_image_ocr_sync

    workspace_root = _workspace(params)
    clean = _strip_internal(params)
    fp = clean.get("file_path")
    if not fp:
        return _fail("file_path is required")
    try:
        path = resolve_input_path(
            str(fp), request_id=request_id, workspace_root=workspace_root
        )
        data = run_image_ocr_sync(
            str(path),
            prompt=clean.get("prompt")
            if isinstance(clean.get("prompt"), str)
            else None,
            lang=clean.get("lang") if isinstance(clean.get("lang"), str) else None,
        )
        return _ok(data)
    except Exception as exc:  # noqa: BLE001
        logger.warning(f"image_ocr failed: {exc}")
        return _fail(str(exc))


RUNNERS = {
    "image_ocr": run_image_ocr,
}
