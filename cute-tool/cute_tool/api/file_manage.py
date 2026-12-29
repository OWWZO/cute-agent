# -*- coding: utf-8 -*-
"""文件服务 HTTP API。

供 Java 主链路与前端调用：上传、列表、按 request 查文件、预览与下载。
注意：路径参数 file_id 当前实际传的是 request_id（历史兼容）。
"""

import hashlib
import mimetypes
import os
import re
from urllib.parse import quote, unquote

from fastapi import APIRouter, File, Form, Request, UploadFile
from fastapi.responses import JSONResponse, Response, FileResponse

from cute_tool.model.protocal import (
    FileRequest,
    FileListRequest,
    FileUploadRequest,
    FileRegisterRequest,
    get_file_id,
    get_legacy_file_id,
)
from cute_tool.util.middleware_util import RequestHandlerRoute
from cute_tool.db.file_table_op import (
    FileInfoOp,
    get_file_preview_url,
    get_file_download_url,
    normalize_stored_file_name,
    normalize_stored_relative_path,
)


router = APIRouter(route_class=RequestHandlerRoute)


def _check_file_ticket(request: Request, kind: str, file_id: str,
                       file_name: str) -> Response | None:
    """preview/download 无票直读拒绝：配了共享密钥必须带有效
    签名票（Python 生成的 URL 已带票，见 db/file_table_op）；
    未配密钥只放行 loopback，与全局鉴权口径一致。"""
    from cute_tool.home import HomeError
    from cute_tool.home.transfer import verify_file_access_ticket
    from cute_tool.util.internal_auth import get_shared_secret, is_loopback_host

    if not get_shared_secret():
        client = request.client.host if request.client else None
        if is_loopback_host(client):
            return None
        return Response(content="file ticket required", status_code=403)
    ticket = request.query_params.get("ticket") or ""
    try:
        verify_file_access_ticket(
            ticket, kind=kind, request_id=file_id, file_name=file_name)
    except HomeError:
        return Response(content="invalid or missing file ticket",
                        status_code=403)
    return None

mimetypes.add_type("model/gltf-binary", ".glb")
mimetypes.add_type("model/gltf+json", ".gltf")

_THREE_JS_URL = "https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js"
_THREE_JS_TAG = f'<script src="{_THREE_JS_URL}"></script>\n'
_THREE_SCRIPT_HINT = re.compile(
    r"(?is)<script\b[^>]*\bsrc\s*=\s*['\"][^'\"]*three(?:\.min)?\.js"
)
_THREE_USAGE_HINT = re.compile(
    r"(?is)(?:\bwindow\s*\.\s*THREE\b|\bTHREE\s*\.\s*[A-Za-z_$]|"
    r"\bfrom\s*['\"]three['\"]|three/addons/)"
)


def _inject_three_runtime(html: str) -> str:
    """Inject the legacy global Three.js runtime before authored scripts when needed."""
    if not _THREE_USAGE_HINT.search(html) or _THREE_SCRIPT_HINT.search(html):
        return html

    head_close = re.search(r"(?is)</head\s*>", html)
    if head_close:
        return html[: head_close.start()] + _THREE_JS_TAG + html[head_close.start() :]

    head_open = re.search(r"(?is)<head\b[^>]*>", html)
    if head_open:
        return html[: head_open.end()] + "\n" + _THREE_JS_TAG + html[head_open.end() :]

    return _THREE_JS_TAG + html


_RELATIVE_ATTR_RE = re.compile(
    r"(?i)(\b(?:src|href|poster|data)\s*=\s*)([\"'])([^\"']+)\2")


def _append_ticket_to_subresources(html: str, ticket: str) -> str:
    """HTML 子资源相对 URL 补票：浏览器按相对路径请求 assets 时
    带不上原 URL 的 ?ticket=，无票直读下线后必须改写。只动
    相对地址，绝对/协议/data/锚点地址原样保留。"""
    def repl(match: re.Match) -> str:
        url = match.group(3).strip()
        if (not url or url.startswith(("/", "#", "data:", "mailto:",
                                        "javascript:", "//"))
                or "://" in url or "ticket=" in url):
            return match.group(0)
        separator = "&" if "?" in url else "?"
        return (f"{match.group(1)}{match.group(2)}"
                f"{url}{separator}ticket={ticket}{match.group(2)}")

    return _RELATIVE_ATTR_RE.sub(repl, html)


