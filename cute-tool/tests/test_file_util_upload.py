# -*- coding: utf-8 -*-
import asyncio
import os
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from cute_tool.util.file_util import (
    _get_file_storage_target,
    upload_file,
    upload_file_by_path,
)


class _FakeResponse:
    def __init__(self, status: int, body: str):
        self.status = status
        self.body = body

    async def __aenter__(self):
        return self

    async def __aexit__(self, *_args):
        return False

    async def text(self):
        return self.body


class _FakeSession:
    def __init__(self, response):
        self.response = response
        self.posts = []
        self.gets = []

    async def __aenter__(self):
        return self

    async def __aexit__(self, *_args):
        return False

    def post(self, url, **kwargs):
        self.posts.append((url, kwargs))
        return self.response

    def get(self, url, **kwargs):
        # upload_file_by_path 成功后会 verify_uploaded_file 读回
        # download/preview 链接（614bfbc28），假会话需支持 GET。
        self.gets.append((url, kwargs))
        return _FakeResponse(200, "ok")


class _TimeoutSession(_FakeSession):
    def post(self, url, **kwargs):
        self.posts.append((url, kwargs))
        raise asyncio.TimeoutError()


class FileUtilUploadTest(unittest.IsolatedAsyncioTestCase):
    async def test_should_prefer_internal_file_server_for_container_uploads(self):
        with patch.dict(
            os.environ,
            {
                "FILE_SERVER_URL": "https://public.example/tool/v1/file_tool",
                "FILE_SERVER_INTERNAL_URL": "http://cute-tool:1601/v1/file_tool",
            },
            clear=False,
        ):
            self.assertEqual(
                _get_file_storage_target(),
                "http://cute-tool:1601/v1/file_tool",
            )

    async def test_should_write_utf8_long_file_name_to_local_storage(self):
        with tempfile.TemporaryDirectory(prefix="file-util-upload-") as storage_root:
            with patch.dict(os.environ, {"FILE_SERVER_URL": storage_root}, clear=False):
                result = await upload_file(
                    content="report",
                    file_name="测" * 120 + ".txt",
                    file_type="txt",
                    request_id="request-1",
                )

            target = Path(result["downloadUrl"])
            self.assertTrue(target.is_file())
            self.assertLessEqual(len(target.name.encode("utf-8")), 240)
            self.assertTrue(target.name.endswith(".txt"))

    async def test_should_report_http_error_before_parsing_empty_response(self):
        session = _FakeSession(_FakeResponse(500, ""))
        with (
            patch.dict(
                os.environ, {"FILE_SERVER_URL": "http://file-service"}, clear=False
            ),
            patch(
                "cute_tool.util.file_util.aiohttp.ClientSession",
                return_value=session,
            ),
        ):
            with self.assertRaisesRegex(
                RuntimeError, "text file upload failed with HTTP 500"
            ):
                await upload_file(
                    content="report",
                    file_name="analysis.md",
                    file_type="md",
                    request_id="request-1",
                )

    async def test_shared_workspace_file_should_register_without_reuploading(self):
        with tempfile.TemporaryDirectory(prefix="file-util-shared-") as storage_root:
            source = Path(storage_root) / "nested" / "report.txt"
            source.parent.mkdir()
            source.write_text("report", encoding="utf-8")
            expected_size = source.stat().st_size
            session = _FakeSession(
                _FakeResponse(
                    200,
                    json.dumps(
                        {
                            "ossUrl": "http://file-service/download/report.txt",
                            "downloadUrl": "http://file-service/download/report.txt",
                            "domainUrl": "http://file-service/preview/report.txt",
                        }
                    ),
                )
            )
            with (
                patch.dict(
                    os.environ,
                    {
                        "FILE_SERVER_INTERNAL_URL": "",
                        "FILE_SERVER_URL": "http://file-service/v1/file_tool",
                        "FILE_SAVE_PATH": storage_root,
                    },
                    clear=False,
                ),
                patch(
                    "cute_tool.util.file_util.aiohttp.ClientSession",
                    return_value=session,
                ),
            ):
                result = await upload_file_by_path(
                    str(source),
                    "request-1",
                    relative_path="nested/report.txt",
                )

        self.assertEqual(1, len(session.posts))
        url, kwargs = session.posts[0]
        self.assertTrue(url.endswith("/register_file"))
        payload = json.loads(kwargs["data"].decode("utf-8"))
        self.assertEqual("request-1", payload["requestId"])
        self.assertEqual("nested/report.txt", payload["fileName"])
        self.assertEqual(str(source.resolve()), payload["localPath"])
        self.assertEqual("nested/report.txt", result["relativePath"])
        self.assertEqual(expected_size, result["fileSize"])
        # 读回校验：download 与 preview 两个不同链接各 GET 一次。
        self.assertEqual(
            ["http://file-service/download/report.txt",
             "http://file-service/preview/report.txt"],
            [url for url, _ in session.gets],
        )

    async def test_external_file_should_still_upload_content(self):
        with tempfile.TemporaryDirectory(prefix="file-util-root-") as storage_root:
            with tempfile.TemporaryDirectory(
                prefix="file-util-external-"
            ) as external_root:
                source = Path(external_root) / "report.txt"
                source.write_text("report", encoding="utf-8")
                session = _FakeSession(
                    _FakeResponse(
                        200,
                        json.dumps(
                            {
                                "downloadUrl": "http://file-service/download/report.txt",
                                "domainUrl": "http://file-service/preview/report.txt",
                                "relativePath": "report.txt",
                            }
                        ),
                    )
                )
                with (
                    patch.dict(
                        os.environ,
                        {
                            "FILE_SERVER_INTERNAL_URL": "",
                            "FILE_SERVER_URL": "http://file-service/v1/file_tool",
                            "FILE_SAVE_PATH": storage_root,
                        },
                        clear=False,
                    ),
                    patch(
                        "cute_tool.util.file_util.aiohttp.ClientSession",
                        return_value=session,
                    ),
                ):
                    result = await upload_file_by_path(source.as_posix(), "request-1")

        self.assertEqual(1, len(session.posts))
        url, kwargs = session.posts[0]
        self.assertTrue(url.endswith("/upload_file_data"))
        self.assertLessEqual(kwargs["timeout"].total, 60)
        self.assertEqual("report.txt", result["relativePath"])
        self.assertEqual(
            ["http://file-service/download/report.txt",
             "http://file-service/preview/report.txt"],
            [url for url, _ in session.gets],
        )

    async def test_shared_file_registration_should_report_http_error(self):
        with tempfile.TemporaryDirectory(prefix="file-util-shared-error-") as storage_root:
            source = Path(storage_root) / "report.txt"
            source.write_text("report", encoding="utf-8")
            session = _FakeSession(_FakeResponse(500, "registration failed"))
            with (
                patch.dict(
                    os.environ,
                    {
                        "FILE_SERVER_INTERNAL_URL": "",
                        "FILE_SERVER_URL": "http://file-service/v1/file_tool",
                        "FILE_SAVE_PATH": storage_root,
                    },
                    clear=False,
                ),
                patch(
                    "cute_tool.util.file_util.aiohttp.ClientSession",
                    return_value=session,
                ),
            ):
                with self.assertRaisesRegex(
                    RuntimeError,
                    "binary file registration failed with HTTP 500",
                ):
                    await upload_file_by_path(source.as_posix(), "request-1")

    async def test_binary_upload_should_time_out_with_explicit_error(self):
        with tempfile.TemporaryDirectory(prefix="file-util-root-") as storage_root:
            with tempfile.TemporaryDirectory(
                prefix="file-util-timeout-"
            ) as external_root:
                source = Path(external_root) / "report.txt"
                source.write_text("report", encoding="utf-8")
                session = _TimeoutSession(_FakeResponse(200, "{}"))
                with (
                    patch.dict(
                        os.environ,
                        {
                            "FILE_SERVER_INTERNAL_URL": "",
                            "FILE_SERVER_URL": "http://file-service/v1/file_tool",
                            "FILE_SAVE_PATH": storage_root,
                        },
                        clear=False,
                    ),
                    patch(
                        "cute_tool.util.file_util.aiohttp.ClientSession",
                        return_value=session,
                    ),
                ):
                    with self.assertRaisesRegex(
                        TimeoutError,
                        "binary file upload timed out after 60s",
                    ):
                        await upload_file_by_path(source.as_posix(), "request-1")


