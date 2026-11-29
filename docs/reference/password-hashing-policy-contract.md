---
title: 注册密码哈希策略契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: case auth password policy
source_zread:
supersedes:
superseded_by:
---

# 注册密码哈希策略契约

## 适用范围

`PasswordPolicy` 统一注册、改密码和登录时的 BCrypt 边界与错误口径。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/PasswordPolicy.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/command/AuthLoginCommand.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/command/AuthChangePasswordCommand.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/command/AuthRegisterCommand.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthApplicationServiceTest.java`
- 已知漂移：
  - `docs/architecture/auth-and-authorization.md` 只写“密码策略”总称。

## 哈希边界

- BCrypt 只处理原始密码 UTF-8 编码后的前 72 字节；超过 72 字节的注册 / 改密码请求直接拒绝。
- `matches()` 对空 hash 或非法输入返回 false，不抛给调用方。
- 登录统一返回 `Invalid credentials`，不区分账号不存在与密码错误。

## 命令入口

- `AuthRegisterCommand`：注册时校验密码长度边界。
- `AuthChangePasswordCommand`：改密码时校验新密码长度边界。
- `AuthLoginCommand`：登录只承载凭据，不暴露账号存在性。

## 关键不变量

- 不能静默截断超过 72 字节的密码后仍注册成功。
- 登录错误文案不能泄漏账号是否存在。
- 非法 hash 视为校验失败，不是系统异常。
- 注册和改密码必须共用同一策略。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
