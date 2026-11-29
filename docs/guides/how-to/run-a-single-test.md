---
title: 如何运行单个测试
type: how-to
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: Cute-agent-* + ui + cute-tool
source_zread:
supersedes:
superseded_by:
---

# 如何运行单个测试

## 什么时候用这篇

只想验证一个改动点，不想跑完整测试套件时。

## 操作步骤

1. 从 `docs/reference/testing-contract.md` 找到与该不变量对应的保护测试。
2. 判断测试属于 Java、前端还是 Python。
3. Java 测试在对应 Maven 模块下运行单个测试类或单个方法。
4. 前端测试在 `ui/` 下运行对应 Vitest 文件。
5. Python 测试在 `cute-tool/` 下运行对应 pytest 文件。

## Java 根 pom 跳测时的绕行方式

根 `pom.xml` 把 `skipTests` 写成字面量 `true`，`-DskipTests=false` 不能覆盖。需要直接跑单个 JUnit 4 类时，用仓库根目录的 `run-junit.sh`：

```bash
./run-junit.sh <module> <TestClassFqn> [moreFqns...]
```

脚本会编译模块及依赖、生成 `<module>/target/cp.txt`，然后用 `java org.junit.runner.JUnitCore` 直接运行。它主要服务排障；正常构建仍以项目标准 Maven 流程为准。

`Cute-agent-app` 里的测试可能需要跨模块 classes 与 app 自己的 test classpath。脚本头部给出的 `CLASSPATH` / `JUnitCore` 方式是这类场景的人工兜底；`argfile` 在混合路径分隔符下不可靠，直接 `-cp` 又可能触发参数过长。

## 验证方式

- 记录测试名、执行命令和通过 / 失败结果。
- 如果测试失败，先判断是行为变化、环境问题还是测试基线过期。
- 不要把失败测试直接改绿，先确认期望行为。

## 常见失败

- 找错模块：用 `docs/architecture/module-map.md` 重新定位。
- 测试依赖外部服务：优先使用隔离测试或 mock。
- 工作区已有用户改动：不要覆盖，只运行目标测试。

## 回滚或清理

- 测试产生的临时文件按项目约定清理。
- 不删除测试 fixtures。
- 不修改无关测试。
