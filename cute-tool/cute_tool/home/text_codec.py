# -*- coding: utf-8 -*-
"""工作区文本编解码与原子写（阶段 2 子段 A，移植 Java WorkspaceTextCodec）。

行为基准 cute Java 现状，唯一有意变更是毛病清单的 BOM 修法：
Java 版把 BOM 以 U+FEFF 留在解码内容里、靠内容本身写回；这里
解码剥离 BOM 并记 ``has_bom``，写回按原文件编码/BOM 保持——
全量 write 的新内容不带 U+FEFF 也不会丢 BOM，内容自带一个
U+FEFF 时剥掉再加，避免双 BOM。

编码识别顺序与 Java 一致：UTF-8 BOM -> UTF-16LE BOM -> 二进制
判定 -> 严格 UTF-8 -> GB2312/GBK/GB18030 往返校验（尾部容忍
丢弃至多 3 字节）。GB 系用标准库 codecs，不引入 chardet。
"""
from __future__ import annotations

import os
import stat as stat_module
import tempfile
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import Optional

from .models import HomeError


class UnsupportedTextError(HomeError):
    status_code = 400
    error_code = "HOME_UNSUPPORTED_ENCODING"


class TextTooLargeError(HomeError):
    status_code = 413
    error_code = "HOME_TOO_LARGE"


class Encoding(Enum):
    UTF8 = ("utf8", "utf-8")
    UTF16LE = ("utf16le", "utf-16-le")
    GB2312 = ("gb2312", "gb2312")
    GBK = ("gbk", "gbk")
    GB18030 = ("gb18030", "gb18030")

    def __init__(self, wire_name: str, codec: str):
        self.wire_name = wire_name
        self.codec = codec

    @classmethod
    def from_wire_name(cls, name: Optional[str]) -> Optional["Encoding"]:
        if not name:
            return None
        for encoding in cls:
            if encoding.wire_name == name.lower():
                return encoding
        return None


class LineEndings(Enum):
    LF = "lf"
    CRLF = "crlf"


@dataclass(frozen=True)
class DecodedText:
    content: str  # 已剥 BOM、换行归一为 LF
    encoding: Encoding
    line_endings: LineEndings
    size_bytes: int
    raw_bytes: bytes
    has_bom: bool = False


_UTF8_BOM = b"\xef\xbb\xbf"
_UTF16LE_BOM = b"\xff\xfe"


def has_utf8_bom(data: bytes) -> bool:
    return data.startswith(_UTF8_BOM)


def has_utf16le_bom(data: bytes) -> bool:
    return data.startswith(_UTF16LE_BOM)


def looks_like_binary(data: bytes) -> bool:
    if not data:
        return False
    control = 0
    for value in data:
        if value == 0:
            return True
        if value < 0x09 or (0x0D < value < 0x20):
            control += 1
    return control / len(data) > 0.3


def _decodes_as_utf8(data: bytes) -> bool:
    try:
        data.decode("utf-8")
        return True
    except UnicodeDecodeError:
        return False


def _is_valid_utf8(data: bytes, allow_trailing_partial: bool) -> bool:
    if allow_trailing_partial and data:
        for drop in range(0, min(3, len(data)) + 1):
            candidate = data if drop == 0 else data[: len(data) - drop]
            if _decodes_as_utf8(candidate):
                return True
        return False
    return _decodes_as_utf8(data)


def _round_trips_with_optional_trailing_drop(data: bytes, encoding: Encoding) -> bool:
    if not data:
        return True
    for drop in range(0, min(3, len(data)) + 1):
        candidate = data if drop == 0 else data[: len(data) - drop]
        if not candidate:
            continue
        try:
            decoded = candidate.decode(encoding.codec)
            encoded = decoded.encode(encoding.codec)
        except (UnicodeDecodeError, UnicodeEncodeError):
            continue
        if encoded == candidate:
            return True
    return False


def detect_encoding(data: bytes, *, allow_trailing_partial: bool = False) -> Encoding:
    if has_utf8_bom(data):
        return Encoding.UTF8
    if has_utf16le_bom(data):
        return Encoding.UTF16LE
    if looks_like_binary(data):
        raise UnsupportedTextError("Unsupported or binary text encoding")
    if _is_valid_utf8(data, allow_trailing_partial):
        return Encoding.UTF8
    for legacy in (Encoding.GB2312, Encoding.GBK, Encoding.GB18030):
        if _round_trips_with_optional_trailing_drop(data, legacy):
            return legacy
    raise UnsupportedTextError("Unsupported or binary text encoding")


def detect_line_endings(content: str) -> LineEndings:
    crlf = 0
    lf = 0
    for index, char in enumerate(content):
        if char != "\n":
            continue
        if index > 0 and content[index - 1] == "\r":
            crlf += 1
        else:
            lf += 1
    return LineEndings.CRLF if crlf > lf else LineEndings.LF


