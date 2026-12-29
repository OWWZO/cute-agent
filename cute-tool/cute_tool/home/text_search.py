# -*- coding: utf-8 -*-
"""Grep 搜索引擎（阶段 2 子段 A，移植 Java WorkspaceTextSearchEngine）。

主引擎调原生 ripgrep 二进制（``CUTE_RG_PATH`` 指定或 PATH 上的
``rg``；无 rg 时走完整 Python fallback，语义对齐 Java fallback）。
三种 output_mode、上下文、分页（全量搜完再 slice）、multiline、
only-matching、type 映射、VCS 排除、--max-columns 500 与 Java
一致。已知双引擎分歧原样保留并由黄金用例固化：

- fallback 不尊重 .gitignore，主引擎尊重；
- fallback 的 glob 逗号不拆（整串一个 pattern），主引擎拆；
- fallback 正则为 Python ``re``（支持 lookahead），rg 为 Rust
  regex（不支持，报错不降级）；
- count/only-matching 的 numMatches 口径见各函数注释。

毛病修法：pattern **不再 trim**，原样传 rg / 编译（搜 ``" beta "``
就按带空格搜）；仅空串判 ``grep_invalid_pattern``。
Home denylist 命中的文件两引擎都排除（rg 加排除 glob + 结果
后过滤，fallback 候选过滤）。
"""
from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Optional

from cute_tool.util.env import env_str

from .denylist import DENIED_DIR_NAMES, DENIED_NAME_PATTERNS, is_denied_logical
from .glob_support import VCS_DIRECTORIES, compile_glob, matches as glob_matches
from .glob_support import normalize_pattern
from .models import HomeSemanticError

DEFAULT_HEAD_LIMIT = 250
DEFAULT_TIMEOUT_MS = 30_000

TYPE_EXTENSION_MAP: dict[str, list[str]] = {
    "c": [".c", ".h"],
    "cpp": [".cc", ".cpp", ".cxx", ".hpp", ".hh", ".hxx"],
    "csharp": [".cs"],
    "css": [".css"],
    "go": [".go"],
    "html": [".html", ".htm"],
    "java": [".java"],
    "js": [".js", ".jsx", ".mjs", ".cjs"],
    "json": [".json", ".jsonc"],
    "markdown": [".md", ".markdown"],
    "md": [".md", ".markdown"],
    "py": [".py"],
    "python": [".py"],
    "rs": [".rs"],
    "rust": [".rs"],
    "sh": [".sh", ".bash", ".zsh"],
    "ts": [".ts", ".tsx", ".mts", ".cts"],
    "tsx": [".tsx"],
    "txt": [".txt"],
    "yaml": [".yaml", ".yml"],
}


class SearchError(HomeSemanticError):
    pass


@dataclass
class GrepRequest:
    path: Path
    pattern: str
    glob: Optional[str] = None
    output_mode: str = "files_with_matches"
    before_context: Optional[int] = None
    after_context: Optional[int] = None
    context: Optional[int] = None
    show_line_numbers: bool = True
    only_matching: bool = False
    ignore_case: bool = False
    type: Optional[str] = None
    head_limit: Optional[int] = None
    offset: Optional[int] = None
    multiline: bool = False
    timeout_ms: int = DEFAULT_TIMEOUT_MS
    # 搜索根的 Home 逻辑路径（denylist 判定用）；根为文件时即该文件逻辑路径。
    logical_prefix: str = ""
    denied: Callable[[str], bool] = field(default=is_denied_logical)


@dataclass(frozen=True)
class GrepEntry:
    path: Path
    line_number: Optional[int]
    text: Optional[str]
    matched: bool
    count: Optional[int]


@dataclass(frozen=True)
class GrepResult:
    mode: str
    duration_ms: int
    files: list[Path]
    entries: list[GrepEntry]
    num_matches: int
    truncated: bool
    applied_limit: Optional[int]
    applied_offset: Optional[int]
    engine: str  # ripgrep | fallback


def locate_ripgrep() -> Optional[str]:
    override = env_str("CUTE_RG_PATH")
    if override:
        return override if Path(override).is_file() else None
    return shutil.which("rg")


