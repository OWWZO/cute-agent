# -*- coding: utf-8 -*-
"""cute-tool 全局 HMAC 鉴权契约（架构降熵 P0 批次3）。

覆盖：无签名 401、错签名 401、过期 timestamp 401、正确签名通过、
未配密钥时 loopback 放行 / 非 loopback 403、/health 与文件 preview 豁免、
multipart unsigned-body 签名、nonce 重放拒绝。
"""
from __future__ import annotations

import time
import uuid

import pytest
from fastapi import FastAPI, Request
from fastapi.responses import StreamingResponse
from fastapi.testclient import TestClient

from cute_tool.util import internal_auth
from cute_tool.util.internal_auth import CuteToolAuthMiddleware

SECRET = "test-shared-secret"


def _build_app() -> FastAPI:
    app = FastAPI()

    @app.get("/health")
    def health():
        return {"status": "ok"}

    @app.post("/v1/tool/echo")
    async def echo(request: Request):
        body = await request.body()
        return {"body": body.decode("utf-8")}

    @app.post("/v1/home/archive")
    def archive():
        def generate():
            yield b"PK-"
            yield b"zip-bytes"
        return StreamingResponse(generate(), media_type="application/zip")

    @app.post("/v1/file_tool/upload_file_data")
    async def upload(request: Request):
        form = await request.form()
        return {"requestId": form.get("requestId")}

    @app.get("/v1/file_tool/preview/{file_id}/{file_name:path}")
    def preview(file_id: str, file_name: str):
        return {"fileId": file_id, "fileName": file_name}

    app.add_middleware(CuteToolAuthMiddleware)
    return app


def _signed(secret, method, path, body=b"", *, timestamp=None, unsigned_body=False):
    ts = str(int(time.time())) if timestamp is None else str(timestamp)
    nonce = uuid.uuid4().hex
    signature = internal_auth.compute_signature(
        secret, method, path, ts, nonce, b"" if unsigned_body else body
    )
    headers = {
        internal_auth.HEADER_TIMESTAMP: ts,
        internal_auth.HEADER_NONCE: nonce,
        internal_auth.HEADER_SIGNATURE: signature,
    }
    if unsigned_body:
        headers[internal_auth.HEADER_BODY_MODE] = internal_auth.BODY_MODE_UNSIGNED
    return headers


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("CUTE_TOOL_SHARED_SECRET", SECRET)
    monkeypatch.delenv("CUTE_INTERNAL_EVENT_SECRET", raising=False)
    return TestClient(_build_app(), client=("127.0.0.1", 12345))


def test_unsigned_request_rejected_even_from_loopback(client):
    response = client.post("/v1/tool/echo", content=b"{}")
    assert response.status_code == 401
    assert response.json()["errorCode"] == "CUTE_TOOL_AUTH_FAILED"


def test_wrong_signature_rejected(client):
    headers = _signed("wrong-secret", "POST", "/v1/tool/echo", b"{}")
    response = client.post("/v1/tool/echo", content=b"{}", headers=headers)
    assert response.status_code == 401


def test_expired_timestamp_rejected(client):
    headers = _signed(
        SECRET, "POST", "/v1/tool/echo", b"{}",
        timestamp=int(time.time()) - 10_000,
    )
    response = client.post("/v1/tool/echo", content=b"{}", headers=headers)
    assert response.status_code == 401


def test_correct_signature_passes_and_body_replayed(client):
    body = b'{"hello":"world"}'
    headers = _signed(SECRET, "POST", "/v1/tool/echo", body)
    response = client.post("/v1/tool/echo", content=body, headers=headers)
    assert response.status_code == 200
    assert response.json()["body"] == body.decode("utf-8")


def test_tampered_body_rejected(client):
    headers = _signed(SECRET, "POST", "/v1/tool/echo", b'{"a":1}')
    response = client.post("/v1/tool/echo", content=b'{"a":2}', headers=headers)
    assert response.status_code == 401


def test_nonce_replay_rejected(client):
    body = b"{}"
    headers = _signed(SECRET, "POST", "/v1/tool/echo", body)
    assert client.post("/v1/tool/echo", content=body, headers=headers).status_code == 200
    assert client.post("/v1/tool/echo", content=body, headers=headers).status_code == 401


def test_health_and_preview_exempt(client):
    assert client.get("/health").status_code == 200
    assert client.get("/v1/file_tool/preview/s1/a.png").status_code == 200


def test_multipart_unsigned_body_signature_passes(client):
    headers = _signed(
        SECRET, "POST", "/v1/file_tool/upload_file_data", unsigned_body=True
    )
    response = client.post(
        "/v1/file_tool/upload_file_data",
        files={"file": ("a.txt", b"hello", "text/plain")},
        data={"requestId": "s1"},
        headers=headers,
    )
    assert response.status_code == 200
    assert response.json()["requestId"] == "s1"


def test_multipart_without_signature_rejected(client):
    response = client.post(
        "/v1/file_tool/upload_file_data",
        files={"file": ("a.txt", b"hello", "text/plain")},
        data={"requestId": "s1"},
    )
    assert response.status_code == 401


@pytest.fixture
def unconfigured(monkeypatch):
    monkeypatch.delenv("CUTE_TOOL_SHARED_SECRET", raising=False)
    monkeypatch.delenv("CUTE_INTERNAL_EVENT_SECRET", raising=False)
    return _build_app()


def test_unconfigured_loopback_allowed(unconfigured):
    client = TestClient(unconfigured, client=("127.0.0.1", 12345))
    assert client.post("/v1/tool/echo", content=b"{}").status_code == 200


def test_unconfigured_non_loopback_rejected(unconfigured):
    client = TestClient(unconfigured, client=("192.168.1.10", 12345))
    response = client.post("/v1/tool/echo", content=b"{}")
    assert response.status_code == 403
    assert response.json()["errorCode"] == "CUTE_TOOL_AUTH_NOT_CONFIGURED"
    # 健康探针在未配密钥时也不受来源限制。
    assert client.get("/health").status_code == 200


def test_internal_secret_fallback_enforces_auth(monkeypatch):
    monkeypatch.delenv("CUTE_TOOL_SHARED_SECRET", raising=False)
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "legacy-secret")
    client = TestClient(_build_app(), client=("127.0.0.1", 12345))
    assert client.post("/v1/tool/echo", content=b"{}").status_code == 401
    headers = _signed("legacy-secret", "POST", "/v1/tool/echo", b"{}")
    assert client.post("/v1/tool/echo", content=b"{}", headers=headers).status_code == 200


def test_streaming_response_not_cancelled_by_body_replay(client):
    # body 重放后不能伪造 http.disconnect：StreamingResponse 的
    # disconnect 监听会据此取消流，整包下载变 0 字节（第一批实测）。
    body = b'{"ownerId":"u1","path":""}'
    headers = _signed(SECRET, "POST", "/v1/home/archive", body)
    response = client.post("/v1/home/archive", content=body, headers=headers)
    assert response.status_code == 200
    assert response.content == b"PK-zip-bytes"
