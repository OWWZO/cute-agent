# -*- coding: utf-8 -*-
"""Docread service: run image OCR and normalize payloads."""

from __future__ import annotations

import asyncio
import json
import os
from pathlib import Path
from typing import Any

from loguru import logger

from cute_tool.util.file_paths import UPLOAD_DIR
from cute_tool.util.path_safety import safe_path_segment

_MAX_JSON_CHARS = 200_000
OUTPUT_DIR = Path(
    os.getenv("CUTE_DOCGEN_OUTPUT_DIR") or (Path.cwd() / "docgen-output")
)


def _safe_segment(value: str, fallback: str = "default") -> str:
    text = (value or "").strip() or fallback
    return safe_path_segment(text, label="request id")


def _home_root(owner_id: str | None, cwd: str | None = None) -> Path | None:
    """owner + Home 相对 cwd -> 本机 Home 目录（Java 不再传物理路径）。"""
    if not owner_id or not str(owner_id).strip():
        return None
    from cute_tool.home.config import HomeConfig
    from cute_tool.home.paths import HomeResolver

    resolver = HomeResolver.from_config(HomeConfig.from_env())
    home = resolver.home_dir(str(owner_id).strip())
    rel = str(cwd or "").strip().replace("\\", "/").strip("/")
    if rel and ".." not in rel.split("/"):
        return home
    return home


def _session_roots(
    request_id: str,
    owner_id: str | None = None,
    cwd: str | None = None,
) -> list[Path]:
    # 所有输入候选都围绕请求 ID 组织，既支持工作区文件，也避免不同会话默认目录互相污染。
    rid = _safe_segment(request_id, "default")
    roots: list[Path] = []
    home = _home_root(owner_id, cwd)
    if home is not None:
        roots.append(home)
        rel = str(cwd or "").strip().replace("\\", "/").strip("/")
        if rel and ".." not in rel.split("/"):
            roots.append((home / rel).resolve())
    cwd = Path.cwd()
    file_save_path = Path(os.getenv("FILE_SAVE_PATH", "file_db_dir")).expanduser()
    if not file_save_path.is_absolute():
        file_save_path = cwd / file_save_path
    for candidate in (
        OUTPUT_DIR / rid,
        OUTPUT_DIR,
        UPLOAD_DIR / rid,
        UPLOAD_DIR,
        file_save_path / rid,
        file_save_path,
        cwd,
    ):
        try:
            roots.append(candidate.resolve())
        except OSError:
            continue
    seen: set[str] = set()
    out: list[Path] = []
    for root in roots:
        key = str(root)
        if key in seen:
            continue
        seen.add(key)
        out.append(root)
    return out


def _is_under(path: Path, root: Path) -> bool:
    try:
        path.resolve().relative_to(root.resolve())
        return True
    except (ValueError, OSError):
        return False


def resolve_input_path(
    raw: str,
    *,
    request_id: str,
    owner_id: str | None = None,
    cwd: str | None = None,
    must_exist: bool = True,
) -> Path:
    # 先生成候选路径，再要求存在；返回前统一 resolve，避免相对路径和 .. 绕过目录比较。
    if not raw or not str(raw).strip():
        raise FileNotFoundError("file_path is required")
    text = str(raw).strip().replace("\\", "/")
    p = Path(text).expanduser()
    roots = _session_roots(request_id, owner_id, cwd)

    candidates: list[Path] = []
    if p.is_absolute():
        candidates.append(p)
    else:
        for root in roots:
            candidates.append((root / text).resolve())
            candidates.append((root / Path(text).name).resolve())

    for cand in candidates:
        try:
            resolved = cand.resolve()
        except OSError:
            continue
        if must_exist and not resolved.exists():
            continue
        if resolved.is_absolute() and any(_is_under(resolved, r) for r in roots):
            return resolved

    raise FileNotFoundError("File not found")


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


def _owner(params: dict[str, Any]) -> tuple[str | None, str | None]:
    owner = params.get("owner_id") or params.get("ownerId")
    cwd = params.get("cwd")
    return (
        str(owner).strip() if owner else None,
        str(cwd).strip() if cwd else None,
    )


def _strip_internal(params: dict[str, Any]) -> dict[str, Any]:
    out = dict(params)
    for k in ("request_id", "requestId", "workspace_root", "workspaceRoot",
              "owner_id", "ownerId", "cwd"):
        out.pop(k, None)
    return out


def _ok(data: Any) -> dict[str, Any]:
    return {"success": True, "message": "ok", "data": _truncate(data)}


def _fail(message: str) -> dict[str, Any]:
    return {"success": False, "message": message, "data": None}


async def run_image_ocr(request_id: str, params: dict[str, Any]) -> dict[str, Any]:
    from cute_tool.tool.docread.image_ocr import run_image_ocr_sync

    owner_id, cwd = _owner(params)
    clean = _strip_internal(params)
    fp = clean.get("file_path")
    if not fp:
        return _fail("file_path is required")
    try:
        path = resolve_input_path(
            str(fp), request_id=request_id, owner_id=owner_id, cwd=cwd
        )
        # OCR 是同步阻塞调用（云 Job 轮询/视觉模型），放线程里跑，
        # 不堵事件循环；取消时线程自行收尾到超时上限。
        data = await asyncio.to_thread(
            run_image_ocr_sync,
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
