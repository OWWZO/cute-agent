# -*- coding: utf-8 -*-
"""structuredPatch（阶段 2 子段 A，移植 Java WorkspaceStructuredPatch）。

hunk 组装（3 行上下文、合并相邻组、no-newline 标记、10M 字符
上限、5 秒超时回空）与 Java 同逻辑；差异只在 diff 算法本体：
Java 用 java-diff-utils（Myers），这里用 difflib.SequenceMatcher。
重复行多的文本上 hunk 切分可能不逐字一致——已知差异，黄金用例
固化 Python 输出，前端只展示不受影响。
"""
from __future__ import annotations

import difflib
import time
from typing import Any, Optional

CONTEXT_LINES = 3
DIFF_TIMEOUT_MS = 5_000
MAX_DIFF_CHARS = 10_000_000


def split_lines(content: Optional[str]) -> list[str]:
    """末尾换行不是额外空行，中间连续换行保留空行（与 Java 一致）。"""
    if not content:
        return []
    text = content[:-1] if content.endswith("\n") else content
    return text.split("\n")


def create(
    old_content: Optional[str],
    new_content: Optional[str],
    timeout_ms: int = DIFF_TIMEOUT_MS,
) -> list[dict[str, Any]]:
    old_text = old_content or ""
    new_text = new_content or ""
    if old_text == new_text:
        return []
    if len(old_text) + len(new_text) > MAX_DIFF_CHARS:
        return []
    deadline = time.monotonic() + max(0, timeout_ms) / 1000.0
    if time.monotonic() >= deadline:
        return []
    old_lines = split_lines(old_text)
    new_lines = split_lines(new_text)
    matcher = difflib.SequenceMatcher(a=old_lines, b=new_lines, autojunk=False)
    # edits: (old_start, old_size, new_start, new_size)，与 Java delta 同形。
    edits: list[tuple[int, int, int, int]] = []
    for tag, i1, i2, j1, j2 in matcher.get_opcodes():
        if tag == "equal":
            continue
        edits.append((i1, i2 - i1, j1, j2 - j1))
    if not edits:
        return []
    if time.monotonic() >= deadline:
        return []

    old_trailing = old_text.endswith("\n")
    new_trailing = new_text.endswith("\n")

    groups: list[list[int]] = []
    for old_start, old_size, _new_start, _new_size in edits:
        start = max(0, old_start - CONTEXT_LINES)
        end = min(len(old_lines), old_start + old_size + CONTEXT_LINES)
        if groups and start <= groups[-1][1]:
            groups[-1][1] = max(groups[-1][1], end)
            continue
        groups.append([start, end])

    hunks: list[dict[str, Any]] = []
    for group_start, group_end in groups:
        if time.monotonic() >= deadline:
            return []
        delta_before = 0
        for old_start, old_size, _ns, new_size in edits:
            if old_start + old_size <= group_start:
                delta_before += new_size - old_size
            else:
                break
        new_start_index = group_start + delta_before

        lines: list[str] = []
        old_count = 0
        new_count = 0
        cursor = group_start
        edit_cursor = 0
        while edit_cursor < len(edits) and edits[edit_cursor][0] < group_start:
            edit_cursor += 1
        while cursor < group_end:
            active = None
            if edit_cursor < len(edits):
                candidate = edits[edit_cursor]
                if candidate[0] == cursor:
                    active = candidate
            if active is not None:
                old_start, old_size, new_start, new_size = active
                delete_end = old_start + old_size
                for index in range(old_start, delete_end):
                    lines.append("-" + old_lines[index])
                    old_count += 1
                if (
                    old_size > 0
                    and not old_trailing
                    and delete_end - 1 == len(old_lines) - 1
                ):
                    lines.append("\\ No newline at end of file")
                insert_end = new_start + new_size
                for index in range(new_start, insert_end):
                    lines.append("+" + new_lines[index])
                    new_count += 1
                if (
                    new_size > 0
                    and not new_trailing
                    and insert_end - 1 == len(new_lines) - 1
                ):
                    lines.append("\\ No newline at end of file")
                cursor = cursor if old_size == 0 else delete_end
                edit_cursor += 1
                continue
            lines.append(" " + old_lines[cursor])
            old_count += 1
            new_count += 1
            cursor += 1
        while edit_cursor < len(edits) and edits[edit_cursor][0] <= group_end:
            old_start, old_size, new_start, new_size = edits[edit_cursor]
            if old_start != group_end or old_size != 0:
                break
            insert_end = new_start + new_size
            for index in range(new_start, insert_end):
                lines.append("+" + new_lines[index])
                new_count += 1
            if (
                new_size > 0
                and not new_trailing
                and insert_end - 1 == len(new_lines) - 1
            ):
                lines.append("\\ No newline at end of file")
            edit_cursor += 1

        hunks.append(
            {
                "oldStart": group_start + 1,
                "oldLines": old_count,
                "newStart": new_start_index + 1,
                "newLines": new_count,
                "lines": lines,
            }
        )
    return hunks


def to_unified_diff(file_path: Optional[str], hunks: Optional[list]) -> str:
    if not hunks:
        return ""
    normalized = (file_path or "file").replace("\\", "/")
    out = [f"--- a/{normalized}\n", f"+++ b/{normalized}\n"]
    for hunk in hunks:
        if not isinstance(hunk, dict):
            continue
        out.append(
            f"@@ -{_number(hunk.get('oldStart'))},{_number(hunk.get('oldLines'))} "
            f"+{_number(hunk.get('newStart'))},{_number(hunk.get('newLines'))} @@\n"
        )
        for line in hunk.get("lines") or []:
            out.append(f"{line}\n")
    return "".join(out)


def _number(value: Any) -> int:
    return int(value) if isinstance(value, (int, float)) else 0
