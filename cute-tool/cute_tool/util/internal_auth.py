# -*- coding: utf-8 -*-
"""内部服务调用的 HMAC 签名：把方法、路径、时间戳、nonce 与 body 一起绑定。

与 Java ``InternalEventSecurity.signScopedHex`` 必须逐字节一致，
跨语言向量见 ``tests/test_shell_internal_auth.py``。
"""

from __future__ import annotations

import hashlib
import hmac
import os
import threading
import time
from typing import Optional

from loguru import logger

HEADER_TIMESTAMP = "X-Cute-Timestamp"
HEADER_NONCE = "X-Cute-Nonce"
HEADER_SIGNATURE = "X-Cute-Signature"

_NONCE_LOCK = threading.Lock()
_NONCES: dict[str, int] = {}
_DEFAULT_TIMESTAMP_WINDOW_SECONDS = 300


class InternalAuthError(RuntimeError):
    def __init__(self, error_code: str, message: str, status_code: int):
        super().__init__(message)
        self.error_code = error_code
        self.status_code = status_code


def get_internal_secret() -> str:
    """shell completion 控制面密钥：与全局共享密钥同源，避免两套签名头打架。

    优先 CUTE_TOOL_SHARED_SECRET，未配时回退既有 CUTE_INTERNAL_EVENT_SECRET，
    这样只配了旧变量的部署升级后全局鉴权自动生效、Java 侧也用同一回退。
    """
    return get_shared_secret()


def get_shared_secret() -> str:
    """Java -> cute-tool 全局共享密钥（CUTE_TOOL_SHARED_SECRET）。

    未配时回退 CUTE_INTERNAL_EVENT_SECRET（既有内部事件共享密钥）；
    两者都空表示未配置鉴权，此时中间件只放行 loopback 来源。
    """
    shared = (os.getenv("CUTE_TOOL_SHARED_SECRET") or "").strip()
    if shared:
        return shared
    return (os.getenv("CUTE_INTERNAL_EVENT_SECRET") or "").strip()


def get_timestamp_window_seconds() -> int:
    raw = (os.getenv("CUTE_INTERNAL_TIMESTAMP_WINDOW_SECONDS") or "").strip()
    try:
        return max(1, int(raw))
    except ValueError:
        return _DEFAULT_TIMESTAMP_WINDOW_SECONDS


def compute_signature(
    secret: str,
    method: str,
    path_with_query: str,
    timestamp: str,
    nonce: str,
    body: bytes,
) -> str:
    return compute_signature_with_hash(
        secret, method, path_with_query, timestamp, nonce,
        hashlib.sha256(body or b"").hexdigest())


def compute_signature_with_hash(
    secret: str,
    method: str,
    path_with_query: str,
    timestamp: str,
    nonce: str,
    body_hash: str,
) -> str:
    canonical = "\n".join(
        [method.upper(), path_with_query, timestamp, nonce, body_hash]
    )
    return hmac.new(
        secret.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256
    ).hexdigest()


def _remember_nonce(nonce: str, now: int, window: int) -> bool:
    with _NONCE_LOCK:
        if len(_NONCES) >= 4096:
            expired = [
                key for key, seen_at in _NONCES.items() if now - seen_at > window
            ]
            for key in expired:
                _NONCES.pop(key, None)
        if nonce in _NONCES:
            return False
        _NONCES[nonce] = now
        return True


def verify_signature(
    secret: str,
    method: str,
    path_with_query: str,
    timestamp: Optional[str],
    nonce: Optional[str],
    signature: Optional[str],
    body: bytes,
    window_seconds: int,
    *,
    body_hash: Optional[str] = None,
) -> bool:
    if not secret or not timestamp or not nonce or not signature:
        return False
    try:
        ts = int(str(timestamp).strip())
    except ValueError:
        return False
    now = int(time.time())
    window = max(1, int(window_seconds))
    if abs(now - ts) > window:
        return False
    expected = compute_signature_with_hash(
        secret, method, path_with_query, str(timestamp).strip(),
        str(nonce).strip(),
        body_hash or hashlib.sha256(body or b"").hexdigest(),
    )
    if not hmac.compare_digest(expected, str(signature).strip().lower()):
        return False
    return _remember_nonce(str(nonce).strip(), now, window)


