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
    body_hash = hashlib.sha256(body or b"").hexdigest()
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
    expected = compute_signature(
        secret, method, path_with_query, str(timestamp).strip(),
        str(nonce).strip(), body,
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