_SIGNING_SECRET = "file-util-signing-secret"
_SIGNED_ENV = {
    "FILE_SERVER_INTERNAL_URL": "",
    "FILE_SERVER_URL": "http://file-service/v1/file_tool",
    "CUTE_TOOL_SHARED_SECRET": _SIGNING_SECRET,
    "CUTE_INTERNAL_EVENT_SECRET": "",
}
_SIGNED_RESPONSE = json.dumps(
    {
        "ossUrl": "http://file-service/download/report.txt",
        "downloadUrl": "http://file-service/download/report.txt",
        "domainUrl": "http://file-service/preview/report.txt",
        "relativePath": "report.txt",
    }
)


def _middleware_client():
    """带真实鉴权中间件的最小应用，用来回放自调用捕获的签名头。"""
    from fastapi import FastAPI, Request
    from fastapi.testclient import TestClient

    from cute_tool.util.internal_auth import CuteToolAuthMiddleware

    app = FastAPI()

    @app.post("/v1/file_tool/upload_file")
    async def upload_file_endpoint(request: Request):
        return {"ok": True}

    @app.post("/v1/file_tool/register_file")
    async def register_file_endpoint(request: Request):
        return {"ok": True}

    @app.post("/v1/file_tool/upload_file_data")
    async def upload_file_data_endpoint(request: Request):
        form = await request.form()
        return {"requestId": form.get("requestId")}

    app.add_middleware(CuteToolAuthMiddleware)
    return TestClient(app, client=("127.0.0.1", 12345))


