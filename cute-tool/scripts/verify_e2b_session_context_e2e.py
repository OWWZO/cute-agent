"""真实 E2B 端到端验证：两个会话写同名模块并各自 import。

走完整 Executor + UserSandboxManager 链路，验证会话级 context 隔离在主流程里生效。
结束时 kill 沙箱。
"""

from __future__ import annotations

import os
import sys
import tempfile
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

from cute_tool.tool.code_interpreter_policy import build_permission_policy  # noqa: E402
from cute_tool.tool.e2b_sandbox_backend import E2BPythonSandboxExecutor  # noqa: E402
from cute_tool.tool.user_sandbox_manager import UserSandboxManager  # noqa: E402

OWNER = "visitor:verify-e2e"


def run_session(
    manager: UserSandboxManager,
    root: Path,
    session: str,
    module_value: str,
) -> str:
    workspace = root / f"ws-{session}"
    output_dir = workspace / "output"
    output_dir.mkdir(parents=True, exist_ok=True)
    policy = build_permission_policy(
        profile="analysis",
        workspace_root=str(workspace),
        output_dir=str(output_dir),
        input_files=[],
    )
    executor = E2BPythonSandboxExecutor(
        policy,
        timeout_seconds=60,
        owner_key=OWNER,
        session_id=session,
        manager=manager,
    )
    try:
        result = executor.execute(
            "import importlib\n"
            "from pathlib import Path\n"
            f"Path('probe_mod.py').write_text(\"VALUE = '{module_value}'\\n\", encoding='utf-8')\n"
            "import probe_mod\n"
            "importlib.reload(probe_mod)\n"
            "print('VALUE=' + probe_mod.VALUE)\n"
        )
        return result.stdout.strip()
    finally:
        executor.close()


def main() -> int:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        manager = UserSandboxManager(
            db_path=str(root / "sandbox.db"),
            start_reaper=False,
        )
        sandbox = None
        try:
            first = run_session(manager, root, "e2e-a", "A")
            second = run_session(manager, root, "e2e-b", "B")
            again = run_session(manager, root, "e2e-a", "A")
            rows = manager.oldest_session_contexts(OWNER, 10)
            lease = manager.acquire(OWNER, ensure_desktop=False)
            sandbox = lease.sandbox
            manager.release(OWNER)
            print(f"session-a stdout: {first}")
            print(f"session-b stdout: {second}")
            print(f"session-a 再执行: {again}")
            print(
                "contexts: "
                + ", ".join(
                    f"{row['session_id']}={row['context_id']}"
                    f"@{row['sandbox_id']}"
                    for row in rows
                )
            )
            ok = (
                "VALUE=A" in first
                and "VALUE=B" in second
                and "VALUE=A" in again
                and len(rows) == 2
            )
            print(f"结论：{'全部通过' if ok else '失败'}")
            return 0 if ok else 1
        finally:
            if sandbox is not None:
                try:
                    sandbox.kill()
                except Exception as exc:
                    print(f"kill failed: {exc}")
            manager.shutdown()


if __name__ == "__main__":
    raise SystemExit(main())