def search(request: GrepRequest, *, force_fallback: bool = False) -> GrepResult:
    pattern = request.pattern or ""
    if pattern == "":
        raise SearchError("grep_invalid_pattern", "Grep pattern must not be empty")
    mode = request.output_mode or "files_with_matches"
    if not force_fallback:
        ripgrep = locate_ripgrep()
        if ripgrep:
            try:
                return _search_with_ripgrep(ripgrep, request, mode)
            except _RipgrepRuntimeFailure:
                pass  # rg 起不来才降级；正则错误等 SearchError 不降级
    return _search_with_fallback(request, mode)


class _RipgrepRuntimeFailure(RuntimeError):
    pass


def _deadline(request: GrepRequest) -> float:
    return time.monotonic() + max(0, request.timeout_ms) / 1000.0


def _check_deadline(deadline: float) -> None:
    if time.monotonic() >= deadline:
        raise SearchError(
            "grep_timeout",
            "Grep search timed out. Narrow the path, pattern, or file filters and retry.",
        )


def _logical_for(request: GrepRequest, root: Path, file: Path, root_is_file: bool) -> str:
    if root_is_file:
        return request.logical_prefix
    try:
        rel = file.resolve().relative_to(root.resolve()).as_posix()
    except (OSError, ValueError):
        rel = file.name
    return f"{request.logical_prefix}/{rel}" if request.logical_prefix else rel


def _path_sort_key(path: Path) -> tuple[str, str]:
    normalized = str(path).replace("\\", "/")
    return (normalized.casefold(), normalized)


def _sort_by_mtime(candidates: list[tuple[Path, int]]) -> list[Path]:
    ordered = sorted(candidates, key=lambda item: (-item[1], _path_sort_key(item[0])))
    return [item[0] for item in ordered]


def _mtime_ms(path: Path) -> int:
    try:
        return path.stat().st_mtime_ns // 1_000_000
    except OSError:
        return 0


def _apply_head_limit(items: list, head_limit: Optional[int], offset_value: Optional[int]):
    offset = max(0, offset_value or 0)
    if head_limit is not None and head_limit == 0:
        sliced = [] if offset >= len(items) else items[offset:]
        return sliced, False, None, (offset if offset > 0 else None)
    effective = DEFAULT_HEAD_LIMIT if head_limit is None else head_limit
    end = min(len(items), offset + effective)
    sliced = [] if offset >= len(items) else items[offset:end]
    truncated = len(items) - offset > effective
    return sliced, truncated, (effective if truncated else None), (offset if offset > 0 else None)


def _finish(
    request: GrepRequest,
    mode: str,
    started: float,
    files: list[Path],
    entries: list[GrepEntry],
    num_matches: int,
    engine: str,
) -> GrepResult:
    duration = max(0, int((time.monotonic() - started) * 1000))
    if mode == "files_with_matches":
        limited, truncated, applied_limit, applied_offset = _apply_head_limit(
            files, request.head_limit, request.offset
        )
        return GrepResult(
            mode, duration, limited, [], num_matches, truncated,
            applied_limit, applied_offset, engine,
        )
    limited_entries, truncated, applied_limit, applied_offset = _apply_head_limit(
        list(entries), request.head_limit, request.offset
    )
    return GrepResult(
        mode, duration, files, limited_entries, num_matches, truncated,
        applied_limit, applied_offset, engine,
    )


# ------------------------------------------------------------------
# Python fallback（对齐 Java searchWithJava）
# ------------------------------------------------------------------


def _compile_glob_filters(glob: Optional[str], *, split_commas: bool):
    if not glob or not glob.strip():
        return []
    patterns = split_ripgrep_glob_patterns(glob) if split_commas else [glob]
    return [(compile_glob(p), normalize_pattern(p)) for p in patterns]


def _matches_glob_filters(filters, relative: str, file_name: str) -> bool:
    if not filters:
        return True
    return any(glob_matches(compiled, normalized, relative, file_name)
               for compiled, normalized in filters)


def _normalize_file_type(type_name: str) -> str:
    normalized = type_name.lower()
    return normalized[1:] if normalized.startswith(".") else normalized


