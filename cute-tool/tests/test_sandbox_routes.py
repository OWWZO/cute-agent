# -*- coding: utf-8 -*-
import unittest
from unittest.mock import AsyncMock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.api.sandbox_routes import router
from cute_tool.tool.direct_code_execution import WorkspaceRootNotAllowedError
from cute_tool.tool.user_sandbox_manager import (
    SandboxBindingLostError,
    SandboxBindingUnavailableError,
)


class SandboxRoutesTest(unittest.TestCase):
    def setUp(self):
        app = FastAPI()
        app.include_router(router, prefix="/v1/tool")
        self.client = TestClient(app)

    def _post_code_execution(self, request_id: str):
        return self.client.post(
            "/v1/tool/code_execution",
            json={
                "requestId": request_id,
                "source": "answer = 1",
            },
        )

    def _post_bash(self, request_id: str):
        return self.client.post(
            "/v1/tool/bash",
            json={
                "requestId": request_id,
                "command": "pwd",
                "workspaceRoot": "D:/tmp/workspace",
            },
        )

    def _post_desktop_open(self, request_id: str):
        return self.client.post(
            "/v1/tool/desktop_session/open",
            json={
                "requestId": request_id,
                "ownerKey": "user:one",
                "ttlSeconds": 600,
            },
        )

    def test_should_return_forbidden_for_disallowed_workspace(self):
        with patch(
            "cute_tool.tool.direct_code_execution.execute_code",
            new=AsyncMock(
                side_effect=WorkspaceRootNotAllowedError(
                    "workspaceRoot is outside allowed workspace roots"
                )
            ),
        ):
            response = self._post_code_execution(
                "req-code-workspace-denied"
            )

        self.assertEqual(403, response.status_code)
        body = response.json()
        self.assertEqual(403, body["code"])
        self.assertEqual(
            "WORKSPACE_ROOT_NOT_ALLOWED", body["errorCode"]
        )
        self.assertEqual(
            "req-code-workspace-denied", body["requestId"]
        )

    def test_should_return_bad_request_for_invalid_code_execution_request(self):
        with patch(
            "cute_tool.tool.direct_code_execution.execute_code",
            new=AsyncMock(side_effect=ValueError("invalid workspaceFile")),
        ):
            response = self._post_code_execution(
                "req-code-invalid-request"
            )

        self.assertEqual(400, response.status_code)
        body = response.json()
        self.assertEqual(
            "INVALID_CODE_EXECUTION_REQUEST", body["errorCode"]
        )
        self.assertEqual("req-code-invalid-request", body["requestId"])

    def test_should_hide_unexpected_error_details(self):
        with patch(
            "cute_tool.tool.direct_code_execution.execute_code",
            new=AsyncMock(side_effect=RuntimeError("internal secret")),
        ):
            response = self._post_code_execution(
                "req-code-internal-error"
            )

        self.assertEqual(500, response.status_code)
        body = response.json()
        self.assertEqual("CODE_EXECUTION_FAILED", body["errorCode"])
        self.assertNotIn("internal secret", body["message"])

    def test_should_return_gone_when_bound_sandbox_is_lost(self):
        with patch(
            "cute_tool.tool.direct_code_execution.execute_code",
            new=AsyncMock(
                side_effect=SandboxBindingLostError(
                    "user:one", "sandbox-1", "not found"
                )
            ),
        ):
            response = self._post_code_execution("req-sandbox-lost")

        self.assertEqual(410, response.status_code)
        body = response.json()
        self.assertEqual("SANDBOX_BINDING_LOST", body["errorCode"])
        self.assertEqual("req-sandbox-lost", body["requestId"])

    def test_should_return_unavailable_when_sandbox_connect_fails(self):
        with patch(
            "cute_tool.tool.bash_sandbox.run_bash_sandbox",
            new=AsyncMock(
                side_effect=SandboxBindingUnavailableError(
                    "user:one", "sandbox-1", "network down"
                )
            ),
        ):
            response = self._post_bash("req-sandbox-unavailable")

        self.assertEqual(503, response.status_code)
        body = response.json()
        self.assertEqual("SANDBOX_BINDING_UNAVAILABLE", body["errorCode"])
        self.assertEqual("req-sandbox-unavailable", body["requestId"])

    def test_should_return_structured_500_for_unexpected_bash_error(self):
        with patch(
            "cute_tool.tool.bash_sandbox.run_bash_sandbox",
            new=AsyncMock(side_effect=RuntimeError("internal secret")),
        ):
            response = self._post_bash("req-bash-internal-error")

        self.assertEqual(500, response.status_code)
        body = response.json()
        self.assertEqual("BASH_SANDBOX_FAILED", body["errorCode"])
        self.assertEqual("req-bash-internal-error", body["requestId"])
        self.assertEqual("bash sandbox failed", body["message"])
        self.assertNotIn("internal secret", body["message"])

    def test_should_return_gone_for_desktop_binding_lost(self):
        with patch(
            "cute_tool.tool.desktop_session.open_desktop_session",
            side_effect=SandboxBindingLostError(
                "user:one", "sandbox-1", "not found"
            ),
        ):
            response = self._post_desktop_open("req-desktop-lost")

        self.assertEqual(410, response.status_code)
        body = response.json()
        self.assertEqual("SANDBOX_BINDING_LOST", body["errorCode"])
        self.assertEqual("req-desktop-lost", body["requestId"])

    def test_should_return_unavailable_for_desktop_binding_unavailable(self):
        with patch(
            "cute_tool.tool.desktop_session.open_desktop_session",
            side_effect=SandboxBindingUnavailableError(
                "user:one", "sandbox-1", "sandbox paused"
            ),
        ):
            response = self._post_desktop_open("req-desktop-unavailable")

        self.assertEqual(503, response.status_code)
        body = response.json()
        self.assertEqual("SANDBOX_BINDING_UNAVAILABLE", body["errorCode"])
        self.assertEqual("req-desktop-unavailable", body["requestId"])


if __name__ == "__main__":
    unittest.main()