def _build_html_preview_content(file_path: str, file_name: str,
                                ticket: str = "") -> bytes | None:
    """Return an injected HTML preview body, or None when the file needs no rewrite."""
    if not file_name.lower().endswith((".html", ".htm")):
        return None
    try:
        with open(file_path, "rb") as file:
            raw = file.read()
        html = raw.decode("utf-8")
    except (OSError, UnicodeDecodeError):
        return None
    preview = _inject_three_runtime(html)
    if ticket:
        preview = _append_ticket_to_subresources(preview, ticket)
    return preview.encode("utf-8") if preview != html else None


def _build_file_etag(stat_result: os.stat_result) -> str:
    """与 Starlette FileResponse 一致的 ETag：mtime + size。"""
    base = f"{stat_result.st_mtime}-{stat_result.st_size}"
    digest = hashlib.md5(base.encode(), usedforsecurity=False).hexdigest()
    return f'"{digest}"'


def _if_none_match_hits(if_none_match: str | None, etag: str) -> bool:
    """判断 If-None-Match 是否命中；兼容弱校验前缀与多值列表。"""
    if not if_none_match:
        return False
    for candidate in if_none_match.split(","):
        candidate = candidate.strip()
        if candidate == "*":
            return True
        if candidate.startswith("W/"):
            candidate = candidate[2:]
        if candidate == etag:
            return True
    return False


def _iter_path_suffix_candidates(relative_name: str) -> list[str]:
    """从完整相对路径逐段剥离目录：`a/b/c.png` → `b/c.png`、`c.png`。"""
    parts = relative_name.split("/")
    return ["/".join(parts[index:]) for index in range(1, len(parts)) if parts[index]]


async def _get_file_info_by_request_and_name(request_id: str, raw_file_name: str):
    """优先命中相对路径 file_id，再回退 basename 与历史算法。"""
    relative_name = None
    try:
        relative_name = normalize_stored_relative_path(raw_file_name)
        file_info = await FileInfoOp.get_by_file_id(
            file_id=get_file_id(request_id, relative_name)
        )
        if file_info:
            return file_info, relative_name
        # HTML 子资源由浏览器按 HTML 自身目录解析，可能多拼了一层 `reports/`。
        # 只在精确路径缺失时逐段剥离目录，且同一 request 内必须唯一命中；
        # 多个同名文件直接 404，避免把子页面资源换成另一份同名文件。
        for suffix in _iter_path_suffix_candidates(relative_name):
            exact_match = await FileInfoOp.get_by_request_id_and_filename(
                request_id, suffix
            )
            if exact_match:
                return exact_match, exact_match.filename
            matches = (
                await FileInfoOp.find_by_request_id_and_filename_suffix(
                    request_id, suffix
                )
            )
            if len(matches) > 1:
                return None, relative_name
            if len(matches) == 1:
                return matches[0], matches[0].filename
    except ValueError:
        relative_name = None
    normalized_file_name = normalize_stored_file_name(raw_file_name)
    file_info = await FileInfoOp.get_by_file_id(
        file_id=get_file_id(request_id, normalized_file_name)
    )
    if file_info:
        return file_info, normalized_file_name
    legacy_file_id = get_legacy_file_id(request_id, raw_file_name)
    file_info = await FileInfoOp.get_by_file_id(file_id=legacy_file_id)
    return file_info, relative_name or normalized_file_name


@router.post("/get_file")
async def get_file(body: FileRequest):
    """按 file_id 查询单个文件的预览/下载地址。"""
    # 查询接口只返回稳定地址和元数据，不把文件内容再次放进 JSON 响应。
    file_info = await FileInfoOp.get_by_file_id(file_id=body.file_id)
    if file_info:
        preview_url = get_file_preview_url(
            file_id=file_info.request_id, file_name=file_info.filename
        )
        download_url = get_file_download_url(
            file_id=file_info.request_id, file_name=file_info.filename
        )
        return JSONResponse(
            content={
                "ossUrl": download_url,
                "downloadUrl": download_url,
                "domainUrl": preview_url,
                "requestId": body.request_id,
                "fileName": body.file_name,
            }
        )
    else:
        raise Exception("file not found")