def _matches_file_type(path: Path, type_name: str) -> bool:
    normalized = _normalize_file_type(type_name)
    name = path.name
    dot = name.rfind(".")
    extension = name[dot:].lower() if dot >= 0 else ""
    known = TYPE_EXTENSION_MAP.get(normalized)
    if known is not None:
        return extension in known
    return extension == "." + normalized


def _compile_regex(request: GrepRequest) -> re.Pattern:
    flags = 0
    if request.ignore_case:
        flags |= re.IGNORECASE
    if request.multiline:
        flags |= re.DOTALL
    try:
        return re.compile(request.pattern, flags)
    except re.error as error:
        raise SearchError(
            "grep_invalid_pattern", f"Invalid grep regular expression: {request.pattern}"
        ) from error


def _search_with_fallback(request: GrepRequest, mode: str) -> GrepResult:
    started = time.monotonic()
    deadline = _deadline(request)
    _check_deadline(deadline)
    path = Path(request.path)
    if not path.exists():
        raise SearchError("grep_invalid_path", f"Grep search path does not exist: {path}")
    root_is_file = path.is_file()
    if not root_is_file and not path.is_dir():
        raise SearchError(
            "grep_invalid_path", f"Grep search path must be a file or directory: {path}"
        )
    regex = _compile_regex(request)
    root = path if not root_is_file else (path.parent or path)
    # fallback glob 逗号不拆（固化分歧）：整串一个 pattern。
    glob_filters = _compile_glob_filters(request.glob, split_commas=False)

    candidates: list[tuple[Path, int]] = []

    def add_candidate(file: Path) -> None:
        rel = file.name if root_is_file else _relative_posix(root, file)
        if not _matches_glob_filters(glob_filters, rel, file.name):
            return
        if request.type and request.type.strip() and not _matches_file_type(file, request.type):
            return
        if request.denied(_logical_for(request, root, file, root_is_file)):
            return
        candidates.append((file, _mtime_ms(file)))

    if root_is_file:
        add_candidate(path)
    else:
        _collect_candidates(path, add_candidate, deadline)
    candidates.sort(key=lambda item: _path_sort_key(item[0]))

    only_matching = request.only_matching and mode == "content"
    content_entries: list[GrepEntry] = []
    count_entries: list[GrepEntry] = []
    matching: list[tuple[Path, int]] = []
    num_matches = 0
    for file, mtime in candidates:
        _check_deadline(deadline)
        try:
            content = file.read_bytes().decode("utf-8", errors="replace")
        except OSError:
            continue
        if "\0" in content:
            continue
        if request.multiline:
            match_count, entries = _search_multiline(
                file, content, regex, request, only_matching, deadline
            )
        else:
            match_count, entries = _search_lines(
                file, content, regex, request, only_matching, deadline
            )
        if match_count == 0:
            continue
        num_matches += match_count
        matching.append((file, mtime))
        if mode == "content":
            content_entries.extend(entries)
        elif mode == "count":
            count_entries.append(GrepEntry(file, None, None, False, match_count))
    files = _sort_by_mtime(matching)
    return _finish(
        request, mode, started, files,
        content_entries if mode == "content" else count_entries,
        num_matches, "fallback",
    )


def _relative_posix(root: Path, file: Path) -> str:
    try:
        return file.resolve().relative_to(root.resolve()).as_posix()
    except (OSError, ValueError):
        return file.name


def _collect_candidates(directory: Path, add_candidate, deadline: float) -> None:
    def visit(current: Path) -> None:
        _check_deadline(deadline)
        try:
            with os.scandir(current) as iterator:
                entries = list(iterator)
        except OSError:
            return
        for entry in entries:
            try:
                if entry.is_symlink():
                    continue
                if entry.is_dir(follow_symlinks=False):
                    if entry.name in VCS_DIRECTORIES:
                        continue
                    visit(Path(entry.path))
                elif entry.is_file(follow_symlinks=False):
                    add_candidate(Path(entry.path))
            except OSError:
                continue

    visit(directory)


def _split_search_lines(content: str) -> list[str]:
    if not content:
        return []
    text = content
    if text.endswith("\r\n"):
        text = text[:-2]
    elif text.endswith("\n"):
        text = text[:-1]
    return re.split(r"\r?\n", text)


