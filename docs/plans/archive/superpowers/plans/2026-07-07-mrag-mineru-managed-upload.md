# MRAG MinerU Managed Upload Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the current OSS-backed MinerU PDF submission path with MinerU-managed signed upload URLs while preserving the existing `full_zip_url -> unzip -> markdown/images` parsing flow.

**Architecture:** Introduce a small MinerU API client that supports two submission modes: the existing external URL flow and a new MinerU-managed upload flow. Keep all downstream PDF result handling in `PdfParser` unchanged by normalizing both modes to the same `full_zip_url` contract.

**Tech Stack:** Python 3.11, `requests`, existing `reactor-tool` MRAG parser/runtime, `unittest` + `unittest.mock`

---

### Task 1: Add MinerU API Client

**Files:**
- Create: `reactor-tool/reactor_tool/tool/mrag/document/mineru_client.py`
- Test: `reactor-tool/tests/test_mineru_client.py`

- [ ] **Step 1: Write the failing tests**

```python
import unittest
from unittest.mock import MagicMock, patch

from reactor_tool.tool.mrag.document.mineru_client import MinerUClient


class MinerUClientTest(unittest.TestCase):
    @patch("reactor_tool.tool.mrag.document.mineru_client.requests.post")
    def test_should_create_batch_and_return_batch_id_with_upload_url(self, mock_post):
        mock_response = MagicMock()
        mock_response.status_code = 200
        mock_response.json.return_value = {
            "code": 0,
            "data": {
                "batch_id": "batch-1",
                "file_urls": ["https://upload.example.com/file-1"],
            },
        }
        mock_post.return_value = mock_response

        client = MinerUClient(api_key="token", api_base_url="https://mineru.net/api/v4")

        result = client.create_batch_upload(["sample.pdf"])

        self.assertEqual("batch-1", result.batch_id)
        self.assertEqual(["https://upload.example.com/file-1"], result.file_urls)

    @patch("reactor_tool.tool.mrag.document.mineru_client.requests.put")
    def test_should_upload_file_to_signed_url(self, mock_put):
        mock_response = MagicMock()
        mock_response.status_code = 200
        mock_put.return_value = mock_response

        client = MinerUClient(api_key="token", api_base_url="https://mineru.net/api/v4")

        with patch("builtins.open", unittest.mock.mock_open(read_data=b"pdf-bytes")):
            client.upload_file("https://upload.example.com/file-1", "sample.pdf")

        mock_put.assert_called_once()

    @patch("reactor_tool.tool.mrag.document.mineru_client.requests.get")
    def test_should_wait_batch_result_and_pick_matching_file(self, mock_get):
        mock_response = MagicMock()
        mock_response.status_code = 200
        mock_response.json.return_value = {
            "code": 0,
            "data": {
                "extract_result": [
                    {
                        "file_name": "sample.pdf",
                        "state": "done",
                        "full_zip_url": "https://download.example.com/result.zip",
                    }
                ]
            },
        }
        mock_get.return_value = mock_response

        client = MinerUClient(api_key="token", api_base_url="https://mineru.net/api/v4")

        result_url = client.wait_batch_result("batch-1", "sample.pdf", timeout_seconds=1, poll_interval_seconds=0)

        self.assertEqual("https://download.example.com/result.zip", result_url)
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd reactor-tool && $env:PYTHONPATH='.'; uv run python -m unittest tests.test_mineru_client -v`

Expected: FAIL with `ModuleNotFoundError` for `reactor_tool.tool.mrag.document.mineru_client`

- [ ] **Step 3: Write minimal implementation**

```python
from __future__ import annotations

from dataclasses import dataclass
import os
import time
from typing import Sequence

import requests


@dataclass(frozen=True)
class MinerUBatchUpload:
    batch_id: str
    file_urls: list[str]


class MinerUClient:
    def __init__(self, api_key: str | None = None, api_base_url: str | None = None):
        self.api_key = (api_key or os.getenv("MINERU_API_KEY") or "").strip()
        self.api_base_url = (api_base_url or os.getenv("MINERU_API_BASE_URL") or "").rstrip("/")
        self.headers = {
            "Authorization": f"Bearer {self.api_key}",
        }

    def create_batch_upload(self, file_names: Sequence[str]) -> MinerUBatchUpload:
        response = requests.post(
            f"{self.api_base_url}/file-urls/batch",
            headers={**self.headers, "Content-Type": "application/json"},
            json={"enable_formula": True, "language": "ch", "files": [{"name": name, "is_ocr": True} for name in file_names]},
            timeout=300,
        )
        response.raise_for_status()
        payload = response.json()["data"]
        return MinerUBatchUpload(batch_id=payload["batch_id"], file_urls=payload["file_urls"])

    def upload_file(self, upload_url: str, local_file_path: str) -> None:
        with open(local_file_path, "rb") as file_obj:
            response = requests.put(upload_url, data=file_obj, timeout=300)
        response.raise_for_status()

    def wait_batch_result(
        self,
        batch_id: str,
        file_name: str,
        timeout_seconds: int = 300,
        poll_interval_seconds: int = 5,
    ) -> str:
        deadline = time.time() + timeout_seconds
        while time.time() <= deadline:
            response = requests.get(
                f"{self.api_base_url}/extract-results/batch/{batch_id}",
                headers=self.headers,
                timeout=300,
            )
            response.raise_for_status()
            extract_results = response.json()["data"].get("extract_result", [])
            for item in extract_results:
                if item.get("file_name") != file_name:
                    continue
                if item.get("state") == "done":
                    return item["full_zip_url"]
                if item.get("state") == "failed":
                    raise RuntimeError(item.get("err_msg") or "MinerU batch parse failed")
            time.sleep(poll_interval_seconds)
        raise TimeoutError(f"Timed out waiting for MinerU batch result: {batch_id}")
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd reactor-tool && $env:PYTHONPATH='.'; uv run python -m unittest tests.test_mineru_client -v`

Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/document/mineru_client.py reactor-tool/tests/test_mineru_client.py
git commit -m "feat: add mineru managed upload client"
```

### Task 2: Integrate MinerU Managed Upload Into PdfParser

**Files:**
- Modify: `reactor-tool/reactor_tool/tool/mrag/document/parser.py`
- Test: `reactor-tool/tests/test_pdf_parser_mineru_flow.py`

- [ ] **Step 1: Write the failing tests**

```python
import unittest
from unittest.mock import MagicMock, patch

