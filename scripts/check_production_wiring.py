#!/usr/bin/env python3
"""假实现接线检查（correct 类 10）。

抓「链路/类建了、生产没接通」：生产类只被测试引用、生产代码零引用，
单测照样绿、生产走旧链。存量清单进 baseline，只对新增报警
（correct：模式已普遍时只在新增时失败）；baseline 里的类接通生产后
应从 baseline 删除，脚本会提示过期条目。
用法：
  check_production_wiring.py [--root <repo>] [--update-baseline]
"""
import re
import sys
from pathlib import Path

BASELINE = Path(__file__).with_name("production-wiring-baseline.txt")
IDENT = re.compile(r"[A-Z][A-Za-z0-9_]*")


def collect(root: Path):
    main_files = sorted(root.glob("*/src/main/java/**/*.java"))
    test_files = sorted(root.glob("*/src/test/java/**/*.java"))
    # 单遍抽标识符集合，避免逐类全仓正则（首版 O(n^2) 跑了 3 分钟没完）
    main_idents = {
        p: set(IDENT.findall(p.read_text(encoding="utf-8", errors="ignore")))
        for p in main_files
    }
    test_idents = set()
    for p in test_files:
        test_idents |= set(IDENT.findall(p.read_text(encoding="utf-8", errors="ignore")))
    ref_count = {}
    for path, idents in main_idents.items():
        for ident in idents:
            if ident != path.stem:
                ref_count[ident] = ref_count.get(ident, 0) + 1
    test_only = []
    for path in main_files:
        name = path.stem
        if name.endswith("Test") or name == "package-info":
            continue
        # Spring 入口类由框架装配、代码里本就无人引用，不算假实现
        if name.endswith(("Controller", "Configuration", "Application")):
            continue
        text = path.read_text(encoding="utf-8", errors="ignore")
        if any(a in text for a in ("@RestController", "@Configuration", "@SpringBootApplication")):
            continue
        if ref_count.get(name, 0) == 0 and name in test_idents:
            test_only.append(f"{name}  # {path.relative_to(root)}")
    return sorted(test_only)


def main() -> int:
    args = sys.argv[1:]
    root = Path(".")
    if "--root" in args:
        root = Path(args[args.index("--root") + 1])
    current = collect(root)
    if "--update-baseline" in args:
        BASELINE.write_text("\n".join(current) + "\n", encoding="utf-8")
        print(f"baseline updated: {len(current)} test-only production classes")
        return 0
    baseline = []
    if BASELINE.exists():
        baseline = [l for l in BASELINE.read_text(encoding="utf-8").splitlines() if l.strip()]
    new = [c for c in current if c not in baseline]
    stale = [c for c in baseline if c not in current]
    for c in stale:
        print(f"stale baseline entry (已接通生产或已删除，请从 baseline 移除): {c}")
    if new:
        print("新增「只被测试引用的生产类」——链路建了生产没接，或确属工具/入口类需登记 baseline 并说明：")
        print("\n".join(new))
        return 1
    print(f"production wiring check OK: {len(current)} known test-only classes in baseline, no new")
    return 0


if __name__ == "__main__":
    sys.exit(main())
