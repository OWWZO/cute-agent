# -*- coding: utf-8 -*-
"""Exa / Parallel 远程 MCP URL 抓取器。"""

import asyncio
import json
import os
from typing import Any

import aiohttp

from cute_tool.tool.search_component.time_filter import (
    normalize_published_date,
)
from cute_tool.tool.document_fetch.models import (
    DocumentProviderContent,
    DocumentProviderError,
    read_limited_text,
)
from cute_tool.tool.document_fetch.url_router import detected_type_for_url


class _McpFetchFetcher:
    provider = ""
    display_name = ""
    tool_name = ""
    default_url = ""
    url_env = ""

    def __init__(self, proxy: str = ""):
        self.proxy = proxy
        self.endpoint = (
            (os.getenv(self.url_env) or "").strip() or self.default_url
        )

    async def fetch(self, url: str, timeout_seconds: int) -> DocumentProviderContent:
        detected_type = detected_type_for_url(url)
        payload = {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {
                "name": self.tool_name,
                "arguments": self._arguments(url),
            },
        }
        headers = {
            "Accept": "application/json, text/event-stream",
            "Content-Type": "application/json",
            "User-Agent": "Cute-agent",
        }
        client_timeout = aiohttp.ClientTimeout(total=timeout_seconds or 30)
        request_kwargs: dict[str, Any] = {}
        if self.proxy:
            request_kwargs["proxy"] = self.proxy

        try:
            async with aiohttp.ClientSession(
                timeout=client_timeout, headers=headers
            ) as session:
                async with session.post(
                    self.endpoint,
                    json=payload,
                    **request_kwargs,
                ) as response:
                    response_text = await read_limited_text(
                        response,
                        provider=self.provider,
                        detected_type=detected_type,
                        display_name=self.display_name or self.provider,
                    )
                    if response.status < 200 or response.status >= 300:
                        raise DocumentProviderError(
                            f"{self.display_name} 文档读取失败",
                            error_code="DOCUMENT_PROVIDER_FAILED",
                            provider=self.provider,
                            detected_type=detected_type,
                            upstream_status=response.status,
                            details={"responseStatus": response.status},
                        )
        except DocumentProviderError:
            raise
        except (asyncio.TimeoutError, TimeoutError) as exc:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取超时",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={"contentType": "application/octet-stream"},
            ) from exc
        except aiohttp.ClientError as exc:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={"exceptionType": type(exc).__name__},
            ) from exc

        text = self._extract_text(response_text, detected_type)
        return self._parse_content(text, url, detected_type)

    def _arguments(self, url: str) -> dict[str, Any]:
        raise NotImplementedError

    def _parse_content(
        self, text: str, url: str, detected_type: str
    ) -> DocumentProviderContent:
        raise NotImplementedError

    def _extract_text(
        self, response_text: str, detected_type: str
    ) -> str:
        raw = (response_text or "").strip()
        if not raw:
            raise DocumentProviderError(
                f"{self.display_name} 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )

        envelope: Any = None
        if raw.startswith("{"):
            try:
                envelope = json.loads(raw)
            except json.JSONDecodeError as exc:
                raise DocumentProviderError(
                    f"{self.display_name} 文档读取响应无法解析",
                    error_code="DOCUMENT_PROVIDER_FAILED",
                    provider=self.provider,
                    detected_type=detected_type,
                ) from exc
        else:
            for line in raw.splitlines():
                if not line.startswith("data:"):
                    continue
                data = line[5:].strip()
                if not data:
                    continue
                try:
                    candidate = json.loads(data)
                except json.JSONDecodeError:
                    continue
                if isinstance(candidate, dict) and (
                    "result" in candidate or "error" in candidate
                ):
                    envelope = candidate
                    if "result" in candidate:
                        break

        if not isinstance(envelope, dict):
            raise DocumentProviderError(
                f"{self.display_name} 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )
        if envelope.get("error"):
            raise DocumentProviderError(
                f"{self.display_name} 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                details={"rpcError": envelope.get("error")},
            )

        result = envelope.get("result")
        if not isinstance(result, dict):
            raise DocumentProviderError(
                f"{self.display_name} 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )
        if result.get("isError"):
            raise DocumentProviderError(
                f"{self.display_name} 文档读取失败",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )
        content = result.get("content")
        if not isinstance(content, list):
            raise DocumentProviderError(
                f"{self.display_name} 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )
        for item in content:
            if not isinstance(item, dict):
                continue
            text = str(item.get("text") or "").strip()
            if text:
                return text
        raise DocumentProviderError(
            f"{self.display_name} 文档读取结果为空",
            error_code="DOCUMENT_PROVIDER_FAILED",
            provider=self.provider,
            detected_type=detected_type,
        )


class ExaMcpFetchFetcher(_McpFetchFetcher):
    """调用 Exa 远程 MCP 的 web_fetch_exa 工具。"""

    provider = "exa-mcp"
    display_name = "Exa MCP"
    tool_name = "web_fetch_exa"
    default_url = "https://mcp.exa.ai/mcp"
    url_env = "EXA_MCP_URL"
    max_characters = 20_000

    def _arguments(self, url: str) -> dict[str, Any]:
        return {
            "urls": [url],
            "maxCharacters": self.max_characters,
        }

    def _parse_content(
        self, text: str, url: str, detected_type: str
    ) -> DocumentProviderContent:
        lines = text.splitlines()
        title = ""
        final_url = url
        published = ""
        author = ""
        favicon = ""
        index = 0
        if lines and lines[0].startswith("# "):
            candidate = lines[0][2:].strip()
            if candidate and candidate.lower() not in {"(no title)", "no title"}:
                title = candidate
            index = 1

        while index < len(lines):
            line = lines[index].strip()
            if not line:
                index += 1
                break
            if line.startswith("URL:"):
                final_url = line[4:].strip() or url
            elif line.startswith("Published:"):
                published = line[10:].strip()
            elif line.startswith("Author:"):
                author = line[7:].strip()
            elif line.startswith("Favicon:"):
                favicon = line[8:].strip()
            index += 1

        content = "\n".join(lines[index:]).strip()
        if not content:
            content = "\n".join(lines).strip()
        if not content:
            raise DocumentProviderError(
                "Exa MCP 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )

        return DocumentProviderContent(
            title=title,
            final_url=final_url,
            content=content,
            content_format="markdown",
            content_source=self.provider,
            metadata={
                "provider": self.provider,
                "url": final_url,
                "title": title,
                "author": author,
                "publishedDate": normalize_published_date(published),
                "faviconUrl": favicon or None,
            },
        )


class ParallelMcpFetchFetcher(_McpFetchFetcher):
    """调用 Parallel 远程 MCP 的 web_fetch 工具。"""

    provider = "parallel-mcp"
    display_name = "Parallel MCP"
    tool_name = "web_fetch"
    default_url = "https://search.parallel.ai/mcp"
    url_env = "PARALLEL_MCP_URL"

    def _arguments(self, url: str) -> dict[str, Any]:
        return {
            "urls": [url],
            "full_content": True,
        }

    def _parse_content(
        self, text: str, url: str, detected_type: str
    ) -> DocumentProviderContent:
        try:
            payload = json.loads(text)
        except json.JSONDecodeError as exc:
            raise DocumentProviderError(
                "Parallel MCP 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            ) from exc
        if not isinstance(payload, dict):
            raise DocumentProviderError(
                "Parallel MCP 文档读取响应无法解析",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )

        rows = payload.get("results")
        if not isinstance(rows, list) or not rows:
            errors = payload.get("errors")
            upstream_status = None
            if (
                isinstance(errors, list)
                and errors
                and isinstance(errors[0], dict)
                and isinstance(errors[0].get("http_status_code"), int)
            ):
                upstream_status = errors[0]["http_status_code"]
            details = {"errors": errors} if errors else {}
            raise DocumentProviderError(
                "Parallel MCP 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
                upstream_status=upstream_status,
                details=details,
            )

        row = rows[0] if isinstance(rows[0], dict) else {}
        content = str(row.get("full_content") or "").strip()
        if not content:
            excerpts = row.get("excerpts")
            if isinstance(excerpts, list):
                content = "\n\n".join(
                    str(value).strip()
                    for value in excerpts
                    if str(value).strip()
                )
            elif isinstance(excerpts, str):
                content = excerpts.strip()
        if not content:
            raise DocumentProviderError(
                "Parallel MCP 文档读取结果为空",
                error_code="DOCUMENT_PROVIDER_FAILED",
                provider=self.provider,
                detected_type=detected_type,
            )

        final_url = str(row.get("url") or url)
        return DocumentProviderContent(
            title=str(row.get("title") or "").strip(),
            final_url=final_url,
            content=content,
            content_format="markdown",
            content_source=self.provider,
            metadata={
                "provider": self.provider,
                "url": final_url,
                "title": str(row.get("title") or "").strip(),
                "author": str(row.get("author") or "").strip(),
                "publishedDate": normalize_published_date(
                    row.get("publishedDate") or row.get("published_date")
                ),
                "faviconUrl": row.get("faviconUrl") or row.get("favicon"),
            },
        )