from reactor_tool.tool.mrag.document.parser import PdfParser


class PdfParserMinerUFlowTest(unittest.TestCase):
    @patch("reactor_tool.tool.mrag.document.parser.MinerUClient")
    def test_should_use_mineru_managed_upload_for_single_pdf(self, mock_client_cls):
        client = MagicMock()
        client.create_batch_upload.return_value.batch_id = "batch-1"
        client.create_batch_upload.return_value.file_urls = ["https://upload.example.com/file-1"]
        client.wait_batch_result.return_value = "https://download.example.com/result.zip"
        mock_client_cls.return_value = client

        parser = PdfParser("work-dir", "sample.pdf")

        with patch("reactor_tool.tool.mrag.document.parser.os.getenv", side_effect=lambda key, default=None: {
            "MINERU_UPLOAD_MODE": "mineru_managed",
            "SMALL_PDF_PAGE_THRESHOLD": "10",
            "PDF_CHUNK_SIZE": "4",
        }.get(key, default)):
            with patch.object(parser, "_get_pdf_page_count", return_value=1):
                with patch("reactor_tool.tool.mrag.document.parser.download_utils.download_file"):
                    with patch("reactor_tool.tool.mrag.document.parser.zipfile.ZipFile"):
                        with patch("reactor_tool.tool.mrag.document.parser.os.listdir", return_value=["result.md"]):
                            with patch("reactor_tool.tool.mrag.document.parser.shutil.move"):
                                parser.mineru_parse()

        client.create_batch_upload.assert_called_once()
        client.upload_file.assert_called_once()
        client.wait_batch_result.assert_called_once()
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd reactor-tool && $env:PYTHONPATH='.'; uv run python -m unittest tests.test_pdf_parser_mineru_flow -v`

Expected: FAIL because `PdfParser` still calls `upload_oss`

- [ ] **Step 3: Write minimal implementation**

```python
from .mineru_client import MinerUClient


class PdfParser(DocumentParser):
    def __init__(self, work_dir: str, file_path: str):
        super().__init__(work_dir, file_path)
        self.uid = uuid.uuid4().hex
        self._mineru_client = MinerUClient()

    def _resolve_mineru_upload_mode(self) -> str:
        return (os.getenv("MINERU_UPLOAD_MODE") or "external_url").strip().lower()

    def _submit_pdf_to_mineru(self, pdf_path: str) -> str:
        upload_mode = self._resolve_mineru_upload_mode()
        if upload_mode == "mineru_managed":
            upload_batch = self._mineru_client.create_batch_upload([os.path.basename(pdf_path)])
            self._mineru_client.upload_file(upload_batch.file_urls[0], pdf_path)
            return self._mineru_client.wait_batch_result(upload_batch.batch_id, os.path.basename(pdf_path))

        _, _, file_url = oss_utils.upload_oss(pdf_path, dir_=f"mrag/{self.uid}", is_delete=False)
        task_id = self._call_mineru_api(file_url)
        return self._wait_for_mineru_result(task_id)
```

Apply the helper in both paths:

```python
full_zip_url = self._submit_pdf_to_mineru(self._file_path)
```

and

```python
full_zip_url = self._submit_pdf_to_mineru(chunk_pdf_path)
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd reactor-tool && $env:PYTHONPATH='.'; uv run python -m unittest tests.test_pdf_parser_mineru_flow -v`

Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/document/parser.py reactor-tool/tests/test_pdf_parser_mineru_flow.py
git commit -m "feat: route pdf parsing through mineru managed upload"
```

### Task 3: Add Config Coverage and Regression Verification

**Files:**
- Modify: `reactor-tool/.env_template`
- Modify: `reactor-tool/tests/test_mrag_document_processor.py`

- [ ] **Step 1: Write the failing regression test**

```python
def test_should_keep_document_processor_text_image_page_calls_when_parser_outputs_assets():
    # Reuse the existing parser stub pattern and assert all three processing stages still consume parser outputs.
    ...
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd reactor-tool && $env:PYTHONPATH='.'; uv run python -m unittest tests.test_mrag_document_processor -v`

Expected: FAIL because new assertions are not present yet

- [ ] **Step 3: Document config and update regression test**

```env
MINERU_API_BASE_URL=https://mineru.net/api/v4
MINERU_UPLOAD_MODE=mineru_managed
```

```python
assert parser_stub.parsed_images.called
assert parser_stub.parsed_pages.called
```

- [ ] **Step 4: Run verification**

Run: `cd reactor-tool && $env:PYTHONPATH='.'; uv run python -m unittest tests.test_mineru_client tests.test_pdf_parser_mineru_flow tests.test_mrag_document_processor -v`

Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/.env_template reactor-tool/tests/test_mrag_document_processor.py
git commit -m "test: cover mineru managed upload configuration"
```