def _context_indexes(line_count: int, ranges: list[tuple[int, int]], request: GrepRequest):
    if request.context is not None:
        before = after = request.context
    else:
        before = request.before_context or 0
        after = request.after_context or 0
    indexes: set[int] = set()
    for start, end in ranges:
        for index in range(max(0, start - before), min(line_count - 1, end + after) + 1):
            indexes.add(index)
    return sorted(indexes)


def _search_lines(file, content, regex, request, only_matching, deadline):
    lines = _split_search_lines(content)
    if only_matching:
        return _only_matching_lines(file, lines, regex, request, deadline)
    matching = [i for i, line in enumerate(lines) if regex.search(line)]
    matched_set = set(matching)
    entries = [
        GrepEntry(file, i + 1, lines[i], i in matched_set, None)
        for i in _context_indexes(len(lines), [(i, i) for i in matching], request)
    ]
    return len(matching), entries


def _only_matching_lines(file, lines, regex, request, deadline):
    by_line: dict[int, list[GrepEntry]] = {}
    for line_index, line in enumerate(lines):
        if line_index % 256 == 0:
            _check_deadline(deadline)
        entries: list[GrepEntry] = []
        for match in regex.finditer(line):
            entries.extend(_only_matching_entries(file, line_index + 1, match.group()))
        if entries:
            by_line[line_index] = entries
    ranges = [(i, i) for i in sorted(by_line)]
    entries = []
    for line_index in _context_indexes(len(lines), ranges, request):
        if line_index in by_line:
            entries.extend(by_line[line_index])
        elif line_index not in by_line:
            entries.append(GrepEntry(file, line_index + 1, lines[line_index], False, None))
    # numMatches = 命中行数（与 rg match 事件数口径一致，Java 同）。
    return len(by_line), entries


def _search_multiline(file, content, regex, request, only_matching, deadline):
    lines = _split_search_lines(content)
    if only_matching:
        return _only_matching_multiline(file, content, regex, request, lines, deadline)
    entries: list[GrepEntry] = []
    match_count = 0
    for match in regex.finditer(content):
        _check_deadline(deadline)
        line_number = content.count("\n", 0, match.start()) + 1
        text = match.group()
        newline = _first_line_break(text)
        if newline >= 0:
            text = text[:newline]
        entries.append(GrepEntry(file, line_number, text, True, None))
        match_count += 1
    return match_count, entries


def _only_matching_multiline(file, content, regex, request, lines, deadline):
    by_line: dict[int, list[GrepEntry]] = {}
    ranges: list[tuple[int, int]] = []
    match_count = 0
    for match in regex.finditer(content):
        _check_deadline(deadline)
        start_line = content.count("\n", 0, match.start()) + 1
        for entry in _only_matching_entries(file, start_line, match.group()):
            line_index = (entry.line_number or start_line) - 1
            by_line.setdefault(line_index, []).append(entry)
        end_index = max(match.start(), match.end() - 1)
        end_line = content.count("\n", 0, end_index) + 1
        ranges.append((start_line - 1, end_line - 1))
        match_count += 1
    matched_indexes = set()
    for start, end in ranges:
        matched_indexes.update(range(start, end + 1))
    entries: list[GrepEntry] = []
    for line_index in _context_indexes(len(lines), ranges, request):
        if line_index in by_line:
            entries.extend(by_line[line_index])
        elif line_index not in matched_indexes:
            entries.append(GrepEntry(file, line_index + 1, lines[line_index], False, None))
    return match_count, entries


def _only_matching_entries(file, line_number, text):
    if not text:
        return [GrepEntry(file, line_number, "", True, None)]
    entries = []
    for index, part in enumerate(re.split(r"\r?\n", text)):
        if not part:
            continue
        entries.append(
            GrepEntry(file, None if line_number is None else line_number + index, part, True, None)
        )
    return entries


def _first_line_break(text: str) -> int:
    newline = text.find("\n")
    if newline < 0:
        return -1
    return newline - 1 if newline > 0 and text[newline - 1] == "\r" else newline


# ------------------------------------------------------------------
# ripgrep 主引擎
# ------------------------------------------------------------------


def split_ripgrep_glob_patterns(glob: str) -> list[str]:
    patterns: list[str] = []
    for raw in glob.strip().split():
        if "{" in raw and "}" in raw:
            patterns.append(raw)
            continue
        for part in raw.split(","):
            trimmed = part.strip()
            if trimmed:
                patterns.append(trimmed)
    return patterns