def require_internal_signature(
    request,
    body: bytes,
    *,
    secret: str,
    window_seconds: int,
) -> None:
    """校验内部签名；失败抛 ``InternalAuthError``，由路由统一转成 JSON 错误。"""
    if not secret:
        raise InternalAuthError(
            "INTERNAL_AUTH_NOT_CONFIGURED",
            "internal auth secret is not configured",
            503,
        )
    path_with_query = request.url.path
    if request.url.query:
        path_with_query = f"{path_with_query}?{request.url.query}"
    verified = verify_signature(
        secret,
        request.method,
        path_with_query,
        request.headers.get(HEADER_TIMESTAMP),
        request.headers.get(HEADER_NONCE),
        request.headers.get(HEADER_SIGNATURE),
        body,
        window_seconds,
    )
    if not verified:
        logger.warning(
            "[internal-auth] rejected method={} path={}",
            request.method,
            path_with_query,
        )
        raise InternalAuthError(
            "INTERNAL_AUTH_FAILED",
            "internal signature verification failed",
            401,
        )

HEADER_BODY_MODE = "X-Cute-Body-Mode"
BODY_MODE_UNSIGNED = "unsigned"

# 浏览器直连的文件预览/下载（UI 以 <img>/链接形式加载，无法带签名头）；
# 豁免全局 HMAC 不等于无票直读：file_manage 路由层校验签名票
# （kind/requestId/fileName/exp），home preview 同理认票。
# 阶段3直连：upload/preview 只认签名票（票据即鉴权），全局HMAC豁免这两条；
# 其余 /v1/home/* 仍走内网HMAC。旧sessionId公开URL随此下线。
_EXEMPT_GET_PREFIXES = ("/v1/file_tool/download/", "/v1/file_tool/preview/", "/v1/home/transfer/preview")
_EXEMPT_PUT_PREFIXES = ("/v1/home/transfer/upload",)

# 大 body 路由的 Content-Length 上限（入口预检，读 body 前 413）：
# 直传三条与旧 file_tool 上传都是单文件 500MB 口径，multipart
# 额外留 1MB 表单开销。其余路由全局上限 550MB 兜底防 spool
# 落盘被无界 body 打满（验签在读完 body 后，必须先限长）。
_MAX_UPLOAD_BYTES = 500 * 1024 * 1024
_LARGE_BODY_LIMITS = (
    ("/v1/home/transfer/upload", _MAX_UPLOAD_BYTES),
    ("/v1/home/transfer/artifact", _MAX_UPLOAD_BYTES),
    ("/v1/home/transfer/parse-skill", _MAX_UPLOAD_BYTES),
    ("/v1/file_tool/upload_file_data", _MAX_UPLOAD_BYTES + 1024 * 1024),
    ("/v1/file_tool/upload_file", _MAX_UPLOAD_BYTES),
)
_GLOBAL_BODY_LIMIT = _MAX_UPLOAD_BYTES + 50 * 1024 * 1024
_SPOOL_MEMORY_BYTES = 1024 * 1024


def _body_limit_for(path: str) -> int:
    for prefix, limit in _LARGE_BODY_LIMITS:
        if path.startswith(prefix):
            return limit
    return _GLOBAL_BODY_LIMIT


def build_signed_headers(
    method: str,
    path_with_query: str,
    body: bytes = b"",
    *,
    secret: str | None = None,
    unsigned_body: bool = False,
) -> dict[str, str]:
    """为 Python 内部自调用（oss_utils / init_db）生成签名头；未配密钥返回空。"""
    import uuid

    resolved = get_shared_secret() if secret is None else secret.strip()
    if not resolved:
        return {}
    timestamp = str(int(time.time()))
    nonce = uuid.uuid4().hex
    signature = compute_signature(
        resolved,
        method,
        path_with_query,
        timestamp,
        nonce,
        b"" if unsigned_body else body,
    )
    headers = {
        HEADER_TIMESTAMP: timestamp,
        HEADER_NONCE: nonce,
        HEADER_SIGNATURE: signature,
    }
    if unsigned_body:
        headers[HEADER_BODY_MODE] = BODY_MODE_UNSIGNED
    return headers


