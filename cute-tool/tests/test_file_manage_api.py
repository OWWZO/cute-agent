# -*- coding: utf-8 -*-
import asyncio
import io
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch
from urllib.parse import unquote

from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine
from sqlmodel import SQLModel
from starlette.datastructures import UploadFile

from cute_tool.api.file_manage import _get_file_info_by_request_and_name, router
import cute_tool.db.file_table_op as file_table_op
from cute_tool.db.file_table import FileInfo
from cute_tool.db.file_table_op import FileDB, FileInfoOp
from cute_tool.home.transfer import mint_file_access_ticket
from cute_tool.model.protocal import get_file_id


class FileManageApiTest(unittest.TestCase):
    def setUp(self):
        # preview/download 已下线无票直读：测试统一配密钥带票访问。
        self._prev_secret = os.environ.get("CUTE_TOOL_SHARED_SECRET")
        os.environ["CUTE_TOOL_SHARED_SECRET"] = "test-secret"
        self.addCleanup(self._restore_secret)
        app = FastAPI()
        app.include_router(router, prefix="/v1/file_tool")
        self.client = TestClient(app)

    def _restore_secret(self):
        if self._prev_secret is None:
            os.environ.pop("CUTE_TOOL_SHARED_SECRET", None)
        else:
            os.environ["CUTE_TOOL_SHARED_SECRET"] = self._prev_secret

    def _preview_url(self, request_id, file_name):
        ticket = mint_file_access_ticket(
            "file_preview", request_id, unquote(file_name), "test-secret")
        return f"/v1/file_tool/preview/{request_id}/{file_name}?ticket={ticket}"

    def test_should_preview_file_when_url_contains_nested_path_segments(self):
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".md", delete=False
        ) as temp_file:
            temp_file.write("# 测试文件\n")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(side_effect=[file_info]),
            ) as get_by_file_id:
                response = self.client.get(
                    self._preview_url("session-001", "colbymchenry/demo.md")
                )

            self.assertEqual(200, response.status_code)
            self.assertEqual("# 测试文件", response.text.strip())
            get_by_file_id.assert_awaited_once()
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_fallback_to_legacy_file_id_for_nested_path_segments(self):
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".md", delete=False
        ) as temp_file:
            temp_file.write("# 历史文件\n")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            # 现行解析顺序：相对路径 file_id → 后缀精确/唯一匹配 →
            # basename file_id → legacy file_id。前三步全部缺失，
            # 只让 legacy 命中，真正覆盖历史算法回退。
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(side_effect=[None, None, file_info]),
            ) as get_by_file_id, patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_request_id_and_filename",
                new=AsyncMock(return_value=None),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.find_by_request_id_and_filename_suffix",
                new=AsyncMock(return_value=[]),
            ):
                response = self.client.get(
                    self._preview_url("session-002", "colbymchenry/legacy.md")
                )

            self.assertEqual(200, response.status_code)
            self.assertEqual("# 历史文件", response.text.strip())
            self.assertEqual(3, get_by_file_id.await_count)
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_resolve_html_subresource_by_unique_suffix(self):
        with tempfile.NamedTemporaryFile(
            "wb", suffix=".png", delete=False
        ) as temp_file:
            temp_file.write(b"fake-png-bytes")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(
                file_path=file_path, filename="assets/cat03.png"
            )
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=None),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_request_id_and_filename",
                new=AsyncMock(return_value=None),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.find_by_request_id_and_filename_suffix",
                new=AsyncMock(side_effect=[[], [file_info]]),
            ) as find_by_suffix:
                response = self.client.get(
                    self._preview_url("session-html", "reports/assets/cat03.png")
                )

            self.assertEqual(200, response.status_code)
            self.assertEqual(b"fake-png-bytes", response.content)
            # reports/assets/cat03.png 缺失 → assets/cat03.png 唯一命中。
            self.assertEqual(
                ["assets/cat03.png", "cat03.png"],
                [
                    call.args[1]
                    for call in find_by_suffix.await_args_list
                ],
            )
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_not_guess_when_suffix_matches_multiple_files(self):
        first = SimpleNamespace(
            file_path="/tmp/first.png", filename="other/assets/shared.png"
        )
        second = SimpleNamespace(
            file_path="/tmp/second.png", filename="third/assets/shared.png"
        )
        with patch(
            "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
            new=AsyncMock(return_value=None),
        ) as get_by_file_id, patch(
            "cute_tool.api.file_manage.FileInfoOp.get_by_request_id_and_filename",
            new=AsyncMock(return_value=None),
        ) as get_by_exact, patch(
            "cute_tool.api.file_manage.FileInfoOp.find_by_request_id_and_filename_suffix",
            new=AsyncMock(return_value=[first, second]),
        ) as find_by_suffix:
            response = self.client.get(
                self._preview_url("session-ambiguous", "reports/assets/shared.png")
            )

        self.assertEqual(404, response.status_code)
        # 歧义后立即 404，不再退回 basename / legacy 算法猜一个。
        get_by_file_id.assert_awaited_once()
        get_by_exact.assert_awaited_once()
        find_by_suffix.assert_awaited_once()

    def test_should_prefer_exact_root_suffix_over_deeper_matches(self):
        with tempfile.NamedTemporaryFile(
            "wb", suffix=".png", delete=False
        ) as temp_file:
            temp_file.write(b"root-exact")
            file_path = temp_file.name

        try:
            exact = SimpleNamespace(
                file_path=file_path, filename="assets/shared.png"
            )
            deeper = SimpleNamespace(
                file_path="/tmp/deeper.png",
                filename="other/assets/shared.png",
            )
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=None),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_request_id_and_filename",
                new=AsyncMock(return_value=exact),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.find_by_request_id_and_filename_suffix",
                new=AsyncMock(return_value=[deeper]),
            ) as find_by_suffix:
                response = self.client.get(
                    self._preview_url("session-exact-root", "reports/assets/shared.png")
                )

            self.assertEqual(200, response.status_code)
            self.assertEqual(b"root-exact", response.content)
            find_by_suffix.assert_not_awaited()
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_not_query_suffix_when_exact_path_exists(self):
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".html", delete=False
        ) as temp_file:
            temp_file.write("<html>exact</html>")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(
                file_path=file_path, filename="reports/report.html"
            )
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=file_info),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.find_by_request_id_and_filename_suffix",
                new=AsyncMock(),
            ) as find_by_suffix:
                response = self.client.get(
                    self._preview_url("session-exact", "reports/report.html")
                )

            self.assertEqual(200, response.status_code)
            find_by_suffix.assert_not_awaited()
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_not_suffix_resolve_path_traversal(self):
        for raw_name in [
            "../secret.png",
            "a/../secret.png",
            "/etc/passwd",
            "C:\\secret.png",
            "\\\\server\\share\\secret.png",
        ]:
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=None),
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.find_by_request_id_and_filename_suffix",
                new=AsyncMock(),
            ) as find_by_suffix:
                file_info, _ = asyncio.run(
                    _get_file_info_by_request_and_name("session-safe", raw_name)
                )

            self.assertIsNone(file_info)
            # 绝对路径 / 盘符 / UNC / `..` 都不会进入后缀回退。
            find_by_suffix.assert_not_awaited()

    def test_should_inject_three_runtime_for_html_preview_that_uses_window_three(self):
        html = (
            '<!doctype html><html><head><meta charset="utf-8"></head><body>'
            "<script>const THREE = window.THREE; if (!THREE) throw new Error('missing');</script>"
            "</body></html>"
        )
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".html", delete=False
        ) as temp_file:
            temp_file.write(html)
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(side_effect=[file_info]),
            ):
                response = self.client.get(
                    self._preview_url("session-003", "scene.html")
                )

            self.assertEqual(200, response.status_code)
            self.assertTrue(response.headers["content-type"].startswith("text/html"))
            self.assertTrue(
                response.headers["content-disposition"].startswith("inline")
            )
            self.assertEqual(
                "sandbox allow-scripts allow-forms allow-popups allow-same-origin",
                response.headers["content-security-policy"],
            )
            self.assertIn(
                "https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js",
                response.text,
            )
            self.assertLess(
                response.text.index("three.min.js"),
                response.text.index("const THREE = window.THREE"),
            )
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_leave_html_without_three_usage_unchanged(self):
        html = "<html><body><h1>Plain page</h1></body></html>"
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".html", delete=False
        ) as temp_file:
            temp_file.write(html)
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(side_effect=[file_info]),
            ):
                response = self.client.get(
                    self._preview_url("session-004", "plain.html")
                )

            self.assertEqual(200, response.status_code)
            self.assertEqual(html, response.text)
            self.assertNotIn("three.min.js", response.text)
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_return_304_when_if_none_match_matches(self):
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".md", delete=False
        ) as temp_file:
            temp_file.write("# 缓存文件\n")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=file_info),
            ):
                first = self.client.get(
                    self._preview_url("session-005", "report.md")
                )
                second = self.client.get(
                    self._preview_url("session-005", "report.md"),
                    headers={"If-None-Match": first.headers["etag"]},
                )

            self.assertEqual(200, first.status_code)
            self.assertEqual("# 缓存文件", first.text.strip())
            self.assertEqual("private, no-cache", first.headers["cache-control"])
            self.assertEqual(first.headers["etag"], second.headers["etag"])
            self.assertEqual(304, second.status_code)
            self.assertEqual("", second.text)
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_return_200_when_if_none_match_is_stale(self):
        with tempfile.NamedTemporaryFile(
            "w", encoding="utf-8", suffix=".md", delete=False
        ) as temp_file:
            temp_file.write("# 新内容\n")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=file_info),
            ):
                response = self.client.get(
                    self._preview_url("session-006", "report.md"),
                    headers={"If-None-Match": '"stale-etag"'},
                )

            self.assertEqual(200, response.status_code)
            self.assertEqual("# 新内容", response.text.strip())
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_serve_partial_content_even_when_etag_matches(self):
        with tempfile.NamedTemporaryFile(
            "wb", suffix=".pdf", delete=False
        ) as temp_file:
            temp_file.write(b"%PDF-1.4" + b"0" * 2048)
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(return_value=file_info),
            ):
                first = self.client.get(
                    self._preview_url("session-007", "report.pdf")
                )
                ranged = self.client.get(
                    self._preview_url("session-007", "report.pdf"),
                    headers={
                        "Range": "bytes=0-1023",
                        "If-None-Match": first.headers["etag"],
                    },
                )

            # 分段请求必须拿 206 + 数据，不能被 304 吞掉。
            self.assertEqual(206, ranged.status_code)
            self.assertEqual(1024, len(ranged.content))
            self.assertEqual("bytes 0-1023/2056", ranged.headers["content-range"])
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_preview_glb_as_inline_gltf_binary(self):
        with tempfile.NamedTemporaryFile(
            "wb", suffix=".glb", delete=False
        ) as temp_file:
            temp_file.write(b"glTF")
            file_path = temp_file.name

        try:
            file_info = SimpleNamespace(file_path=file_path)
            with patch(
                "cute_tool.api.file_manage.FileInfoOp.get_by_file_id",
                new=AsyncMock(side_effect=[file_info]),
            ):
                response = self.client.get(
                    self._preview_url("session-005", "bear%203d%20model.glb")
                )

            self.assertEqual(200, response.status_code)
            self.assertTrue(
                response.headers["content-type"].startswith("model/gltf-binary")
            )
            self.assertTrue(
                response.headers["content-disposition"].startswith("inline")
            )
            self.assertEqual(b"glTF", response.content)
        finally:
            if os.path.exists(file_path):
                os.remove(file_path)

    def test_should_store_binary_upload_under_session_directory(self):
        with tempfile.TemporaryDirectory(prefix="file-manage-local-") as temp_dir:
            original_work_dir = FileDB._work_dir
            FileDB._work_dir = temp_dir
            upload_file = UploadFile(
                filename="poster.png", file=io.BytesIO(b"fake-image-bytes")
            )

            try:
                with patch.object(
                    FileInfoOp,
                    "add",
                    new=AsyncMock(side_effect=lambda file_info: file_info),
                ):
                    file_info = asyncio.run(
                        FileInfoOp.add_by_file(
                            file=upload_file,
                            file_id="file-id-001",
                            request_id="session-1779798194080-9667",
                        )
                    )

                saved_path = Path(file_info.file_path)
                self.assertTrue(saved_path.exists())
                self.assertEqual("session-1779798194080-9667", saved_path.parent.name)
                self.assertEqual("poster.png", saved_path.name)
            finally:
                FileDB._work_dir = original_work_dir

    def test_should_keep_logical_relative_path_for_binary_upload(self):
        with tempfile.TemporaryDirectory(prefix="file-manage-relative-") as temp_dir:
            original_work_dir = FileDB._work_dir
            FileDB._work_dir = temp_dir
            upload_file = UploadFile(
                filename="desktop.png", file=io.BytesIO(b"fake-image-bytes")
            )

            try:
                with patch.object(
                    FileInfoOp,
                    "add",
                    new=AsyncMock(side_effect=lambda file_info: file_info),
                ):
                    file_info = asyncio.run(
                        FileInfoOp.add_by_file(
                            file=upload_file,
                            file_id="file-id-nested",
                            request_id="session-nested",
                            relative_path="test-page/screens/desktop.png",
                        )
                    )

                self.assertEqual("test-page/screens/desktop.png", file_info.filename)
                self.assertTrue(
                    Path(file_info.file_path).is_relative_to(
                        Path(temp_dir) / "session-nested"
                    )
                )
                self.assertEqual("desktop.png", Path(file_info.file_path).name)
            finally:
                FileDB._work_dir = original_work_dir

    def test_should_accept_relative_path_form_field_for_binary_upload(self):
        file_info = SimpleNamespace(
            request_id="session-form-relative",
            filename="test-page/screens/desktop.png",
            file_size=3,
        )
        with patch(
            "cute_tool.api.file_manage.FileInfoOp.add_by_file",
            new=AsyncMock(return_value=file_info),
        ) as add_by_file:
            response = self.client.post(
                "/v1/file_tool/upload_file_data",
                data={
                    "requestId": "session-form-relative",
                    "relativePath": "test-page/screens/desktop.png",
                },
                files={"file": ("desktop.png", b"png", "image/png")},
            )

        self.assertEqual(200, response.status_code)
        self.assertEqual(
            "test-page/screens/desktop.png",
            add_by_file.await_args.kwargs["relative_path"],
        )

    def test_should_keep_same_named_uploads_in_separate_directories(self):
        with tempfile.TemporaryDirectory(prefix="file-manage-same-name-") as temp_dir:
            original_work_dir = FileDB._work_dir
            FileDB._work_dir = temp_dir
            try:
                with patch.object(
                    FileInfoOp,
                    "add",
                    new=AsyncMock(side_effect=lambda file_info: file_info),
                ):
                    first = asyncio.run(
                        FileInfoOp.add_by_file(
                            file=UploadFile(
                                filename="index.html",
                                file=io.BytesIO(b"<html>root</html>"),
                            ),
                            file_id=get_file_id("session-same-name", "a/index.html"),
                            request_id="session-same-name",
                            relative_path="a/index.html",
                        )
                    )
                    second = asyncio.run(
                        FileInfoOp.add_by_file(
                            file=UploadFile(
                                filename="index.html",
                                file=io.BytesIO(b"<html>cover</html>"),
                            ),
                            file_id=get_file_id("session-same-name", "b/index.html"),
                            request_id="session-same-name",
                            relative_path="b/index.html",
                        )
                    )

                self.assertNotEqual(first.file_id, second.file_id)
                self.assertNotEqual(first.file_path, second.file_path)
                self.assertEqual("a/index.html", first.filename)
                self.assertEqual("b/index.html", second.filename)
            finally:
                FileDB._work_dir = original_work_dir

    def test_should_reject_register_file_outside_allowed_roots(self):
        app = FastAPI()
        app.include_router(router, prefix="/v1/file_tool")
        client = TestClient(app, raise_server_exceptions=False)
        with tempfile.TemporaryDirectory(prefix="file-manage-allowed-") as allowed_dir:
            with tempfile.TemporaryDirectory(prefix="file-manage-outside-") as outside_dir:
                outside_file = Path(outside_dir) / "secret.txt"
                outside_file.write_text("secret", encoding="utf-8")
                with patch.dict(
                    "os.environ",
                    {"FILE_SAVE_PATH": allowed_dir},
                    clear=False,
                ):
                    response = client.post(
                        "/v1/file_tool/register_file",
                        json={
                            "requestId": "session-register",
                            "fileName": "secret.txt",
                            "localPath": str(outside_file),
                        },
                    )

        self.assertEqual(500, response.status_code)

    def test_should_allow_register_file_under_file_save_root(self):
        with tempfile.TemporaryDirectory(prefix="file-manage-allowed-") as allowed_dir:
            allowed_file = Path(allowed_dir) / "allowed.txt"
            allowed_file.write_text("ok", encoding="utf-8")
            app = FastAPI()
            app.include_router(router, prefix="/v1/file_tool")
            client = TestClient(app, raise_server_exceptions=False)
            file_info = SimpleNamespace(
                request_id="session-register",
                filename="allowed.txt",
                file_size=allowed_file.stat().st_size,
            )
            with patch.dict(
                "os.environ",
                {"FILE_SAVE_PATH": allowed_dir},
                clear=False,
            ), patch(
                "cute_tool.api.file_manage.FileInfoOp.add_by_existing_path",
                new=AsyncMock(return_value=file_info),
            ):
                response = client.post(
                    "/v1/file_tool/register_file",
                    json={
                        "requestId": "session-register",
                        "fileName": "allowed.txt",
                        "localPath": str(allowed_file),
                    },
                )

        self.assertEqual(200, response.status_code)

    def test_existing_path_registration_should_reject_outside_allowed_roots(self):
        with tempfile.TemporaryDirectory(prefix="file-manage-allowed-") as allowed_dir:
            with tempfile.TemporaryDirectory(
                prefix="file-manage-outside-"
            ) as outside_dir:
                outside_file = Path(outside_dir) / "secret.txt"
                outside_file.write_text("secret", encoding="utf-8")
                with patch.dict(
                    "os.environ",
                    {"FILE_SAVE_PATH": allowed_dir},
                    clear=False,
                ), patch(
                    "cute_tool.db.file_table_op.FileInfoOp.add",
                    new=AsyncMock(return_value=SimpleNamespace()),
                ) as add:
                    with self.assertRaises(PermissionError):
                        asyncio.run(
                            FileInfoOp.add_by_existing_path(
                                filename="secret.txt",
                                local_path=str(outside_file),
                                file_id="file-secret",
                                request_id="session-register",
                            )
                        )

        add.assert_not_awaited()