def _file_type_glob_patterns(type_name: str) -> list[str]:
    normalized = _normalize_file_type(type_name)
    if not re.fullmatch(r"[a-z0-9_+\-]+", normalized):
        return []
    extensions = TYPE_EXTENSION_MAP.get(normalized, ["." + normalized])
    patterns: list[str] = []
    for extension in extensions:
        patterns.append("*" + extension)
        patterns.append("**/*" + extension)
    return patterns


def _search_with_ripgrep(ripgrep: str, request: GrepRequest, mode: str) -> GrepResult:
    started = time.monotonic()
    deadline = _deadline(request)
    _check_deadline(deadline)
    path = Path(request.path)
    if not path.exists():
        raise SearchError("grep_invalid_path", f"Grep search path does not exist: {path}")
    is_directory = path.is_dir()
    if not is_directory and not path.is_file():
        raise SearchError(
            "grep_invalid_path", f"Grep search path must be a file or directory: {path}"
        )
    output_root = path if is_directory else (path.parent or path)
    target = "." if is_directory else path.name

    args = [
        "--no-config", "--hidden", "--color", "never", "--no-heading",
        "--with-filename", "--max-columns", "500",
    ]
    for directory in sorted(VCS_DIRECTORIES):
        args += ["--glob", f"!{directory}", "--glob", f"!**/{directory}/**"]
    if request.multiline:
        args += ["-U", "--multiline-dotall"]
    if request.ignore_case:
        args.append("-i")
    if mode == "content":
        args.append("--json")
        if request.only_matching:
            args.append("--only-matching")
        if request.context is not None:
            args += ["-C", str(request.context)]
        else:
            if request.before_context is not None:
                args += ["-B", str(request.before_context)]
            if request.after_context is not None:
                args += ["-A", str(request.after_context)]
    else:
        args.append("-c")
    if request.glob and request.glob.strip():
        for pattern in split_ripgrep_glob_patterns(request.glob):
            args += ["--glob", pattern]
    if request.type and request.type.strip():
        for pattern in _file_type_glob_patterns(request.type):
            args += ["--glob", pattern]
    # denylist 排除放最后（rg 后写 glob 优先），结果再后过滤兜底。
    for name_pattern in DENIED_NAME_PATTERNS:
        args += ["--glob", f"!**/{name_pattern}"]
    for dir_name in sorted(DENIED_DIR_NAMES):
        args += ["--glob", f"!**/{dir_name}/**"]
    args += ["-e", request.pattern, "--", target]

    code, stdout, stderr = _run_ripgrep(ripgrep, args, output_root, deadline)
    if code == 2:
        raise _map_ripgrep_error(stderr, path, request.pattern)
    if code not in (0, 1):
        raise SearchError(
            "grep_io_error",
            f"ripgrep exited with code {code}: {stderr.strip() or 'unknown error'}",
        )
    glob_filters = _compile_glob_filters(request.glob, split_commas=True)
    if mode == "content":
        entries, files, num_matches = _parse_ripgrep_json(
            stdout, output_root, request, glob_filters, root_is_file=not is_directory
        )
    else:
        entries, files, num_matches = _parse_ripgrep_count(
            stdout, output_root, request, glob_filters, root_is_file=not is_directory
        )
    sorted_files = _sort_by_mtime([(file, _mtime_ms(file)) for file in files])
    return _finish(
        request, mode, started, sorted_files,
        [] if mode == "files_with_matches" else entries,
        num_matches, "ripgrep",
    )


