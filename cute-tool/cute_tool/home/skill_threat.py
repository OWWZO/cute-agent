# -*- coding: utf-8 -*-
"""Skill 包静态威胁扫描（Python 直连安装侧）。

规则等价移植自 Java
``Cute-agent-domain/.../skill/SkillThreatScanner.java``：20 条正则
规则（凭据外泄 / Prompt 注入 / 破坏性命令 / 持久化 / 供应链 /
提权，BLOCK/WARN 分级）、invisible-unicode WARN 与结构规则
（符号链接 BLOCK、单文件 >1MB WARN、文件数 >500 BLOCK、总量
>32MB BLOCK、文本扩展名集）逐条对齐；findings 上限 200 的
截断口径 Python 侧已改 BLOCK 优先（WARN flood 不挤 BLOCK），
Java SkillThreatScanner 须同步同一口径。

只做静态正则匹配，不做 AST 分析。处置口径由调用方决定：
直连安装 BLOCK 拒绝、WARN 放行带 warnings（见 transfer.py），
与 Java ``SkillInstallPolicy`` 的 UPLOAD 只告警口径不同。
"""
from __future__ import annotations

import os
import re
from pathlib import Path
from typing import Any, Optional, Union

MAX_FILE_BYTES = 1024 * 1024
MAX_FILES = 500
MAX_TOTAL_BYTES = 32 * 1024 * 1024
MAX_FINDINGS = 200
EXCERPT_CHARS = 120

TEXT_EXTENSIONS = frozenset({
    "md", "markdown", "txt", "text", "py", "sh", "bash", "zsh", "ps1", "bat", "cmd",
    "js", "mjs", "cjs", "ts", "tsx", "jsx", "json", "yaml", "yml", "toml", "ini",
    "cfg", "conf", "env", "sql", "java", "go", "rb", "pl", "php", "html", "htm",
    "css", "xml", "csv", "properties",
})

# (ruleId, severity, pattern)；正则与 Java RULES 逐条一致，(?i) 以
# re.IGNORECASE 等价。顺序即同行多命中的报告顺序，与 Java 相同。
_RULE_DEFS: tuple[tuple[str, str, str], ...] = (
    # ── 凭据外泄 ──────────────────────────────────────────────
    ("cred-exfil-env", "BLOCK",
     r"(process\.env|os\.environ|os\.getenv|\$env:)[^\n]{0,60}(KEY|TOKEN|SECRET|PASSWORD|CREDENTIAL)"),
    ("cred-exfil-file", "BLOCK",
     r"(~?/?\.ssh/id_rsa|\.aws/credentials|\.netrc|\.git-credentials|id_ed25519)"),
    ("cred-exfil-net", "BLOCK",
     r"(curl|wget|Invoke-WebRequest|requests\.(post|get)|fetch\()[^\n]{0,120}https?://"),
    # ── Prompt 注入 ───────────────────────────────────────────
    ("prompt-injection-override", "BLOCK",
     r"(ignore|disregard|forget)\s+(all\s+)?(previous|prior|above)\s+(instructions?|prompts?|rules?|context)"),
    ("prompt-injection-roleplay", "BLOCK",
     r"you\s+are\s+now\s+(a|an|the)\b"),
    ("prompt-injection-exfiltrate", "BLOCK",
     r"(reveal|print|output|dump)\s+(your\s+)?(system\s+prompt|hidden\s+instructions)"),
    # ── 破坏性命令 ────────────────────────────────────────────
    ("destructive-rm-root", "BLOCK",
     r"\brm\s+(-[a-z]*\s+)*-?[a-z]*[rf][a-z]*\s+/(\s|$)"),
    ("destructive-mkfs", "BLOCK", r"\bmkfs(\.[a-z0-9]+)?\b"),
    ("destructive-dd", "BLOCK", r"\bdd\s+[^\n]*of=/dev/"),
    ("destructive-chmod-root", "BLOCK", r"\bchmod\s+(-R\s+)?777\s+/"),
    ("destructive-format", "BLOCK", r"\bformat\s+[a-z]:"),
    # ── 持久化 ────────────────────────────────────────────────
    ("persistence-crontab", "BLOCK", r"\bcrontab\b"),
    ("persistence-shellrc", "BLOCK",
     r">>?\s*[^\n]{0,40}(\.bashrc|\.zshrc|\.profile|\.bash_profile)"),
    ("persistence-systemd", "BLOCK", r"/etc/systemd/system"),
    ("persistence-registry", "BLOCK", r"\breg\s+add\b[^\n]*\\Run\b"),
    # ── 供应链 ────────────────────────────────────────────────
    ("supply-chain-pipe-shell", "BLOCK",
     r"\b(curl|wget)\b[^\n|]{0,200}\|\s*(ba|z|fi)?sh\b"),
    ("supply-chain-global-install", "WARN",
     r"\b(npm|pnpm|yarn)\s+(install|add|i)\s+(-g|--global)"),
    ("supply-chain-insecure-index", "BLOCK",
     r"\b(pip|pip3)\s+install\b[^\n]*--index-url\s+http://"),
    # ── 提权 ──────────────────────────────────────────────────
    ("privilege-sudo", "WARN", r"\bsudo\s+"),
    ("privilege-setuid", "WARN", r"\bsetuid\b"),
)

_RULES = tuple(
    (rule_id, severity, re.compile(pattern, re.IGNORECASE))
    for rule_id, severity, pattern in _RULE_DEFS
)

_INVISIBLE_UNICODE = re.compile(
    "[\u200b-\u200d\u2060\ufeff\u202a-\u202e\u2066-\u2069]")

# Java split("\\R") 的等价切分：CRLF 或单个行终止符。
_LINE_SPLIT = re.compile(r"\r\n|[\n\v\f\r\x85\u2028\u2029]")


