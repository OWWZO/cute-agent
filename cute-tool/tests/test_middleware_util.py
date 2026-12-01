# -*- coding: utf-8 -*-
import unittest
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cute_tool.util.middleware_util import HTTPProcessTimeMiddleware, UnknownException


class UnknownExceptionTest(unittest.TestCase):
    def test_should_return_unified_json_without_internal_message(self):
        app = FastAPI()
        app.add_middleware(UnknownException)

        @app.get("/boom")
        def boom():
            raise RuntimeError("internal secret")

        client = TestClient(app, raise_server_exceptions=False)
        with patch(
            "cute_tool.util.middleware_util.logger.exception"
        ) as log_exception:
            response = client.get("/boom")

        self.assertEqual(500, response.status_code)
        body = response.json()
        self.assertEqual(500, body["code"])
        self.assertEqual("Internal server error", body["message"])
        self.assertIn("requestId", body)
        self.assertNotIn("internal secret", response.text)
        log_exception.assert_called_once()


class HttpProcessTimeMiddlewareTest(unittest.TestCase):
    def test_should_log_arrival_and_completion(self):
        app = FastAPI()
        app.add_middleware(HTTPProcessTimeMiddleware)

        @app.get("/ping")
        def ping():
            return {"ok": True}

        client = TestClient(app)
        with patch("cute_tool.util.middleware_util.logger.info") as log_info:
            response = client.get("/ping")

        self.assertEqual(200, response.status_code)
        templates = [str(call.args[0]) for call in log_info.call_args_list]
        self.assertTrue(any("[http] recv" in item for item in templates))
        self.assertTrue(any("[http] done" in item for item in templates))


if __name__ == "__main__":
    unittest.main()