@router.post("/upload_file")
async def upload_file(body: FileUploadRequest):
    """JSON 方式上传文本内容并登记元数据。"""
    # 存储名必须先归一化，再参与 file_id 计算，保证同名文件在不同入口生成一致主键。
    body.file_name = normalize_stored_file_name(body.file_name)
    file_info = await FileInfoOp.add_by_content(
        filename=body.file_name,
        content=body.content,
        file_id=get_file_id(body.request_id, body.file_name),
        description=body.description,
        request_id=body.request_id,
    )
    preview_url = get_file_preview_url(
        file_id=file_info.request_id, file_name=file_info.filename
    )
    download_url = get_file_download_url(
        file_id=file_info.request_id, file_name=file_info.filename
    )
    return JSONResponse(
        content={
            "ossUrl": download_url,
            "downloadUrl": download_url,
            "domainUrl": preview_url,
            "fileSize": file_info.file_size,
        }
    )


@router.post("/upload_file_data")
async def upload_file_data(
    file: UploadFile = File(...),
    request_id: str = Form(alias="requestId"),
    relative_path: str | None = Form(default=None, alias="relativePath"),
):
    """multipart 二进制上传（工具产物、用户附件等）。"""
    # URL 解码后再清洗文件名，避免客户端编码差异导致落盘名和 file_id 不一致。
    file.filename = unquote(file.filename)
    file.filename = normalize_stored_file_name(file.filename)
    logical_name = normalize_stored_relative_path(relative_path or file.filename)
    file_id = get_file_id(request_id, logical_name)
    file_info = await FileInfoOp.add_by_file(
        file=file,
        file_id=file_id,
        request_id=request_id,
        relative_path=logical_name,
    )
    preview_url = get_file_preview_url(
        file_id=file_info.request_id, file_name=file_info.filename
    )
    download_url = get_file_download_url(
        file_id=file_info.request_id, file_name=file_info.filename
    )
    return JSONResponse(
        content={
            "downloadUrl": download_url,
            "domainUrl": preview_url,
            "fileSize": file_info.file_size,
            "fileName": file_info.filename,
            "relativePath": file_info.filename,
        }
    )


@router.post("/register_file")
async def register_file(body: FileRegisterRequest):
    """登记本地已有文件：不拷贝内容，只写元数据并返回预览/下载 URL。"""
    # register 只建立元数据指针，真实内容仍由 local_path 指向的文件提供。
    body.file_name = normalize_stored_relative_path(body.file_name)
    file_id = get_file_id(body.request_id, body.file_name)
    file_info = await FileInfoOp.add_by_existing_path(
        filename=body.file_name,
        local_path=body.local_path,
        file_id=file_id,
        description=body.description or "",
        request_id=body.request_id,
    )
    preview_url = get_file_preview_url(
        file_id=file_info.request_id, file_name=file_info.filename
    )
    download_url = get_file_download_url(
        file_id=file_info.request_id, file_name=file_info.filename
    )
    return JSONResponse(
        content={
            "ossUrl": download_url,
            "downloadUrl": download_url,
            "domainUrl": preview_url,
            "fileSize": file_info.file_size,
            "fileName": file_info.filename,
            "requestId": body.request_id,
        }
    )


@router.post("/get_file_list")
async def get_file_list(body: FileListRequest):
    """列出会话下全部文件，或按 filters 中的 file_id 过滤。"""
    # 没有 filters 时按会话聚合；有 filters 时按精确 file_id 查询，分别对应历史两种调用方式。
    if not body.filters:
        file_infos = await FileInfoOp.get_by_request_id(body.request_id)
    else:
        file_infos = await FileInfoOp.get_by_file_ids(
            file_ids=[f.file_id for f in body.filters]
        )
    if not file_infos:
        return JSONResponse(content={"results": [], "totalSize": 0})
    total_size = sum([f.file_size for f in file_infos])
    results = []
    for file_info in file_infos:
        preview_url = get_file_preview_url(
            file_id=file_info.request_id, file_name=file_info.filename
        )
        download_url = get_file_download_url(
            file_id=file_info.request_id, file_name=file_info.filename
        )
        results.append(
            {
                "ossUrl": download_url,
                "downloadUrl": download_url,
                "domainUrl": preview_url,
                "requestId": file_info.request_id,
                "fileName": file_info.filename,
            }
        )
    return JSONResponse(content={"results": results, "totalSize": total_size})