def normalize_line_endings(content: Optional[str]) -> Optional[str]:
    return None if content is None else content.replace("\r\n", "\n")


def apply_line_endings(content: str, line_endings: Optional[LineEndings]) -> str:
    if line_endings is None:
        return content
    normalized = normalize_line_endings(content)
    assert normalized is not None
    return normalized.replace("\n", "\r\n") if line_endings is LineEndings.CRLF else normalized


def decode(data: bytes) -> DecodedText:
    encoding = detect_encoding(data)
    has_bom = (encoding is Encoding.UTF8 and has_utf8_bom(data)) or (
        encoding is Encoding.UTF16LE and has_utf16le_bom(data)
    )
    raw = data.decode(encoding.codec, errors="replace") if encoding not in (
        Encoding.UTF8,
        Encoding.UTF16LE,
    ) else data.decode(encoding.codec)
    if has_bom and raw.startswith("\ufeff"):
        raw = raw[1:]
    endings = detect_line_endings(raw)
    return DecodedText(
        content=normalize_line_endings(raw) or "",
        encoding=encoding,
        line_endings=endings,
        size_bytes=len(data),
        raw_bytes=data,
        has_bom=has_bom,
    )


def encode(
    content: str,
    encoding: Optional[Encoding] = None,
    line_endings: Optional[LineEndings] = None,
    *,
    has_bom: bool = False,
) -> bytes:
    """编码写回。``has_bom`` 为原文件 BOM 保持开关（毛病修法）。

    内容自带前导 U+FEFF 时视为 BOM 意图：剥掉后按 has_bom 或
    自带意图加回恰好一个，不产生双 BOM。新文件（encoding=None）
    内容带 U+FEFF 与 Java 版一样落成 BOM 字节。
    """
    target = encoding or Encoding.UTF8
    text = content
    content_bom = text.startswith("\ufeff")
    if content_bom:
        text = text[1:]
    want_bom = has_bom or (encoding is None and content_bom)
    with_endings = apply_line_endings(text, line_endings)
    if target in (Encoding.UTF8, Encoding.UTF16LE):
        body = with_endings.encode(target.codec)
    else:
        try:
            body = with_endings.encode(target.codec)
        except UnicodeEncodeError as error:
            raise HomeError(f"Content cannot be encoded as {target.wire_name}") from error
        if body.decode(target.codec, errors="replace") != with_endings:
            raise HomeError(f"Content cannot be encoded as {target.wire_name}")
    if want_bom and target is Encoding.UTF8:
        return _UTF8_BOM + body
    if want_bom and target is Encoding.UTF16LE:
        return _UTF16LE_BOM + body
    return body


def read_text(path: Path, max_bytes: Optional[int] = None) -> DecodedText:
    size = path.stat().st_size
    if max_bytes is not None and size > max_bytes:
        raise TextTooLargeError(
            f"File content ({format_file_size(size)}) exceeds maximum allowed size "
            f"({format_file_size(max_bytes)}). Use offset and limit parameters to read "
            "specific portions of the file, or search for specific content instead of "
            "reading the whole file."
        )
    data = path.read_bytes()
    decoded = decode(data)
    return DecodedText(
        decoded.content, decoded.encoding, decoded.line_endings, size, data, decoded.has_bom
    )


def atomic_write(target: Path, content: bytes) -> None:
    """同目录临时文件 + fsync + os.replace；失败删临时文件报错不降级。

    symlink 目标拒绝（与 Java 一致）；已有文件权限位保留。
    """
    normalized = Path(os.path.abspath(target))
    if normalized.is_symlink():
        raise HomeError(
            f"Refusing to write through symlink: {normalized}. "
            "Resolve the symlink and pass the real target path explicitly."
        )
    parent = normalized.parent
    parent.mkdir(parents=True, exist_ok=True)
    existing_mode: Optional[int] = None
    try:
        existing_mode = stat_module.S_IMODE(os.lstat(normalized).st_mode)
    except OSError:
        existing_mode = None
    fd, temp_name = tempfile.mkstemp(
        dir=str(parent), prefix=f".{normalized.name}.tmp.", suffix=f".{os.getpid()}"
    )
    temp = Path(temp_name)
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(content)
            handle.flush()
            os.fsync(handle.fileno())
        if existing_mode is not None:
            try:
                os.chmod(temp, existing_mode)
            except OSError:
                pass  # Windows 权限模型不同，保留默认
        os.replace(temp, normalized)
    except BaseException:
        try:
            temp.unlink(missing_ok=True)
        except OSError:
            pass
        raise


def format_file_size(size: int) -> str:
    if size < 1024:
        return f"{size}B"
    if size < 1024 * 1024:
        return f"{_format_unit(size / 1024.0)}KB"
    return f"{_format_unit(size / (1024.0 * 1024.0))}MB"


def _format_unit(value: float) -> str:
    if value == round(value):
        return str(int(value))
    text = f"{value:.1f}"
    return text[:-2] if text.endswith(".0") else text
