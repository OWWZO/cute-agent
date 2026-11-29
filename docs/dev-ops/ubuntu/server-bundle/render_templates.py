#!/usr/bin/env python3
# -*- coding: utf-8 -*-

"""
把 deploy.env 中的变量渲染到模板文件中。
模板变量格式：{{VAR_NAME}}
"""

from __future__ import annotations

import argparse
from pathlib import Path


def load_env_file(env_path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for raw_line in env_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in line:
            continue
        key, value = line.split("=", 1)
        values[key.strip()] = value.strip()
    return values


def render_template(template_text: str, values: dict[str, str]) -> str:
    rendered = template_text
    for key, value in values.items():
        rendered = rendered.replace(f"{{{{{key}}}}}", value)
    return rendered


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--template", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--env-file", required=True)
    args = parser.parse_args()

    template_path = Path(args.template)
    output_path = Path(args.output)
    env_path = Path(args.env_file)

    values = load_env_file(env_path)
    rendered = render_template(template_path.read_text(encoding="utf-8"), values)

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(rendered, encoding="utf-8")


if __name__ == "__main__":
    main()
