---
title: 工具目录 OpenCLI Manifest 与任务提交
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: tool catalog + opencli manifest + task dialog submission
source_zread:
supersedes:
superseded_by:
---

# 工具目录 OpenCLI Manifest 与任务提交

## 它解决什么问题

本文说明前端工具目录怎样读取 OpenCLI manifest、归一为工具表单、校验输入，并把文件和 prompt 作为一次 Agent 任务提交。

## 适用范围

- OpenCLI manifest 类型与字段。
- 工具目录模型归一化。
- ToolTaskDialog 表单与提交。
- 前端测试保护。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/pages/ToolCatalog/openCliManifestTypes.ts`
  - `ui/src/pages/ToolCatalog/openCliCatalogModel.ts`
  - `ui/src/pages/ToolCatalog/toolTaskSubmission.ts`
  - `ui/src/pages/ToolCatalog/ToolTaskDialog.tsx`
- 保护测试：
  - `ui/src/pages/ToolCatalog/toolCatalogModel.test.ts`
  - `ui/src/pages/ToolCatalog/ToolCatalog.test.tsx`

## 字段 / 契约来源

manifest 定义 OpenCLI 工具的名称、描述、参数与输入形态；catalog model 把 manifest 转成前端统一工具目录结构；`ui/src/pages/ToolCatalog/toolTaskSubmission.ts` 把表单结果和上传文件转成 Agent 任务提交 payload。

## 默认值与不变量

- manifest 字段必须先归一化再渲染，不能把原始 manifest 直接交给表单。
- 表单校验失败不能提交空 prompt 或缺失文件。
- 文件与 prompt 作为同一次 Agent 任务提交，不能拆成两次。
- 前端生成的工具目录条目不能覆盖后端已注册工具身份。
- manifest 异常时工具目录应降级展示，不影响其它工具。

## 修改检查清单

- 是否改变 manifest 字段映射？
- 是否改变表单推断规则？
- 是否影响提交 payload？
- 是否同步 ToolCatalog 测试？
