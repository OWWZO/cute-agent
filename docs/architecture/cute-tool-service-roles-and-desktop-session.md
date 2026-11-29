---
title: cute-tool 服务角色与桌面会话
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool service roles + sandbox proxy + desktop session
source_zread:
supersedes:
superseded_by:
---

# cute-tool 服务角色与桌面会话

## 它解决什么问题

本文说明 cute-tool 的 `all/api/sandbox` 三种服务角色、sandbox 反代白名单，以及 owner 级 E2B 桌面会话的生命周期和安全边界。

## 当前系统怎么做

`service_role.py` 定义 all / api / sandbox 三种角色和 `CUTE_SANDBOX_URL`。`api/__init__.py` 按角色装配路由：sandbox 只加载沙箱路由，api 通过 `sandbox_proxy` 反代沙箱调用，all 保留单进程兼容。

`sandbox_proxy.py` 只允许代理 bash、code_execution、desktop_session open/close。桌面会话使用 60 秒超时，其它沙箱调用使用长读超时。

`desktop_session.py` 实现 owner 级 E2B 桌面会话、noVNC 6080 就绪检查和 user-operating hold。Java 侧 `DesktopSessionRemote` 对远端返回的桌面 URL 做出站 URL / SSRF 校验。

## 模块边界

- `cute-tool/cute_tool/service_role.py`
- `cute-tool/cute_tool/api/__init__.py`
- `cute-tool/cute_tool/api/sandbox_proxy.py`
- `cute-tool/cute_tool/tool/desktop_session.py`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/desktopcontrol/DesktopSessionRemote.java`

## 主调用链

1. cute-tool 按角色启动。
2. api 角色收到 sandbox 请求后按白名单反代。
3. desktop_session open 创建 owner 级会话。
4. 等待 noVNC 6080 就绪。
5. 返回桌面 URL 给 Java 侧。
6. Java 侧校验 URL 后交给前端。
7. close 或 reaper 回收会话。

## 关键不变量

- sandbox 代理只允许白名单路径。
- 桌面会话 open/close 使用短超时，其它沙箱调用使用长读超时。
- 桌面会话按 owner 隔离。
- noVNC 未就绪不能返回可用 URL。
- user-operating hold 不能被自动回收打断。
- Java 侧必须校验远端桌面 URL，不能直接信任。

## 已知偏差

- `deployment-view.md` 只写端口和拓扑；本文写角色与反代行为。

## 相关决策

- 角色拆分避免 sandbox 暴露完整 api 路由。
- 桌面会话作为特殊短调用处理。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/service_role.py`
  - `cute-tool/cute_tool/api/__init__.py`
  - `cute-tool/cute_tool/api/sandbox_proxy.py`
  - `cute-tool/cute_tool/tool/desktop_session.py`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/desktopcontrol/DesktopSessionRemote.java`
- 保护测试：
  - `cute-tool/tests/test_service_role_routing.py`
  - `cute-tool/tests/test_desktop_session.py`
- 修改检查清单：
  - 是否扩大 sandbox 代理白名单？
  - 是否改变桌面会话超时？
  - 是否破坏 owner 隔离？
  - 是否绕过 Java URL 校验？