def _run_ripgrep(ripgrep: str, args: list[str], cwd: Path, deadline: float):
    try:
        process = subprocess.Popen(
            [ripgrep, *args],
            cwd=str(cwd),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
    except OSError as error:
        raise _RipgrepRuntimeFailure(str(error)) from error
    remaining = max(0.0, deadline - time.monotonic())
    try:
        stdout_bytes, stderr_bytes = process.communicate(timeout=remaining)
    except subprocess.TimeoutExpired:
        process.kill()
        try:
            process.communicate(timeout=2)
        except subprocess.TimeoutExpired:
            pass
        raise SearchError(
            "grep_timeout",
            "Grep search timed out. Narrow the path, pattern, or file filters and retry.",
        ) from None
    return (
        process.returncode,
        stdout_bytes.decode("utf-8", errors="replace"),
        stderr_bytes.decode("utf-8", errors="replace"),
    )


def _map_ripgrep_error(stderr: str, path: Path, pattern: str) -> SearchError:
    message = stderr.strip() or f"ripgrep failed while searching {path}"
    normalized = message.lower()
    if (
        "regex parse error" in normalized
        or "error parsing regex" in normalized
        or "unclosed" in normalized
        or "look-around" in normalized
        or "lookahead" in normalized
    ):
        return SearchError(
            "grep_invalid_pattern", f"Invalid grep regular expression: {pattern}"
        )
    if "permission denied" in normalized or "os error 13" in normalized:
        return SearchError("grep_permission_denied", message)
    if "no such file" in normalized or "os error 2" in normalized:
        return SearchError("grep_invalid_path", message)
    return SearchError("grep_io_error", message)


def _keep_ripgrep_path(file, output_root, request, glob_filters, root_is_file) -> bool:
    relative = file.name if root_is_file else _relative_posix(output_root, file)
    if not _matches_glob_filters(glob_filters, relative, file.name):
        return False
    if request.type and request.type.strip() and not _matches_file_type(file, request.type):
        return False
    return not request.denied(_logical_for(request, output_root, file, root_is_file))


def _resolve_output_path(output_root: Path, raw_path: str) -> Path:
    raw = Path(raw_path)
    if raw.is_absolute():
        return raw
    without_dot = raw_path[2:] if raw_path.startswith("./") else raw_path
    return output_root / without_dot


def _strip_trailing_line_ending(value: str) -> str:
    if value.endswith("\r\n"):
        return value[:-2]
    if value.endswith("\n"):
        return value[:-1]
    return value


def _parse_ripgrep_json(stdout, output_root, request, glob_filters, *, root_is_file):
    entries: list[GrepEntry] = []
    files: list[Path] = []
    seen: set[Path] = set()
    num_matches = 0
    for line in stdout.split("\n"):
        if not line:
            continue
        try:
            event = json.loads(line)
        except json.JSONDecodeError as error:
            raise SearchError(
                "grep_io_error", "Failed to parse ripgrep JSON output"
            ) from error
        event_type = event.get("type")
        if event_type not in ("match", "context"):
            continue
        data = event.get("data") or {}
        raw_path = (data.get("path") or {}).get("text")
        if not raw_path:
            continue
        resolved = _resolve_output_path(output_root, raw_path)
        if not _keep_ripgrep_path(resolved, output_root, request, glob_filters, root_is_file):
            continue
        matched = event_type == "match"
        if matched:
            if resolved not in seen:
                seen.add(resolved)
                files.append(resolved)
            num_matches += 1
        if request.only_matching and matched:
            submatches = data.get("submatches") or []
            if submatches:
                for submatch in submatches:
                    text = ((submatch or {}).get("match") or {}).get("text") or ""
                    entries.extend(
                        _only_matching_entries(resolved, data.get("line_number"), text)
                    )
                continue
        text = (data.get("lines") or {}).get("text") or ""
        entries.append(
            GrepEntry(
                resolved,
                data.get("line_number"),
                _strip_trailing_line_ending(text),
                matched,
                None,
            )
        )
    return entries, files, num_matches


def _parse_ripgrep_count(stdout, output_root, request, glob_filters, *, root_is_file):
    entries: list[GrepEntry] = []
    files: list[Path] = []
    num_matches = 0
    for line in stdout.split("\n"):
        line = line.rstrip("\r")
        separator = line.rfind(":")
        if separator <= 0:
            continue
        raw_path = line[:separator]
        try:
            count = int(line[separator + 1 :].strip())
        except ValueError:
            continue
        if count <= 0:
            continue
        resolved = _resolve_output_path(output_root, raw_path)
        if not _keep_ripgrep_path(resolved, output_root, request, glob_filters, root_is_file):
            continue
        files.append(resolved)
        num_matches += count
        entries.append(GrepEntry(resolved, None, None, False, count))
    return entries, files, num_matches