@router.get("/download/{file_id}/{file_name:path}")
async def download_file(request: Request, file_id: str, file_name: str):
    """下载文件。TODO：路径 file_id 实际是 request_id，后续统一改名。"""
    rejected = _check_file_ticket(request, "file_download", file_id, file_name)
    if rejected is not None:
        return rejected
    # file_id 参数在协议上仍承载 request_id，查询函数负责兼容新旧文件名算法。
    file_info, file_name = await _get_file_info_by_request_and_name(file_id, file_name)
    if not file_info or not os.path.exists(file_info.file_path):
        return Response(content="File not found", status_code=404)
    return FileResponse(file_info.file_path, filename=os.path.basename(file_name))


@router.get("/preview/{file_id}/{file_name:path}")
async def preview_file(request: Request, file_id: str, file_name: str):
    """浏览器内联预览；md 强制 text/markdown，未知类型走 attachment。

    响应带 ETag 且 `Cache-Control: no-cache`：浏览器每次复用前都会回来校验，
    命中时只回 304，不必重传整个文件；文件被重新生成时 mtime/size 变化会
    产生新 ETag，因此不会读到旧内容。
    """
    # TODO 目前 file_id 实际上是 request_id，后续统一修改
    rejected = _check_file_ticket(request, "file_preview", file_id, file_name)
    if rejected is not None:
        return rejected
    file_info, file_name = await _get_file_info_by_request_and_name(file_id, file_name)
    if not file_info or not os.path.exists(file_info.file_path):
        return Response(content="File not found", status_code=404)

    # HTML 允许在 iframe 中内联预览；CSP sandbox 仍然隔离同源权限。
    # 未知类型继续走附件，避免浏览器把任意二进制当页面执行。
    disposition = "inline"
    lower_name = file_name.lower()
    if lower_name.endswith((".html", ".htm")):
        content_type = "text/html"
    elif lower_name.endswith(".md"):
        content_type = "text/markdown"
    elif lower_name.endswith(".glb"):
        content_type = "model/gltf-binary"
    elif lower_name.endswith(".gltf"):
        content_type = "model/gltf+json"
    else:
        content_type, _ = mimetypes.guess_type(file_name)
    if not content_type:
        content_type = "application/octet-stream"
        disposition = "attachment"

    encoded_file_name = quote(file_name)

    common_headers = {
        "Content-Disposition": f"{disposition}; filename=\"{encoded_file_name}\"; filename*=UTF-8''{encoded_file_name}",
        # CORS 由 server 的 CORSMiddleware 白名单统一管，这里不再
        # 硬编码 Access-Control-Allow-Origin: *。
        "Cache-Control": "private, no-cache",
    }
    try:
        etag = _build_file_etag(os.stat(file_info.file_path))
    except OSError:
        etag = None
    if etag:
        common_headers["ETag"] = etag
        # 带 Range 的请求（pdf.js 分段拉取）必须走 206 分支：
        # 这里若回 304，调用方拿不到任何分段，等于把刚接通的流式加载打回去。
        has_range = bool(request.headers.get("range"))
        if not has_range and _if_none_match_hits(
            request.headers.get("if-none-match"), etag
        ):
            return Response(status_code=304, headers=common_headers)
    if lower_name.endswith((".html", ".htm")):
        # Agent 生成的 HTML 需要直接操作宿主页面的输入框和发送动作。
        common_headers["Content-Security-Policy"] = (
            "sandbox allow-scripts allow-forms allow-popups allow-same-origin"
        )
    injected_content = _build_html_preview_content(
        file_info.file_path, file_name,
        request.query_params.get("ticket") or "")
    if injected_content is not None:
        return Response(
            content=injected_content,
            media_type=content_type,
            headers=common_headers,
        )

    return FileResponse(
        file_info.file_path,
        filename=os.path.basename(file_name),
        media_type=content_type,
        headers=common_headers,
    )