def is_loopback_host(host: str | None) -> bool:
    if not host:
        return False
    normalized = host.strip().strip("[]").lower()
    if normalized == "localhost":
        return True
    import ipaddress

    try:
        return ipaddress.ip_address(normalized).is_loopback
    except ValueError:
        return False


class _BodyTooLarge(Exception):
    pass


class CuteToolAuthMiddleware:
    """cute-tool 全局 HMAC 鉴权（纯 ASGI，避免 BaseHTTPMiddleware 缓冲流式上传）。

    - 配置了共享密钥：所有请求强制验签（loopback 不豁免，防本机其他进程冒用；
      Java 侧拦截器统一签名，联调链路不受影响）。
    - 未配置密钥：只放行 loopback 来源，非 loopback 403；启动时另有告警日志。
    - 豁免：/health（探针）、OPTIONS（CORS 预检不执行工具）、
      GET 文件 preview/download（浏览器直连，见 _EXEMPT_GET_PREFIXES）。
    - multipart / X-Cute-Body-Mode: unsigned 的流式 body 无法在发送前预签
      body hash，签名只绑定 method+path+timestamp+nonce（body 完整性不覆盖，
      仍须持有密钥才能伪造）；其余请求签名绑定完整 body。
    - nonce 去重为进程内存储：多 worker 时跨 worker 重放窗口为时间窗（300s），
      与既有 shell completion 鉴权同一限制。
    """

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope.get("type") != "http":
            await self.app(scope, receive, send)
            return
        method = str(scope.get("method") or "").upper()
        path = str(scope.get("path") or "")
        headers = {
            key.decode("latin-1").lower(): value.decode("latin-1")
            for key, value in scope.get("headers") or []
        }
        limit = _body_limit_for(path)
        raw_length = headers.get("content-length")
        if raw_length is not None:
            try:
                declared_length = int(raw_length)
            except ValueError:
                declared_length = -1
            if declared_length > limit:
                await self._reject(
                    send, 413, "HOME_UPLOAD_TOO_LARGE",
                    f"request body exceeds {limit} bytes limit")
                return
        if self._is_exempt(method, path):
            await self.app(scope, receive, send)
            return
        secret = get_shared_secret()
        if not secret:
            client = scope.get("client") or (None, None)
            if is_loopback_host(client[0] if client else None):
                await self.app(scope, receive, send)
            else:
                logger.warning(
                    "[cute-tool-auth] rejected non-loopback request without "
                    "configured secret method={} path={} client={}",
                    method, path, client[0] if client else None,
                )
                await self._reject(
                    send, 403, "CUTE_TOOL_AUTH_NOT_CONFIGURED",
                    "cute-tool shared secret is not configured; "
                    "only loopback clients are allowed",
                )
            return
        query = (scope.get("query_string") or b"").decode("latin-1")
        path_with_query = f"{path}?{query}" if query else path
        unsigned_body = (
            headers.get(HEADER_BODY_MODE.lower()) == BODY_MODE_UNSIGNED
            or headers.get("content-type", "").lower().startswith("multipart/form-data")
        )
        if unsigned_body:
            verified = verify_signature(
                secret, method, path_with_query,
                headers.get(HEADER_TIMESTAMP.lower()),
                headers.get(HEADER_NONCE.lower()),
                headers.get(HEADER_SIGNATURE.lower()),
                b"", get_timestamp_window_seconds(),
            )
            if not verified:
                await self._reject_unauthorized(send, method, path_with_query)
                return
            scope["cute_tool_auth_verified"] = True
            await self.app(scope, receive, send)
            return
        try:
            body_hash, replay_receive, cleanup = await self._spool_body(
                receive, limit)
        except _BodyTooLarge:
            await self._reject(
                send, 413, "HOME_UPLOAD_TOO_LARGE",
                f"request body exceeds {limit} bytes limit")
            return
        verified = verify_signature(
            secret, method, path_with_query,
            headers.get(HEADER_TIMESTAMP.lower()),
            headers.get(HEADER_NONCE.lower()),
            headers.get(HEADER_SIGNATURE.lower()),
            b"", get_timestamp_window_seconds(), body_hash=body_hash,
        )
        if not verified:
            cleanup()
            await self._reject_unauthorized(send, method, path_with_query)
            return
        # 路由层（如 shell completion）据此跳过二次验签，避免 nonce 被判重放。
        scope["cute_tool_auth_verified"] = True
        try:
            await self.app(scope, replay_receive, send)
        finally:
            cleanup()

    @staticmethod
    def _is_exempt(method: str, path: str) -> bool:
        if path == "/health" or method == "OPTIONS":
            return True
        if method == "GET" and path.startswith(_EXEMPT_GET_PREFIXES):
            return True
        return method == "PUT" and path.startswith(_EXEMPT_PUT_PREFIXES)

    @staticmethod
    async def _spool_body(receive, limit: int):
        """流式读 body：增量算哈希验签，超 1MB 落临时文件不进内存。

        返回 (body_hash, replay_receive, cleanup)。实际字节超
        limit（无 Content-Length 的分块流）中途抛 _BodyTooLarge
        并删临时文件。replay 按 1MB 分块喂给下游路由。
        """
        import os
        import tempfile

        digest = hashlib.sha256()
        total = 0
        memory = bytearray()
        spool = None
        spool_path = None
        try:
            while True:
                message = await receive()
                if message.get("type") == "http.disconnect":
                    break
                chunk = message.get("body") or b""
                total += len(chunk)
                if total > limit:
                    raise _BodyTooLarge()
                digest.update(chunk)
                if spool is not None:
                    spool.write(chunk)
                elif total > _SPOOL_MEMORY_BYTES:
                    fd, spool_path = tempfile.mkstemp(
                        prefix="cute-tool-body-")
                    spool = os.fdopen(fd, "wb")
                    spool.write(memory)
                    spool.write(chunk)
                    memory = bytearray()
                else:
                    memory.extend(chunk)
                if not message.get("more_body"):
                    break
        except BaseException:
            if spool is not None:
                spool.close()
            if spool_path:
                try:
                    os.unlink(spool_path)
                except OSError:
                    pass
            raise
        if spool is not None:
            spool.close()
        body = bytes(memory)
        state = {"sent": False, "handle": None, "done": False}

        def cleanup():
            if state["handle"] is not None:
                state["handle"].close()
                state["handle"] = None
            if spool_path:
                try:
                    os.unlink(spool_path)
                except OSError:
                    pass

        async def replay_receive():
            if state["done"]:
                # body 重放完后透传真实 receive：不能伪造
                # http.disconnect，StreamingResponse 的 disconnect
                # 监听会据此取消流（整包下载变 0 字节）。真实断开
                # 时 uvicorn 会在此送 disconnect。
                return await receive()
            if spool_path is None:
                state["done"] = True
                return {"type": "http.request", "body": body,
                        "more_body": False}
            if state["handle"] is None:
                state["handle"] = open(spool_path, "rb")
            chunk = state["handle"].read(_SPOOL_MEMORY_BYTES)
            if not chunk:
                state["done"] = True
                cleanup()
                return {"type": "http.request", "body": b"",
                        "more_body": False}
            return {"type": "http.request", "body": chunk,
                    "more_body": True}

        return digest.hexdigest(), replay_receive, cleanup

    async def _reject_unauthorized(self, send, method: str, path_with_query: str):
        logger.warning(
            "[cute-tool-auth] rejected method={} path={}", method, path_with_query
        )
        await self._reject(
            send, 401, "CUTE_TOOL_AUTH_FAILED",
            "cute-tool signature verification failed",
        )

    @staticmethod
    async def _reject(send, status: int, error_code: str, message: str):
        import json

        payload = json.dumps(
            {"code": status, "message": message, "errorCode": error_code}
        ).encode("utf-8")
        await send({
            "type": "http.response.start",
            "status": status,
            "headers": [
                (b"content-type", b"application/json"),
                (b"content-length", str(len(payload)).encode("ascii")),
            ],
        })
        await send({"type": "http.response.body", "body": payload})
