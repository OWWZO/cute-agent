# -*- coding: utf-8 -*-
"""只按 URL 提示判断 PDF/Office/CSV，不发请求、不读文件头。"""

import os
from enum import Enum
from urllib.parse import parse_qs, unquote, urlparse


class DocumentRoute(Enum):
    HTML_OR_TEXT = "html_or_text"
    PDF = "pdf"
    DOC = "doc"
    DOCX = "docx"
    XLS = "xls"
    XLSX = "xlsx"
    PPT = "ppt"
    PPTX = "pptx"
    CSV = "csv"


_OFFICE_SUFFIXES = {
    ".doc": DocumentRoute.DOC,
    ".docx": DocumentRoute.DOCX,
    ".docm": DocumentRoute.DOCX,
    ".xls": DocumentRoute.XLS,
    ".xlsx": DocumentRoute.XLSX,
    ".xlsm": DocumentRoute.XLSX,
    ".ppt": DocumentRoute.PPT,
    ".pptx": DocumentRoute.PPTX,
    ".pptm": DocumentRoute.PPTX,
}
_DATA_SUFFIXES = {
    ".csv": DocumentRoute.CSV,
    ".tsv": DocumentRoute.CSV,
}
_FILE_QUERY_KEYS = ("file", "filename", "download")


def classify_document_url(url: str) -> DocumentRoute:
    """按路径后缀、完整路径段和少量查询参数做路由。"""
    parsed = urlparse(url)
    path = unquote(parsed.path or "").lower()
    segments = [segment for segment in path.split("/") if segment]
    query = parse_qs(parsed.query, keep_blank_values=True)

    if path.endswith(".pdf") or "pdf" in segments or "pdfs" in segments:
        return DocumentRoute.PDF
    if _query_matches(query, "format", "pdf") or _query_matches(query, "type", "pdf"):
        return DocumentRoute.PDF
    if any(_query_value_ends_with(query, key, ".pdf") for key in _FILE_QUERY_KEYS):
        return DocumentRoute.PDF
    if _content_disposition_is_pdf(query):
        return DocumentRoute.PDF

    for suffix, route in _OFFICE_SUFFIXES.items():
        if path.endswith(suffix):
            return route
    for suffix, route in _OFFICE_SUFFIXES.items():
        if _query_matches(query, "format", suffix[1:]) or _query_matches(
            query, "type", suffix[1:]
        ):
            return route
        if any(_query_value_ends_with(query, key, suffix) for key in _FILE_QUERY_KEYS):
            return route

    for suffix, route in _DATA_SUFFIXES.items():
        if path.endswith(suffix):
            return route
    for suffix, route in _DATA_SUFFIXES.items():
        if _query_matches(query, "format", suffix[1:]) or _query_matches(
            query, "type", suffix[1:]
        ):
            return route
        if any(_query_value_ends_with(query, key, suffix) for key in _FILE_QUERY_KEYS):
            return route

    return DocumentRoute.HTML_OR_TEXT


def detected_type_for_url(url: str) -> str:
    """返回 URL 提示出的文档类型，供 provider 错误信息使用。"""
    route = classify_document_url(url)
    if route is not DocumentRoute.HTML_OR_TEXT:
        return route.value
    path = unquote(urlparse(url).path or "").lower()
    suffix = os.path.splitext(path)[1].lstrip(".")
    if suffix:
        return suffix
    return "document"


def _query_values(query: dict[str, list[str]], key: str) -> list[str]:
    return [value.strip().lower() for value in query.get(key, []) if value]


def _query_matches(query: dict[str, list[str]], key: str, expected: str) -> bool:
    return expected in _query_values(query, key)


def _query_value_ends_with(
    query: dict[str, list[str]], key: str, suffix: str
) -> bool:
    return any(value.endswith(suffix) for value in _query_values(query, key))


def _content_disposition_is_pdf(query: dict[str, list[str]]) -> bool:
    """签名 URL 常把文件名放在 response-content-disposition 里。"""
    for value in query.get("response-content-disposition", []):
        normalized = unquote(value).lower()
        if "filename" in normalized and ".pdf" in normalized:
            return True
    return False
