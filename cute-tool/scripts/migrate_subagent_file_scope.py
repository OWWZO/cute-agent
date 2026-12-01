# -*- coding: utf-8 -*-
"""把子会话产物元数据迁移到主会话文件作用域。

默认 dry-run。脚本只从 file_path 里的 skilloutput/<root-session>/ 推导作用域；
文件实体不存在的记录只报告，不生成新 URL。
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import sqlite3
from pathlib import Path


_ROOT_PATTERN = re.compile(r"(?:^|[\\/])skilloutput[\\/]([^\\/]+)(?:[\\/]|$)")


def _file_id(request_id: str, file_name: str) -> str:
    normalized = (file_name or "").strip().replace("\\", "/")
    return hashlib.md5((request_id + normalized).encode("utf-8")).hexdigest()


def _root_scope(file_path: str) -> str | None:
    match = _ROOT_PATTERN.search(file_path or "")
    return match.group(1) if match else None


def _rows(db_path: Path) -> list[sqlite3.Row]:
    connection = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    connection.row_factory = sqlite3.Row
    try:
        return connection.execute(
            "SELECT id, file_id, filename, file_path, description, "
            "file_size, status, request_id, create_time FROM fileinfo "
            "WHERE status = 1 AND request_id LIKE 'sub\\_%' ESCAPE '\\'"
        ).fetchall()
    finally:
        connection.close()


def _backup(db_path: Path) -> Path:
    backup = db_path.with_name(
        f"{db_path.name}.bak-subagent-scope-{int(__import__('time').time())}"
    )
    shutil.copy2(db_path, backup)
    return backup


def _same_file(left: str, right: str) -> bool:
    left_path = Path(left)
    right_path = Path(right)
    if not left_path.is_file() or not right_path.is_file():
        return False
    if left_path.stat().st_size != right_path.stat().st_size:
        return False
    digest_left = hashlib.sha256(left_path.read_bytes()).digest()
    digest_right = hashlib.sha256(right_path.read_bytes()).digest()
    return digest_left == digest_right


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", default=os.getenv("SQLITE_DB_PATH", "autobots.db"))
    parser.add_argument("--apply", action="store_true", help="真正写入数据库；默认只预演")
    args = parser.parse_args()

    db_path = Path(args.db).expanduser().resolve()
    rows = _rows(db_path)
    migrated: list[tuple[sqlite3.Row, str, str]] = []
    missing: list[sqlite3.Row] = []

    for row in rows:
        root = _root_scope(row["file_path"])
        if not root or root == row["request_id"]:
            continue
        Path(row["file_path"])
        if not Path(row["file_path"]).is_file():
            missing.append(row)
            continue
        migrated.append((row, root, _file_id(root, row["filename"])))

    print(f"dry_run={not args.apply} scanned={len(rows)} migratable={len(migrated)} missing={len(missing)}")
    for row, root, new_file_id in migrated:
        print(
            f"MIGRATE id={row['id']} {row['request_id']} -> {root} "
            f"file_id={new_file_id} file={row['filename']}"
        )
    for row in missing:
        print(f"MISSING id={row['id']} request={row['request_id']} file={row['filename']}")

    if not args.apply:
        return
    if not migrated:
        return

    backup = _backup(db_path)
    connection = sqlite3.connect(db_path)
    try:
        for row, root, new_file_id in migrated:
            existing = connection.execute(
                "SELECT id, file_path, status FROM fileinfo WHERE file_id = ?",
                (new_file_id,),
            ).fetchone()
            if existing:
                if not _same_file(row["file_path"], existing[1]):
                    print(
                        f"CONFLICT id={row['id']} target_id={existing[0]} "
                        f"file={row['filename']} source_and_target_differ"
                    )
                    continue
                connection.execute(
                    "UPDATE fileinfo SET file_path = ?, status = 1 WHERE id = ?",
                    (row["file_path"], existing[0]),
                )
                connection.execute(
                    "UPDATE fileinfo SET status = 0 WHERE id = ?",
                    (row["id"],),
                )
            else:
                connection.execute(
                    "UPDATE fileinfo SET file_id = ?, request_id = ?, status = 1 WHERE id = ?",
                    (new_file_id, root, row["id"]),
                )
        connection.commit()
    finally:
        connection.close()
    print(f"backup={backup}")


if __name__ == "__main__":
    main()
