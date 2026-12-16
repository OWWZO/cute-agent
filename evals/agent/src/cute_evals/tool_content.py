from __future__ import annotations

from typing import Any


def model_content_text(value: Any) -> str:
    if value is None:
        return ""
    if isinstance(value, str):
        return value
    if isinstance(value, dict):
        blocks = value.get("blocks")
        if blocks is None:
            blocks = value.get("content")
    else:
        blocks = value
    if not isinstance(blocks, (list, tuple)):
        return str(value)

    parts: list[str] = []
    for block in blocks:
        if not isinstance(block, dict):
            continue
        kind = str(block.get("type") or "")
        if kind == "text":
            text = str(block.get("text") or "")
            if text:
                parts.append(text)
        elif kind == "file":
            text = str(block.get("text") or "")
            if text:
                parts.append(text)
            else:
                parts.append(
                    "[file] name="
                    + str(block.get("name") or "")
                    + ", mediaType="
                    + str(block.get("mediaType") or "")
                    + ", uri="
                    + str(block.get("uri") or "")
                )
        elif kind == "resource_link":
            parts.append(
                "[resource_link] name="
                + str(block.get("name") or "")
                + ", title="
                + str(block.get("title") or "")
                + ", uri="
                + str(block.get("uri") or "")
            )
        elif kind in {"image", "video"}:
            parts.append("[" + kind + "]")
    return "\n\n".join(part for part in parts if part)


def tool_output_text(tool: dict[str, Any]) -> str:
    result = tool.get("toolResult")
    if result is not None and str(result).strip():
        return str(result)
    return model_content_text(tool.get("modelContent"))