class SignedSelfCallTest(unittest.IsolatedAsyncioTestCase):
    """配密钥时三条文件服务自调用必须带签名头且能过鉴权中间件。"""

    def _assert_signed(self, headers):
        for name in ("X-Cute-Timestamp", "X-Cute-Nonce", "X-Cute-Signature"):
            self.assertTrue(headers.get(name), name)

    async def test_upload_file_signs_json_body(self):
        session = _FakeSession(_FakeResponse(200, _SIGNED_RESPONSE))
        with (
            patch.dict(os.environ, _SIGNED_ENV, clear=False),
            patch("cute_tool.util.file_util.aiohttp.ClientSession", return_value=session),
        ):
            await upload_file("report", "analysis.md", "md", "request-1")
            url, kwargs = session.posts[0]
            self.assertTrue(url.endswith("/v1/file_tool/upload_file"))
            self._assert_signed(kwargs["headers"])
            client = _middleware_client()
            unsigned = client.post("/v1/file_tool/upload_file", content=kwargs["data"])
            self.assertEqual(401, unsigned.status_code)
            replay = client.post(
                "/v1/file_tool/upload_file",
                content=kwargs["data"],
                headers=kwargs["headers"],
            )
            self.assertEqual(200, replay.status_code)

    async def test_register_shared_file_signs_json_body(self):
        with tempfile.TemporaryDirectory(prefix="file-util-signed-") as storage_root:
            source = Path(storage_root) / "report.txt"
            source.write_text("report", encoding="utf-8")
            session = _FakeSession(_FakeResponse(200, _SIGNED_RESPONSE))
            env = dict(_SIGNED_ENV, FILE_SAVE_PATH=storage_root)
            with (
                patch.dict(os.environ, env, clear=False),
                patch(
                    "cute_tool.util.file_util.aiohttp.ClientSession",
                    return_value=session,
                ),
            ):
                await upload_file_by_path(source.as_posix(), "request-1")
                url, kwargs = session.posts[0]
                self.assertTrue(url.endswith("/v1/file_tool/register_file"))
                self._assert_signed(kwargs["headers"])
                client = _middleware_client()
                unsigned = client.post(
                    "/v1/file_tool/register_file", content=kwargs["data"]
                )
                self.assertEqual(401, unsigned.status_code)
                replay = client.post(
                    "/v1/file_tool/register_file",
                    content=kwargs["data"],
                    headers=kwargs["headers"],
                )
                self.assertEqual(200, replay.status_code)

    async def test_upload_file_data_signs_unsigned_body(self):
        with tempfile.TemporaryDirectory(prefix="file-util-root-") as storage_root:
            with tempfile.TemporaryDirectory(prefix="file-util-ext-") as external_root:
                source = Path(external_root) / "report.txt"
                source.write_text("report", encoding="utf-8")
                session = _FakeSession(_FakeResponse(200, _SIGNED_RESPONSE))
                env = dict(_SIGNED_ENV, FILE_SAVE_PATH=storage_root)
                with (
                    patch.dict(os.environ, env, clear=False),
                    patch(
                        "cute_tool.util.file_util.aiohttp.ClientSession",
                        return_value=session,
                    ),
                ):
                    await upload_file_by_path(source.as_posix(), "request-1")
                    url, kwargs = session.posts[0]
                    self.assertTrue(url.endswith("/v1/file_tool/upload_file_data"))
                    self._assert_signed(kwargs["headers"])
                    self.assertEqual("unsigned", kwargs["headers"]["X-Cute-Body-Mode"])
                    client = _middleware_client()
                    unsigned = client.post(
                        "/v1/file_tool/upload_file_data",
                        files={"file": ("report.txt", b"report", "text/plain")},
                        data={"requestId": "request-1"},
                    )
                    self.assertEqual(401, unsigned.status_code)
                    replay = client.post(
                        "/v1/file_tool/upload_file_data",
                        files={"file": ("report.txt", b"report", "text/plain")},
                        data={"requestId": "request-1"},
                        headers=kwargs["headers"],
                    )
                    self.assertEqual(200, replay.status_code)
                    self.assertEqual("request-1", replay.json()["requestId"])


if __name__ == "__main__":
    unittest.main()
