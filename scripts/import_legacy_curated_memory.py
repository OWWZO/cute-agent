#!/usr/bin/env python3
"""旧策展记忆导入 Markdown（spec 034 第 4 批 T044）。

落位规则：用户层（scope=user）进核心层 MEMORY.md，策展层（scope=curated）
进主题文件 memory/topics/legacy-curated.md，原条目时间保留在 claim 元数据注释里。
幂等：import_hash 去重，重复运行不重复追加。

输入二选一：
  --export entries.json   # [{owner_id, scope, content, create_time, update_time}, ...]
  --dsn mysql://...       # 直连旧库读 ai_agent_ltm_curated_entry（需 pymysql）
输出：--home-root <dir>（每用户 Home 根 <dir>/<owner_id>/home/），--dry-run 只打印。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
from collections import defaultdict

CORE_LIMIT = 40_000


def entry_hash(owner: str, scope: str, content: str) -> str:
    material = f"{owner}\n{scope}\n{' '.join(content.split())}"
    return hashlib.sha256(material.encode("utf-8")).hexdigest()


def render_line(entry: dict) -> str:
    owner = str(entry.get("owner_id") or entry.get("ownerId") or "")
    scope = str(entry.get("scope") or "curated")
    content = " ".join(str(entry.get("content") or "").split())
    created = entry.get("create_time") or entry.get("createTime") or ""
    updated = entry.get("update_time") or entry.get("updateTime") or ""
    h = entry_hash(owner, scope, content)
    meta = f"<!-- claim kind=fact subject=legacy-import import_hash={h}"
    if created:
        meta += f" first_seen={str(created).replace(' ', 'T')}"
    if updated:
        meta += f" last_reinforced={str(updated).replace(' ', 'T')}"
    meta += " -->"
    return f"- {content} {meta}"


def plan_writes(entries: list[dict]) -> dict[tuple[str, str], list[str]]:
    writes: dict[tuple[str, str], list[str]] = defaultdict(list)
    for entry in entries:
        owner = str(entry.get("owner_id") or entry.get("ownerId") or "").strip()
        content = str(entry.get("content") or "").strip()
        if not owner or not content:
            continue
        if str(entry.get("status") or "ACTIVE").upper() not in ("ACTIVE", ""):
            continue
        scope = str(entry.get("scope") or "curated").lower()
        rel = "MEMORY.md" if scope == "user" else "memory/topics/legacy-curated.md"
        writes[(owner, rel)].append(render_line(entry))
    return writes


def apply_writes(writes: dict[tuple[str, str], list[str]], home_root: str, dry_run: bool) -> dict:
    report = {"files": 0, "appended": 0, "skipped_duplicate": 0, "overflow_sunk": 0}
    for (owner, rel), lines in sorted(writes.items()):
        path = os.path.join(home_root, owner, "home", *rel.split("/"))
        existing = ""
        if os.path.exists(path):
            with open(path, encoding="utf-8") as f:
                existing = f.read()
        fresh = [ln for ln in lines if ln.split("import_hash=")[-1].split()[0] not in existing]
        report["skipped_duplicate"] += len(lines) - len(fresh)
        if not fresh:
            continue
        header = "" if existing.strip() else (
            "# 长期记忆\n\n" if rel == "MEMORY.md" else "# 旧策展记忆导入\n\n")
        body = existing.rstrip("\n") + ("\n" if existing.strip() else "") + header \
            + "\n".join(fresh) + "\n"
        if rel == "MEMORY.md" and len(body) > CORE_LIMIT:
            topic_rel = "memory/topics/legacy-core-overflow.md"
            pointer = f"\n> 细节已下沉至 `{topic_rel}`（核心层上限 {CORE_LIMIT} 字符）。\n"
            kept, overflow, size = [], [], 0
            for ln in body.splitlines():
                if size + len(ln) + 1 <= CORE_LIMIT - len(pointer):
                    kept.append(ln)
                    size += len(ln) + 1
                else:
                    overflow.append(ln)
            body = "\n".join(kept) + pointer
            topic_path = os.path.join(home_root, owner, "home", *topic_rel.split("/"))
            if not dry_run:
                os.makedirs(os.path.dirname(topic_path), exist_ok=True)
                with open(topic_path, "a", encoding="utf-8") as f:
                    f.write("\n".join(overflow) + "\n")
            report["overflow_sunk"] += len(overflow)
        report["files"] += 1
        report["appended"] += len(fresh)
        if dry_run:
            print(f"[dry-run] {path}: +{len(fresh)} lines")
        else:
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                f.write(body)
    return report


def load_export(path: str) -> list[dict]:
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    return data if isinstance(data, list) else data.get("entries", [])


def load_dsn(dsn: str) -> list[dict]:
    import pymysql
    from urllib.parse import urlparse

    u = urlparse(dsn)
    conn = pymysql.connect(host=u.hostname, port=u.port or 3306, user=u.username,
                           password=u.password, database=u.path.lstrip("/"),
                           cursorclass=pymysql.cursors.DictCursor)
    try:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT owner_id, scope, content, status, create_time, update_time "
                "FROM ai_agent_ltm_curated_entry WHERE deleted = 0 ORDER BY create_time ASC")
            rows = cur.fetchall()
        for r in rows:
            for k in ("create_time", "update_time"):
                if r.get(k) is not None:
                    r[k] = str(r[k])
        return rows
    finally:
        conn.close()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--export")
    ap.add_argument("--dsn")
    ap.add_argument("--home-root", required=True)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    if bool(args.export) == bool(args.dsn):
        ap.error("exactly one of --export / --dsn is required")
    entries = load_export(args.export) if args.export else load_dsn(args.dsn)
    report = apply_writes(plan_writes(entries), args.home_root, args.dry_run)
    print(json.dumps(report, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
