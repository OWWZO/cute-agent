---
title: GenUI 3D 预览生命周期契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: model3d preview + three.js lazy loading + WebGL disposal
source_zread:
supersedes:
superseded_by:
---

# GenUI 3D 预览生命周期契约

## 适用范围

文件预览中的 `model3d` 只是文件类型分类；真正渲染由 `GenUiModel3D` 负责。
本文记录 3D 预览的 URL 白名单、Three.js 懒加载和 GPU 资源释放边界。

## 资源地址解析

`resolveGenUiAssetUrl` 处理模型输出里的 model/media src：

- 允许的协议是 `http:`、`https:`、`blob:`、`data:`；其他协议返回空字符串。
- `blob:` 与 `data:` 直接返回。
- 浏览器可达 URL 或工具文件路径走 `normalizeFileUrlForBrowser`。
- 普通文件名结合 `requestId` 生成文件预览 URL；生成失败时退回原始归一化结果。

模型输出属于不可信输入，URL 解析必须先过白名单，再决定是否请求本地文件预览服务。

## 懒加载与渲染

`ui/src/lib/lazy/three.ts` 对 Three.js、OrbitControls、GLTFLoader、RoomEnvironment 做 memoized import。
`GenUiModel3D` 在 effect 中并行加载依赖，加载返回后检查 `disposed` 与 host ref，避免卸载后继续初始化。
渲染器、PMREM、environment、controls、geometry、material 和纹理都纳入 cleanup 步骤。

## 资源释放

`disposeMaterialTextures` 解决 `Material.dispose()` 不释放 `map` / `normalMap` 等槽位纹理的问题。
调用方传入跨材质共享的 `disposed` Set，避免同一纹理被重复释放。
卸载时还会：

- 停止动画帧与 resize 监听。
- 释放 renderer 与 PMREM generator。
- 遍历场景中的 mesh，释放 geometry、material 和材质纹理。
- 用 `disposed` 标记阻止卸载后的异步回调继续 setState 或重建 WebGL 对象。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| 白名单先于 URL 归一化 | 非法协议不能变成可请求地址 |
| Three.js 依赖懒加载 | 非 3D 页面不加载 WebGL 模块 |
| 卸载后不再初始化 | 异步 import 返回时必须检查 disposed |
| 纹理与材质分别释放 | 只 dispose material 会泄漏 GPU 纹理 |
| 共享纹理只释放一次 | disposed Set 防止重复 dispose |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/components/genui/GenUiModel3D.tsx`
  - `ui/src/components/genui/assetUrl.ts`
  - `ui/src/components/genui/disposeThreeMaterialTextures.ts`
  - `ui/src/lib/lazy/three.ts`
  - `docs/reference/frontend-file-preview-contract.md`
- 保护测试：
  - 前端预览相关测试按组件维护，具体见 `docs/reference/test-suite-map.md`
- 修改检查清单：
  - 是否扩大资源协议白名单？
  - 是否让卸载后的异步加载继续初始化？
  - 是否遗漏 geometry / material / texture 的释放？
  - 是否让共享纹理重复 dispose？

## 变更记录

- 2026-11-29：第 39 轮审计补充 GenUI 3D 预览生命周期。
