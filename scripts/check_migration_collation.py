#!/usr/bin/env python3
"""迁移 collation 检查（correct 类 9）。

只查本次变更的迁移文件（存量不追溯）：
- CREATE TABLE 必须显式写 CHARSET=utf8mb4 且 COLLATE=utf8mb4_unicode_ci
  （模板单源：Cute-agent-app/src/main/resources/db/migration-template.sql）；
- 任何显式 COLLATE 不是 utf8mb4_unicode_ci 的行报错，错误信息点名应改成的
  collation；确需偏离在行尾加 `-- collation-allow: <理由>`。
用法：
  check_migration_collation.py --base <git-ref>   # 查相对 base 变更的迁移
  check_migration_collation.py <file.sql> [...]   # 查指定文件
"""
import re
import subprocess
import sys
from pathlib import Path

CANONICAL = "utf8mb4_unicode_ci"
MIGRATIONS = "Cute-agent-app/src/main/resources/db/migrations"
CREATE_RE = re.compile(r"CREATE\s+TABLE\b.*?;", re.IGNORECASE | re.DOTALL)
COLLATE_RE = re.compile(r"COLLATE\s*=?\s*([a-z0-9_]+)", re.IGNORECASE)
CHARSET_RE = re.compile(r"CHARSET\s*=?\s*([a-z0-9_]+)", re.IGNORECASE)


def check_file(path: Path) -> list[str]:
    errors = []
    text = path.read_text(encoding="utf-8", errors="ignore")
    for lineno, line in enumerate(text.splitlines(), 1):
        if "collation-allow:" in line:
            continue
        for m in COLLATE_RE.finditer(line):
            if m.group(1).lower() != CANONICAL:
                errors.append(
                    f"{path}:{lineno}: COLLATE {m.group(1)} 不是模板值，"
                    f"应改成 COLLATE={CANONICAL}（与旧核心表一致，防 JOIN 冲突）；"
                    f"确需偏离加行尾注释 -- collation-allow: <理由>"
                )
    for m in CREATE_RE.finditer(text):
        block = m.group(0)
        if "collation-allow:" in block:
            continue
        head = block.split("(", 1)[0].strip().splitlines()[-1].strip()
        charset = CHARSET_RE.search(block)
        collate = COLLATE_RE.search(block)
        if not charset or charset.group(1).lower() != "utf8mb4":
            errors.append(f"{path}: {head} 未显式写 CHARSET=utf8mb4，抄 db/migration-template.sql")
        if not collate:
            errors.append(
                f"{path}: {head} 未显式写 COLLATE，省略会吃 MySQL8 默认 "
                f"utf8mb4_0900_ai_ci 与旧表 JOIN 冲突，应写 COLLATE={CANONICAL}"
            )
    return errors


def changed_files(base: str) -> list[Path]:
    out = subprocess.run(
        ["git", "diff", "--name-only", f"{base}...HEAD", "--", MIGRATIONS],
        capture_output=True, text=True, check=True,
    ).stdout
    return [Path(p) for p in out.splitlines() if p.endswith(".sql")]


def main() -> int:
    args = sys.argv[1:]
    if args[:1] == ["--base"]:
        files = changed_files(args[1])
    else:
        files = [Path(a) for a in args]
    if not files:
        print("migration collation check: no changed migration files, skip")
        return 0
    errors = [e for f in files for e in check_file(f)]
    if errors:
        print("\n".join(errors))
        print(f"migration collation check FAILED: {len(errors)} error(s)")
        return 1
    print(f"migration collation check OK: {len(files)} file(s), canonical {CANONICAL}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
