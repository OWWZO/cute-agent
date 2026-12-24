"""真实 E2B 沙箱验证：会话级 code context 隔离。

对应 docs/plans/archive/2026-11/2026-11-25-e2b-session-context-isolation-plan.md 第一步。
只创建临时沙箱，不触碰业务代码和线上会话；结束时 kill 沙箱。
"""

from __future__ import annotations

import os
import sys
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))


def load_env(path: Path) -> None:
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip())


load_env(ROOT / ".env")

from cute_tool.tool.sandbox_backend_config import (  # noqa: E402
    connect_e2b_sandbox,
    create_e2b_sandbox,
    ensure_e2b_code_interpreter_ready,
    pause_e2b_sandbox,
    require_e2b_api_key,
)

DIR_A = "/home/user/workspace/sessions/verify-context-a"
DIR_B = "/home/user/workspace/sessions/verify-context-b"


def stdout_of(execution) -> str:
    parts = [str(getattr(item, "line", item)) for item in execution.logs.stdout]
    return "\n".join(parts).strip()


def run(sandbox, code: str, context, timeout: float = 60) -> str:
    execution = sandbox.run_code(code, context=context, timeout=timeout)
    error = getattr(execution, "error", None)
    if error is not None:
        raise RuntimeError(
            f"{getattr(error, 'name', 'Error')}: {getattr(error, 'value', error)}"
        )
    return stdout_of(execution)


def main() -> int:
    require_e2b_api_key()
    results: list[tuple[str, bool, str]] = []

    def record(name: str, ok: bool, detail: str) -> None:
        results.append((name, ok, detail))
        print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}")

    sandbox = create_e2b_sandbox(120)
    sandbox_id = sandbox.sandbox_id
    print(f"sandbox={sandbox_id}")
    try:
        ensure_e2b_code_interpreter_ready(sandbox)
        sandbox.commands.run(f"mkdir -p {DIR_A} {DIR_B}", timeout=30)
        sandbox.files.write(f"{DIR_A}/probe_mod.py", "VALUE = 'A'\n")
        sandbox.files.write(f"{DIR_B}/probe_mod.py", "VALUE = 'B'\n")

        ctx_a = sandbox.create_code_context(cwd=DIR_A)
        ctx_b = sandbox.create_code_context(cwd=DIR_B)
        record(
            "1. 两个 context id 不同",
            ctx_a.id != ctx_b.id,
            f"a={ctx_a.id} b={ctx_b.id}",
        )

        probe_a = run(
            sandbox,
            "import os, sys\n"
            "print('CWD=' + os.getcwd())\n"
            "print('CWD_IN_PATH=' + str(os.getcwd() in sys.path))",
            ctx_a,
        )
        probe_b = run(
            sandbox,
            "import os, sys\n"
            "print('CWD=' + os.getcwd())\n"
            "print('CWD_IN_PATH=' + str(os.getcwd() in sys.path))",
            ctx_b,
        )
        record(
            "2. cwd 固定到会话目录",
            f"CWD={DIR_A}" in probe_a and f"CWD={DIR_B}" in probe_b,
            f"a=[{probe_a}] b=[{probe_b}]",
        )

        import_a = run(
            sandbox,
            "import os, sys\n"
            "if os.getcwd() not in sys.path:\n"
            "    sys.path.insert(0, os.getcwd())\n"
            "import probe_mod\n"
            "print('VALUE=' + probe_mod.VALUE)",
            ctx_a,
        )
        import_b = run(
            sandbox,
            "import os, sys\n"
            "if os.getcwd() not in sys.path:\n"
            "    sys.path.insert(0, os.getcwd())\n"
            "import probe_mod\n"
            "print('VALUE=' + probe_mod.VALUE)",
            ctx_b,
        )
        record(
            "3. 同名模块互不污染",
            "VALUE=A" in import_a and "VALUE=B" in import_b,
            f"a=[{import_a}] b=[{import_b}]",
        )

        run(sandbox, "marker = 'kept-42'", ctx_a)
        pause_e2b_sandbox(sandbox, keep_memory=True)
        sandbox = connect_e2b_sandbox(sandbox_id, timeout_sec=300)
        ensure_e2b_code_interpreter_ready(sandbox)
        kept = run(sandbox, "print(marker)", ctx_a)
        record(
            "4. pause(keep_memory=True) 后 context 仍可用",
            kept == "kept-42",
            f"stdout=[{kept}]",
        )

        run(sandbox, "restart_marker = 'before-restart'", ctx_a)
        timed_out = False
        timeout_detail = ""
        try:
            sandbox.run_code("while True: pass", context=ctx_a, timeout=2)
        except Exception as exc:
            timed_out = True
            timeout_detail = f"{type(exc).__name__}"
        sandbox.restart_code_context(ctx_a)
        after_restart = ""
        variable_state = ""
        try:
            after_restart = run(
                sandbox, "print('alive-after-restart')", ctx_a, timeout=30
            )
            variable_state = run(sandbox, "print(restart_marker)", ctx_a, timeout=30)
        except Exception as exc:
            variable_state = f"变量已丢失({type(exc).__name__})"
        record(
            "5. 超时后 restart 恢复且变量丢失",
            timed_out
            and after_restart == "alive-after-restart"
            and variable_state.startswith("变量已丢失"),
            f"timeout={timed_out} after=[{after_restart}] {variable_state} "
            f"{timeout_detail}".strip(),
        )

        timed_out_recreate = False
        try:
            sandbox.run_code("while True: pass", context=ctx_b, timeout=2)
        except Exception:
            timed_out_recreate = True
        sandbox.remove_code_context(ctx_b)
        ctx_b_recreated = sandbox.create_code_context(cwd=DIR_B)
        after_recreate = ""
        try:
            after_recreate = run(
                sandbox,
                "print('alive-after-recreate')",
                ctx_b_recreated,
                timeout=30,
            )
        except Exception as exc:
            timeout_detail += f" | recreate 后仍失败 {type(exc).__name__}"
        record(
            "6. 超时后 remove+recreate 也能恢复",
            timed_out_recreate and after_recreate == "alive-after-recreate",
            f"timeout={timed_out_recreate} after=[{after_recreate}] "
            f"new_id={ctx_b_recreated.id} {timeout_detail}".strip(),
        )

        listed = {item.id for item in sandbox.list_code_contexts()}
        record(
            "7. list_code_contexts 能对账",
            {ctx_a.id, ctx_b_recreated.id}.issubset(listed),
            f"listed={sorted(listed)}",
        )

        sandbox.remove_code_context(ctx_a)
        sandbox.remove_code_context(ctx_b_recreated)
        remaining = {item.id for item in sandbox.list_code_contexts()}
        record(
            "8. remove_code_context 生效",
            ctx_a.id not in remaining and ctx_b_recreated.id not in remaining,
            f"remaining={sorted(remaining)}",
        )
    except Exception:
        traceback.print_exc()
        record("执行异常", False, "见上方 traceback")
    finally:
        try:
            sandbox.kill()
        except Exception as exc:
            print(f"kill failed: {exc}")

    failed = [name for name, ok, _ in results if not ok]
    print("\n=== 汇总 ===")
    for name, ok, detail in results:
        print(f"{'PASS' if ok else 'FAIL'} {name} | {detail}")
    print(f"结论：{'全部通过' if not failed else '存在失败项 ' + ', '.join(failed)}")
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())
