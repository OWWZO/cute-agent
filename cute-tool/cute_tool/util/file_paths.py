# -*- coding: utf-8 -*-
"""Shared file-tool path constants."""

from __future__ import annotations

import os
from pathlib import Path


CUTE_DOCGEN_HOME = Path(
    os.getenv("CUTE_DOCGEN_HOME")
    or os.getenv("LEAGENT_HOME")
    or (Path.home() / ".cute-docgen")
)
UPLOAD_DIR = Path(
    os.getenv("CUTE_DOCGEN_UPLOAD_DIR") or (CUTE_DOCGEN_HOME / "uploads")
)
KNOWLEDGE_DIR = Path(
    os.getenv("CUTE_DOCGEN_KNOWLEDGE_DIR") or (CUTE_DOCGEN_HOME / "knowledge")
)
