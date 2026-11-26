# -*- coding: utf-8 -*-
from pathlib import Path

from cute_tool.tool.e2b_skill_sync import (
    push_skills_incremental,
    referenced_skill_names,
    resolve_skill_names,
)


class _Files:
    def __init__(self):
        self.store = {}

    def write_files(self, files, **kwargs):
        for item in files:
            self.store[item["path"]] = item["data"]


class _Sandbox:
    def __init__(self):
        self.files = _Files()


def _write_skill(root: Path, name: str, files: dict[str, str]) -> None:
    skill = root / name
    for rel, content in files.items():
        path = skill / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")


def test_referenced_skill_names_reads_literal_paths():
    source = (
        "sys.path.insert(0, 'skills/data-analysis/scripts')\n"
        "from cute_analysis import insight\n"
        "open('skills\\\\pdf/scripts/x.py')"
    )

    assert referenced_skill_names(source) == ["data-analysis", "pdf"]
    assert referenced_skill_names("ls skills") == []
    assert referenced_skill_names("cat myskills/foo") == []


def test_resolve_skill_names_reports_missing_and_disabled(tmp_path):
    _write_skill(tmp_path, "data-analysis", {"SKILL.md": "ok"})
    _write_skill(tmp_path, "disabled-skill", {"SKILL.md": "no"})

    resolved, missing = resolve_skill_names(
        "skills/data-analysis/scripts + skills/unknown/scripts",
        tmp_path,
        {"disabled-skill"},
        ["disabled-skill"],
    )

    assert resolved == ["data-analysis"]
    assert missing == ["disabled-skill", "unknown"]


def test_push_is_incremental(tmp_path):
    _write_skill(
        tmp_path,
        "data-analysis",
        {"SKILL.md": "skill", "scripts/cute_analysis.py": "X = 1\n"},
    )
    sandbox = _Sandbox()
    uploaded = {}

    first_up, first_skip = push_skills_incremental(
        sandbox,
        tmp_path,
        "/home/user/workspace/sessions/s1",
        set(),
        uploaded,
        only_names={"data-analysis"},
    )

    assert first_up == 2
    assert first_skip == 0
    assert len(sandbox.files.store) == 2

    second_up, second_skip = push_skills_incremental(
        sandbox,
        tmp_path,
        "/home/user/workspace/sessions/s1",
        set(),
        uploaded,
        only_names={"data-analysis"},
    )

    assert second_up == 0
    assert second_skip == 2