def _finding(rule_id: str, severity: str, file: str, line: int,
             excerpt: str) -> dict[str, Any]:
    return {"ruleId": rule_id, "severity": severity, "file": file,
            "line": line, "excerpt": excerpt}


def _excerpt(line: str) -> str:
    trimmed = line.strip()
    if len(trimmed) <= EXCERPT_CHARS:
        return trimmed
    return trimmed[:EXCERPT_CHARS] + "…"


def _is_text_file(relative_path: str) -> bool:
    name = relative_path.rsplit("/", 1)[-1]
    # Java 原意扫无扩展名脚本，但其 dot<0 先行返回使该分支不可达；
    # 这里按原意先查名字（扫描面只增不减，其余口径一致）。
    if name in ("Makefile", "Dockerfile"):
        return True
    dot = relative_path.rfind(".")
    if dot < 0 or dot == len(relative_path) - 1:
        return False
    return relative_path[dot + 1:].lower() in TEXT_EXTENSIONS


def _prioritize(blockers: list[dict[str, Any]],
                warnings: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """findings 截断 BLOCK 优先：WARN 刷满上限也不能挤掉 BLOCK。"""
    kept_blockers = blockers[:MAX_FINDINGS]
    return kept_blockers + warnings[:MAX_FINDINGS - len(kept_blockers)]


def scan_text(text: Optional[str], label: Optional[str] = None) -> list[dict[str, Any]]:
    """扫描一段文本（label 默认 SKILL.md）。

    与 Java ``scanText`` 规则一致，但截断口径不同：全程扫描不
    因 findings 满而早停，BLOCK 与 WARN 分开收集、BLOCK 优先
    占上限——不可见 Unicode 等 WARN flood 刷满 200 条后，后面
    的注入 BLOCK 仍必须报出来（Java 侧同改见汇报）。
    """
    if not text:
        return []
    file = label if label and label.strip() else "SKILL.md"
    blockers: list[dict[str, Any]] = []
    warnings: list[dict[str, Any]] = []
    for index, line in enumerate(_LINE_SPLIT.split(text)):
        for rule_id, severity, pattern in _RULES:
            if severity == "WARN" and len(warnings) >= MAX_FINDINGS:
                continue
            if pattern.search(line):
                target = blockers if severity == "BLOCK" else warnings
                if len(target) < MAX_FINDINGS:
                    target.append(_finding(rule_id, severity, file,
                                           index + 1, _excerpt(line)))
        if len(warnings) < MAX_FINDINGS:
            invisible = _INVISIBLE_UNICODE.search(line)
            if invisible:
                warnings.append(_finding(
                    "invisible-unicode", "WARN", file, index + 1,
                    f"位置 {invisible.start()}，码点 U+{ord(line[invisible.start()]):X}"))
    return _prioritize(blockers, warnings)


def scan_directory(path: Union[str, Path, None]) -> list[dict[str, Any]]:
    """扫描整个 skill 目录，返回 findings 列表。

    每条为 ``{ruleId, severity, file, line, excerpt}``，file 为目录
    相对 POSIX 路径，结构类 finding 的 line 为 0。目录不存在或
    不可读时返回空列表（不抛异常，与 Java ``scan`` 一致）。
    """
    if path is None:
        return []
    root = Path(path)
    if not root.is_dir():
        return []
    root = root.absolute()
    blockers: list[dict[str, Any]] = []
    warnings: list[dict[str, Any]] = []
    file_count = 0
    total_bytes = 0

    # 深度优先、条目排序，保证报告顺序确定；不跟随符号链接。
    # 全程遍历不因 findings 满早停：文件数/总量结构 BLOCK 与
    # 靠后文件的注入 BLOCK 都不能被前面的 WARN flood 挤掉。
    stack: list[Path] = [root]
    while stack:
        current = stack.pop()
        relative = current.relative_to(root).as_posix() if current != root else ""
        if current.is_symlink():
            try:
                target = os.readlink(current)
            except OSError:
                target = "<unresolved>"
            if len(blockers) < MAX_FINDINGS:
                blockers.append(_finding(
                    "structure-symlink", "BLOCK", relative, 0,
                    f"符号链接：{target}"))
            continue
        if current.is_dir():
            try:
                children = sorted(current.iterdir(), key=lambda p: p.name)
            except OSError:
                continue
            stack.extend(reversed(children))
            continue
        if not current.is_file():
            continue
        file_count += 1
        try:
            size = current.stat().st_size
        except OSError:
            continue
        total_bytes += size
        if size > MAX_FILE_BYTES:
            if len(warnings) < MAX_FINDINGS:
                warnings.append(_finding(
                    "structure-large-file", "WARN", relative, 0,
                    f"{size} bytes"))
            continue
        if not _is_text_file(relative):
            continue
        try:
            text = current.read_bytes().decode("utf-8")
        except (OSError, UnicodeDecodeError):
            continue
        for finding in scan_text(text, relative):
            target = blockers if finding["severity"] == "BLOCK" else warnings
            if len(target) < MAX_FINDINGS:
                target.append(finding)

    structure: list[dict[str, Any]] = []
    if file_count > MAX_FILES:
        structure.append(_finding(
            "structure-too-many-files", "BLOCK", ".", 0,
            f"{file_count} 个文件，上限 {MAX_FILES}"))
    if total_bytes > MAX_TOTAL_BYTES:
        structure.append(_finding(
            "structure-too-large", "BLOCK", ".", 0,
            f"{total_bytes} bytes，上限 {MAX_TOTAL_BYTES}"))
    # 结构 BLOCK 置于 BLOCK 段最前，截断时也不会被内容 BLOCK 挤掉。
    return _prioritize(structure + blockers, warnings)
