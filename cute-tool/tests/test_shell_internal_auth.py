# -*- coding: utf-8 -*-
from __future__ import annotations

import hashlib
import hmac
import time
import uuid

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api import shell_routes
from cute_tool.tool import shell_session as module
from cute_tool.tool.shell_session_ledger import ShellSessionLedger
from cute_tool.util import internal_auth


@pytest.fixture
def client(monkeypatch):
    ledger = ShellSessionLedger(":memory:")
    registry = module.ShellSessionRegistry(ledger)
    monkeypatch.setattr(shell_routes, "get_shell_session_registry", lambda: registry)
    app = FastAPI()
    app.include_router(shell_routes.router, prefix="/v1/shell")
    return TestClient(app), ledger, registry


def _signed_headers(secret: str, method: str, path: str, body: bytes = b""):
    timestamp = str(int(time.time()))
    nonce = uuid.uuid4().hex
    signature = internal_auth.compute_signature(
        secret, method, path, timestamp, nonce, body
    )
    return {
        internal_auth.HEADER_TIMESTAMP: timestamp,
        internal_auth.HEADER_NONCE: nonce,
        internal_auth.HEADER_SIGNATURE: signature,
    }


def test_signature_matches_fixed_cross_language_vector():
    # 与 Java InternalEventSecurityTest 使用同一组输入
    signature = internal_auth.compute_signature(
        "test-secret",
        "GET",
        "/v1/shell/completions/pending?limit=100",
        "1700000000",
        "nonce-abc",
        b"",
    )
    assert signature == (
        "1c6e356e132be707ef32357a54def64b271435359375def01a988272b48653e6"
    )


def test_completion_endpoints_require_signature(client, monkeypatch):
    test_client, ledger, _ = client
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    ledger.append_completion(
        session_id="sh_1",
        command_id="cmd_1",
        owner_key="u",
        scope_id="s",
        status="exited",
        exit_code=0,
        output="secret-output",
        sync_warning=None,
        completed_at=time.time(),
        background=True,
    )

    response = test_client.get("/v1/shell/completions/pending")
    assert response.status_code == 401
    assert "secret-output" not in response.text
    assert "ownerKey" not in response.text


def test_completion_ack_requires_signature_and_keeps_state(client, monkeypatch):
    test_client, ledger, _ = client
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    seq = ledger.append_completion(
        session_id="sh_1",
        command_id="cmd_1",
        owner_key="u",
        scope_id="s",
        status="exited",
        exit_code=0,
        output="x",
        sync_warning=None,
        completed_at=time.time(),
        background=True,
    )

    response = test_client.post(f"/v1/shell/completions/{seq}/ack")
    assert response.status_code == 401
    assert ledger.get_completion(seq)["deliveryState"] == "pending"


def test_signed_pending_and_ack_succeed(client, monkeypatch):
    test_client, ledger, _ = client
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    seq = ledger.append_completion(
        session_id="sh_1",
        command_id="cmd_1",
        owner_key="u",
        scope_id="s",
        status="idle",
        exit_code=0,
        output="ok",
        sync_warning=None,
        completed_at=time.time(),
        background=True,
        completion_kind="command",
    )

    path = "/v1/shell/completions/pending?limit=100"
    response = test_client.get(
        path, headers=_signed_headers("secret", "GET", path)
    )
    assert response.status_code == 200
    assert response.json()[0]["envelope"]["payload"]["completionKind"] == "command"

    ack_path = f"/v1/shell/completions/{seq}/ack"
    ack = test_client.post(
        ack_path, headers=_signed_headers("secret", "POST", ack_path, b"")
    )
    assert ack.status_code == 200
    assert ack.json()["ok"] is True
    assert ledger.get_completion(seq)["deliveryState"] == "delivered"


def test_bulk_completion_export_endpoint_is_removed(client, monkeypatch):
    test_client, _, _ = client
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    response = test_client.get(
        "/v1/shell/completions?since=0",
        headers=_signed_headers("secret", "GET", "/v1/shell/completions?since=0"),
    )
    assert response.status_code in (404, 405)


@pytest.mark.parametrize("session_id", ["a/b", "x" * 65])
def test_traversal_session_id_is_rejected(client, monkeypatch, session_id):
    test_client, ledger, _ = client
    monkeypatch.setenv("CUTE_INTERNAL_EVENT_SECRET", "secret")
    seq = ledger.append_completion(
        session_id="sh_1",
        command_id="cmd_1",
        owner_key="u",
        scope_id="s",
        status="exited",
        exit_code=0,
        output="x",
        sync_warning=None,
        completed_at=time.time(),
        background=True,
    )
    response = test_client.post(
        f"/v1/shell/sessions/{session_id}/input",
        json={"ownerKey": "u", "scopeId": "s", "chars": ""},
    )
    assert response.status_code in (400, 404)
    assert ledger.get_completion(seq)["deliveryState"] == "pending"


def test_service_rejects_traversal_session_id_before_any_io():
    with pytest.raises(module.ShellSessionError) as error:
        module.require_valid_session_id("../completions/1/ack?")
    assert error.value.error_code == "SHELL_SESSION_ID_INVALID"
