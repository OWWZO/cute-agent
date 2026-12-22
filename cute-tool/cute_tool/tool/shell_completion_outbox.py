# -*- coding: utf-8 -*-
"""Shell 完成事件 Outbox 投递器：先落 SQLite，再回调 Java ingest，失败按退避重试。"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import threading
import time
import urllib.error
import urllib.request
import uuid
from typing import Any, Callable, Dict, Optional, Tuple

from loguru import logger

try:  # 与 api/tool.py 保持一致：sandbox 进程也要能读到 cute-tool/.env
    from dotenv import load_dotenv

    load_dotenv()
except Exception:  # pragma: no cover - dotenv 缺失时只依赖进程环境变量
    pass

from cute_tool.tool.shell_session_ledger import ShellSessionLedger

DELIVERY_PENDING = "pending"
DELIVERY_DELIVERING = "delivering"
DELIVERY_DELIVERED = "delivered"
DELIVERY_DEAD = "dead"

_DEFAULT_MAX_ATTEMPTS = 10
_RETRY_BACKOFF_SECONDS = (2.0, 5.0, 15.0, 60.0, 300.0)
_CLAIM_LEASE_SECONDS = 30.0
_HTTP_TIMEOUT_SECONDS = 5.0


def get_ingest_base_url() -> str:
    return (os.getenv("CUTE_JAVA_INGEST_URL") or "").strip().rstrip("/")


def get_internal_secret() -> str:
    return (os.getenv("CUTE_INTERNAL_EVENT_SECRET") or "").strip()


def is_callback_enabled() -> bool:
    return bool(get_ingest_base_url() and get_internal_secret())


def _max_attempts() -> int:
    raw = (os.getenv("CUTE_COMPLETION_MAX_ATTEMPTS") or "").strip()
    try:
        value = int(raw)
    except ValueError:
        return _DEFAULT_MAX_ATTEMPTS
    return max(1, value)


def retry_delay_seconds(attempts: int) -> float:
    index = max(0, int(attempts) - 1)
    return _RETRY_BACKOFF_SECONDS[min(index, len(_RETRY_BACKOFF_SECONDS) - 1)]


def sign_request(secret: str, timestamp: str, nonce: str, body: bytes) -> str:
    message = f"{timestamp}\n{nonce}\n".encode("utf-8") + body
    return hmac.new(secret.encode("utf-8"), message, hashlib.sha256).hexdigest()


def build_envelope(item: Dict[str, Any]) -> Dict[str, Any]:
    """把 completion 行转成 Java 统一事件信封（camelCase）。"""
    seq = int(item["seq"])
    session_id = str(item.get("sessionId") or "")
    command_id = item.get("commandId")
    exit_code = item.get("exitCode")
    status = item.get("status")
    completed_at = float(item.get("completedAt") or time.time())
    payload = {
        "seq": seq,
        "sessionId": session_id,
        "commandId": command_id,
        "ownerKey": item.get("ownerKey"),
        "scopeId": item.get("scopeId"),
        "status": status,
        "exitCode": exit_code,
        "output": item.get("output") or "",
        "syncWarning": item.get("syncWarning"),
        "completedAt": completed_at,
        "background": bool(item.get("background")),
        "completionKind": item.get("completionKind") or "session",
        "syncPending": bool(item.get("syncPending")),
        "commandStatus": item.get("commandStatus"),
    }
    exit_text = "unknown" if exit_code is None else str(exit_code)
    summary = (
        f"后台 shell 会话 {session_id} 已结束：status={status}, exitCode={exit_text}"
    )
    return {
        "eventId": item.get("eventId") or f"shell-completion-{seq}",
        "idempotencyKey": item.get("idempotencyKey")
        or f"shell:{session_id}:{command_id or '-'}:{seq}",
        "source": "shell",
        "type": "shell.completed",
        "occurredAt": int(completed_at * 1000),
        "subject": {"taskId": session_id},
        "summary": summary,
        "payload": payload,
        "trustLevel": "INTERNAL",
        "deliveryMode": "WAKE_NOW",
    }


def classify_response(status_code: int, error_code: Optional[str]) -> str:
    """把对端响应映射成投递动作：只有 payload 本身非法才进死信。"""
    if 200 <= status_code < 300:
        return "delivered"
    if status_code in (408, 425, 429) or status_code >= 500:
        return "retry"
    if status_code in (401, 403, 409):
        # 凭据未配置/错误、任务尚未注册：都是外部前置条件，修好即可恢复。
        return "retry"
    if error_code == "INVALID_EVENT":
        return "dead"
    if status_code in (400, 413, 422):
        return "dead"
    return "retry"


def _post_json(url: str, body: bytes, headers: Dict[str, str]) -> Tuple[int, str]:
    request = urllib.request.Request(
        url=url,
        data=body,
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=_HTTP_TIMEOUT_SECONDS) as response:
        text = response.read().decode("utf-8", errors="replace")
        return int(getattr(response, "status", 200)), text


def _read_error_body(exc: urllib.error.HTTPError) -> str:
    try:
        raw = exc.read()
    except Exception:
        return ""
    if isinstance(raw, bytes):
        return raw.decode("utf-8", errors="replace")[:4096]
    return str(raw)[:4096]


def _error_code(body: str) -> Optional[str]:
    try:
        parsed = json.loads(body)
    except Exception:
        return None
    if isinstance(parsed, dict):
        value = parsed.get("errorCode")
        return str(value) if value else None
    return None


def _deliver_envelope(
    base_url: str,
    secret: str,
    envelope: Dict[str, Any],
    post_fn: Optional[Callable[[str, bytes, Dict[str, str]], Tuple[int, str]]] = None,
) -> Tuple[int, str]:
    body = json.dumps(envelope, ensure_ascii=False, separators=(",", ":")).encode(
        "utf-8"
    )
    timestamp = str(int(time.time()))
    nonce = uuid.uuid4().hex
    signature = sign_request(secret, timestamp, nonce, body)
    headers = {
        "Content-Type": "application/json",
        "X-Cute-Timestamp": timestamp,
        "X-Cute-Nonce": nonce,
        "X-Cute-Signature": signature,
    }
    sender = post_fn or _post_json
    return sender(f"{base_url}/internal/events/ingest", body, headers)


def deliver_completion(
    seq: int,
    *,
    ledger: ShellSessionLedger,
    now: Optional[float] = None,
    post_fn: Optional[Callable[[str, bytes, Dict[str, str]], Tuple[int, str]]] = None,
) -> str:
    """认领并投递一条 completion；返回 delivered / retry / dead / skipped / disabled。"""
    base_url = get_ingest_base_url()
    secret = get_internal_secret()
    if not base_url or not secret:
        return "disabled"

    current = time.time() if now is None else now
    row = ledger.get_completion(seq)
    if row is None or row.get("deliveryState") == DELIVERY_DELIVERED:
        return "skipped"
    if not ledger.claim_completion(seq, now=current, lease_seconds=_CLAIM_LEASE_SECONDS):
        return "skipped"

    envelope = build_envelope(row)
    attempts = int(row.get("attempts") or 0) + 1
    try:
        status_code, response_body = _deliver_envelope(
            base_url, secret, envelope, post_fn=post_fn
        )
        action = classify_response(status_code, _error_code(response_body))
        if action == "delivered":
            ledger.mark_completion_delivered(seq, now=current)
            logger.info(
                "[shell-completion] delivered seq={} event_id={} status={}",
                seq,
                envelope["eventId"],
                status_code,
            )
            return "delivered"
        if action == "dead":
            ledger.mark_completion_dead(seq, f"HTTP {status_code}")
            logger.error(
                "[shell-completion] dead seq={} event_id={} error=HTTP {} error_code={}",
                seq,
                envelope["eventId"],
                status_code,
                _error_code(response_body),
            )
            return "dead"
        return _handle_failure(
            ledger,
            seq,
            envelope,
            attempts,
            f"HTTP {status_code}",
            current,
            count_attempt=status_code not in (401, 403, 409),
        )
    except urllib.error.HTTPError as exc:
        code = int(exc.code or 0)
        body = _read_error_body(exc)
        error_code = _error_code(body)
        action = classify_response(code, error_code)
        if action == "dead":
            ledger.mark_completion_dead(seq, f"HTTP {code}")
            logger.error(
                "[shell-completion] dead seq={} event_id={} error={} error_code={}",
                seq,
                envelope["eventId"],
                f"HTTP {code}",
                error_code,
            )
            return "dead"
        return _handle_failure(
            ledger,
            seq,
            envelope,
            attempts,
            f"HTTP {code}",
            current,
            count_attempt=code not in (401, 403, 409),
        )
    except Exception as exc:
        error = f"{type(exc).__name__}: {exc}"
        return _handle_failure(ledger, seq, envelope, attempts, error, current)


def _handle_failure(
    ledger: ShellSessionLedger,
    seq: int,
    envelope: Dict[str, Any],
    attempts: int,
    error: str,
    now: float,
    *,
    count_attempt: bool = True,
) -> str:
    if count_attempt and attempts >= _max_attempts():
        ledger.mark_completion_dead(seq, error)
        logger.error(
            "[shell-completion] dead seq={} event_id={} attempts={} error={}",
            seq,
            envelope["eventId"],
            attempts,
            error,
        )
        return "dead"
    next_retry_at = now + retry_delay_seconds(attempts if count_attempt else 1)
    ledger.mark_completion_retry(seq, error, next_retry_at)
    logger.warning(
        "[shell-completion] retry seq={} event_id={} attempts={} next_retry_in={}s error={}",
        seq,
        envelope["eventId"],
        attempts,
        round(next_retry_at - now, 1),
        error,
    )
    return "retry"


class ShellCompletionOutbox:
    """按需启动的投递 worker；多进程下靠 SQLite 认领租约互斥。"""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._wake = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._stop = False
        self._ledger: Optional[ShellSessionLedger] = None

    def bind(self, ledger: ShellSessionLedger) -> None:
        with self._lock:
            self._ledger = ledger

    def notify(self, seq: Optional[int] = None) -> None:
        if not is_callback_enabled():
            return
        with self._lock:
            if self._ledger is None:
                return
            if self._thread is None or not self._thread.is_alive():
                self._stop = False
                self._thread = threading.Thread(
                    target=self._loop,
                    name="shell-completion-outbox",
                    daemon=True,
                )
                self._thread.start()
        self._wake.set()

    def deliver_due(
        self,
        *,
        ledger: Optional[ShellSessionLedger] = None,
        limit: int = 20,
        now: Optional[float] = None,
        post_fn: Optional[Callable[[str, bytes, Dict[str, str]], Tuple[int, str]]] = None,
    ) -> int:
        target_ledger = ledger or self._ledger
        if target_ledger is None:
            return 0
        rows = target_ledger.pending_completions(limit=limit, now=now)
        delivered = 0
        for row in rows:
            result = deliver_completion(
                int(row["seq"]),
                ledger=target_ledger,
                now=now,
                post_fn=post_fn,
            )
            if result in ("delivered", "dead"):
                delivered += 1
        return delivered

    def _loop(self) -> None:
        while not self._stop:
            try:
                self.deliver_due()
            except Exception as exc:  # pragma: no cover - 后台线程兜底
                logger.warning(
                    "[shell-completion] worker scan failed err={}: {}",
                    type(exc).__name__,
                    exc,
                )
            self._wake.wait(2.0)
            self._wake.clear()

    def stop(self) -> None:
        with self._lock:
            self._stop = True
            self._wake.set()


_outbox = ShellCompletionOutbox()


def get_shell_completion_outbox() -> ShellCompletionOutbox:
    return _outbox
