# -*- coding: utf-8 -*-
"""Edit 8 级匹配（阶段 2 子段 A，逐策略移植 Java WorkspaceEditMatcher）。

策略顺序：exact -> quote_normalized -> line_number_prefix_stripped
-> escape_normalized -> unicode_escape_normalized -> line_trimmed
-> indentation_flexible -> block_anchor（中间行平均相似度 >= 0.8，
相似度 = 1 - Levenshtein/maxLen，手写不借 difflib ratio）。
宽松三级（line_trimmed/indentation_flexible/block_anchor）在
replace_all 时跳过；歧义按候选文本值去重判定（同值多处不算歧义，
由调用方再按出现次数判 replace_all）。
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Callable, Optional

BLOCK_ANCHOR_MIN_SIMILARITY = 0.8
_LEFT_SINGLE = "\u2018"
_RIGHT_SINGLE = "\u2019"
_LEFT_DOUBLE = "\u201c"
_RIGHT_DOUBLE = "\u201d"
_BROAD_MATCHERS = frozenset({"line_trimmed", "indentation_flexible", "block_anchor"})
_COLON_PREFIX = re.compile(r"^(\d+): (.*)$")
_TAB_PREFIX = re.compile(r"^(\d+)\t(.*)$")
# Java String.trim() 只剥 <= U+0020，Python str.strip() 还剥 Unicode 空白，须对齐。
_JAVA_TRIM_CHARS = "".join(chr(c) for c in range(0x21))


@dataclass(frozen=True)
class MatchResult:
    status: str  # matched | ambiguous | not_found
    actual_string: Optional[str]
    strategy: Optional[str]
    candidate_count: int

    @property
    def matched(self) -> bool:
        return self.status == "matched"

    @property
    def ambiguous(self) -> bool:
        return self.status == "ambiguous"


@dataclass(frozen=True)
class _Candidate:
    value: str
    index: int


def find(content: str, search: str, replace_all: bool) -> MatchResult:
    exact = _collect_substring(content, search)
    if exact:
        return _to_result("exact", exact)
    for strategy in (
        "quote_normalized",
        "line_number_prefix_stripped",
        "escape_normalized",
        "unicode_escape_normalized",
        "line_trimmed",
        "indentation_flexible",
        "block_anchor",
    ):
        if replace_all and strategy in _BROAD_MATCHERS:
            continue
        candidates = _collect(strategy, content, search)
        if candidates:
            return _to_result(strategy, candidates)
    return MatchResult("not_found", None, None, 0)


def normalize_replacement_for_match(strategy: Optional[str], new_string: str) -> str:
    return unescape_visible_characters(new_string) if strategy == "escape_normalized" else new_string


def preserve_quote_style(old_string: str, actual_old_string: str, new_string: str) -> str:
    if old_string == actual_old_string:
        return new_string
    result = new_string
    if _LEFT_DOUBLE in actual_old_string or _RIGHT_DOUBLE in actual_old_string:
        result = _apply_curly_double_quotes(result)
    if _LEFT_SINGLE in actual_old_string or _RIGHT_SINGLE in actual_old_string:
        result = _apply_curly_single_quotes(result)
    return result


def count_occurrences(content: str, needle: Optional[str]) -> int:
    if not needle:
        return 0
    count = 0
    position = 0
    while position < len(content):
        index = content.find(needle, position)
        if index < 0:
            break
        count += 1
        position = index + len(needle)
    return count


def _collect(strategy: str, content: str, search: str) -> list[_Candidate]:
    if strategy == "quote_normalized":
        return _collect_normalized(content, search, _normalize_quotes)
    if strategy == "line_number_prefix_stripped":
        stripped = _strip_line_number_prefixes(search)
        if stripped is None or stripped == search:
            return []
        return _collect_substring(content, stripped)
    if strategy == "escape_normalized":
        unescaped = unescape_visible_characters(search)
        return [] if unescaped == search else _collect_substring(content, unescaped)
    if strategy == "unicode_escape_normalized":
        unescaped = _unescape_unicode_characters(search)
        return [] if unescaped == search else _collect_substring(content, unescaped)
    if strategy == "line_trimmed":
        return _collect_line_trimmed(content, search)
    if strategy == "indentation_flexible":
        return _collect_indentation_flexible(content, search)
    if strategy == "block_anchor":
        return _collect_block_anchor(content, search)
    return []


def _to_result(strategy: str, candidates: list[_Candidate]) -> MatchResult:
    unique = {candidate.value for candidate in candidates}
    if len(unique) != 1:
        return MatchResult("ambiguous", None, strategy, len(candidates))
    return MatchResult("matched", next(iter(unique)), strategy, len(candidates))


def _collect_substring(content: str, search: str) -> list[_Candidate]:
    if not search:
        return []
    candidates: list[_Candidate] = []
    position = 0
    while position <= len(content):
        index = content.find(search, position)
        if index < 0:
            break
        candidates.append(_Candidate(search, index))
        position = index + max(len(search), 1)
    return candidates


def _collect_normalized(
    content: str, search: str, normalize: Callable[[str], str]
) -> list[_Candidate]:
    normalized_content = normalize(content)
    normalized_search = normalize(search)
    if not normalized_search:
        return []
    candidates: list[_Candidate] = []
    position = 0
    while position <= len(normalized_content):
        index = normalized_content.find(normalized_search, position)
        if index < 0:
            break
        end = min(len(content), index + len(search))
        candidates.append(_Candidate(content[index:end], index))
        position = index + max(len(normalized_search), 1)
    return candidates


def _trim_trailing_empty_line(lines: list[str]) -> list[str]:
    if lines and lines[-1] == "":
        return lines[:-1]
    return lines


def _block_candidate(lines: list[str], start: int, count: int) -> _Candidate:
    index = sum(len(line) + 1 for line in lines[:start])
    return _Candidate("\n".join(lines[start : start + count]), index)


def _collect_line_trimmed(content: str, search: str) -> list[_Candidate]:
    content_lines = content.split("\n")
    search_lines = _trim_trailing_empty_line(search.split("\n"))
    if not search_lines:
        return []
    candidates = []
    for index in range(0, len(content_lines) - len(search_lines) + 1):
        if all(
            content_lines[index + offset].strip(_JAVA_TRIM_CHARS) == search_lines[offset].strip(_JAVA_TRIM_CHARS)
            for offset in range(len(search_lines))
        ):
            candidates.append(_block_candidate(content_lines, index, len(search_lines)))
    return candidates


def _collect_indentation_flexible(content: str, search: str) -> list[_Candidate]:
    content_lines = content.split("\n")
    search_lines = _trim_trailing_empty_line(search.split("\n"))
    if len(search_lines) < 2:
        return []
    normalized_search = _remove_common_indent(search_lines)
    candidates = []
    for index in range(0, len(content_lines) - len(search_lines) + 1):
        block = content_lines[index : index + len(search_lines)]
        if _remove_common_indent(block) == normalized_search:
            candidates.append(_block_candidate(content_lines, index, len(search_lines)))
    return candidates


def _collect_block_anchor(content: str, search: str) -> list[_Candidate]:
    content_lines = content.split("\n")
    search_lines = _trim_trailing_empty_line(search.split("\n"))
    if len(search_lines) < 3:
        return []
    first = search_lines[0].strip(_JAVA_TRIM_CHARS)
    last = search_lines[-1].strip(_JAVA_TRIM_CHARS)
    candidates = []
    for index in range(0, len(content_lines) - len(search_lines) + 1):
        block = content_lines[index : index + len(search_lines)]
        if block[0].strip(_JAVA_TRIM_CHARS) != first or block[-1].strip(_JAVA_TRIM_CHARS) != last:
            continue
        if _average_middle_similarity(block, search_lines) < BLOCK_ANCHOR_MIN_SIMILARITY:
            continue
        candidates.append(_block_candidate(content_lines, index, len(search_lines)))
    return candidates


def _strip_line_number_prefixes(search: str) -> Optional[str]:
    stripped: list[str] = []
    for line in search.split("\n"):
        match = _COLON_PREFIX.match(line) or _TAB_PREFIX.match(line)
        if match is None:
            return None
        stripped.append(match.group(2))
    return "\n".join(stripped)


def unescape_visible_characters(search: str) -> str:
    out: list[str] = []
    index = 0
    while index < len(search):
        current = search[index]
        if current == "\\" and index + 1 < len(search):
            nxt = search[index + 1]
            mapping = {"n": "\n", "t": "\t", "r": "\r"}
            if nxt in mapping:
                out.append(mapping[nxt])
                index += 2
                continue
            if nxt in ("\"", "'", "`", "\\", "$"):
                out.append(nxt)
                index += 2
                continue
        out.append(current)
        index += 1
    return "".join(out)


def _unescape_unicode_characters(search: str) -> str:
    out: list[str] = []
    index = 0
    while index < len(search):
        current = search[index]
        if current == "\\" and index + 1 < len(search):
            nxt = search[index + 1]
            if nxt == "\\":
                out.append("\\\\")
                index += 2
                continue
            if nxt == "u" and index + 5 < len(search):
                hex_part = search[index + 2 : index + 6]
                if re.fullmatch(r"[0-9a-fA-F]{4}", hex_part):
                    out.append(chr(int(hex_part, 16)))
                    index += 6
                    continue
        out.append(current)
        index += 1
    return "".join(out)


def _remove_common_indent(lines: list[str]) -> str:
    min_indent: Optional[int] = None
    for line in lines:
        if not line.strip(_JAVA_TRIM_CHARS):
            continue
        indent = 0
        while indent < len(line) and line[indent] in (" ", "\t"):
            indent += 1
        min_indent = indent if min_indent is None else min(min_indent, indent)
    if min_indent is None:
        return "\n".join(lines)
    return "\n".join(
        line if not line.strip(_JAVA_TRIM_CHARS) else line[min(min_indent, len(line)) :] for line in lines
    )


def _average_middle_similarity(actual: list[str], expected: list[str]) -> float:
    if len(actual) <= 2:
        return 1.0
    total = 0.0
    count = 0
    for index in range(1, len(actual) - 1):
        total += _line_similarity(actual[index].strip(_JAVA_TRIM_CHARS), expected[index].strip(_JAVA_TRIM_CHARS))
        count += 1
    return 1.0 if count == 0 else total / count


def _line_similarity(left: str, right: str) -> float:
    if left == right:
        return 1.0
    max_length = max(len(left), len(right))
    if max_length == 0:
        return 1.0
    return 1.0 - levenshtein(left, right) / max_length


def levenshtein(left: str, right: str) -> int:
    previous = list(range(len(right) + 1))
    for left_index in range(1, len(left) + 1):
        current = [left_index] + [0] * len(right)
        for right_index in range(1, len(right) + 1):
            cost = 0 if left[left_index - 1] == right[right_index - 1] else 1
            current[right_index] = min(
                previous[right_index] + 1,
                current[right_index - 1] + 1,
                previous[right_index - 1] + cost,
            )
        previous = current
    return previous[len(right)]


def _normalize_quotes(value: str) -> str:
    return (
        value.replace(_LEFT_SINGLE, "'")
        .replace(_RIGHT_SINGLE, "'")
        .replace(_LEFT_DOUBLE, '"')
        .replace(_RIGHT_DOUBLE, '"')
    )


def _is_opening_quote_context(chars: str, index: int) -> bool:
    if index == 0:
        return True
    return chars[index - 1] in (" ", "\t", "\n", "\r", "(", "[", "{", "\u2014", "\u2013")


def _apply_curly_double_quotes(value: str) -> str:
    out: list[str] = []
    for index, char in enumerate(value):
        if char != '"':
            out.append(char)
            continue
        out.append(_LEFT_DOUBLE if _is_opening_quote_context(value, index) else _RIGHT_DOUBLE)
    return "".join(out)


def _apply_curly_single_quotes(value: str) -> str:
    out: list[str] = []
    for index, char in enumerate(value):
        if char != "'":
            out.append(char)
            continue
        previous = value[index - 1] if index > 0 else ""
        nxt = value[index + 1] if index + 1 < len(value) else ""
        if previous.isalpha() and nxt.isalpha():
            out.append(_RIGHT_SINGLE)
            continue
        out.append(_LEFT_SINGLE if _is_opening_quote_context(value, index) else _RIGHT_SINGLE)
    return "".join(out)
