# cute-tool 测试基线

> 记录时间：2026-12-24（架构降熵 P1 批次D 清零后）。
> 判定标准以「CI 干净环境能跑」为准：无 `.env`、无本地服务、
> 无外部模型/Qdrant，`uv sync --frozen --group dev` 后全量真跑。

## 运行方式

```bash
cd cute-tool
uv sync --frozen --group dev
uv run --no-sync python -m pytest -q -p no:cacheprovider tests/
```

无 deselect、无 `--continue-on-collection-errors`。环境依赖用例
在测试内显式 skip（opt-in 环境变量门控），登记表见
`docs/architecture/entropy-p1-progress.md` 批次D。

## 基线结果（2026-12-24 本地 Windows 干净环境实跑）

```
868 passed, 5 skipped, 68 subtests passed
```

5 条 skipped 均为显式隔离登记：grok live 探测 2 条
（`RUN_LIVE_GROK_TEST=1`）、MRAG VLM 联调 1 条
（`RUN_MRAG_VLM_SMOKE_TEST=1`）、E2B 桌面诊断 1 条
（`RUN_E2B_DESKTOP_DIAGNOSTIC=1`）、POSIX 权限位 1 条
（Windows 不适用，CI ubuntu 上真跑）。

## 历史注记

- 2026-10-21 旧基线（6 failed / 304 passed + 4 项 deselect）已
  过期作废；存量红逐项处置见 P1 进度文件批次D。
- `test_python_sandbox_executor` 在 Windows 上偶发临时目录清理
  WinError 32（runner 子进程退出后目录被系统短暂锁定），已用
  `ignore_cleanup_errors=True` 只容错清理，断言不变；不要用
  清理失败判定功能回归。
- 回归判定统一用 pytest，不要混用 unittest discover（发现范围
  不同：裸 `test_*` 函数与 `pytest.raises` 不被 unittest 收集）。
