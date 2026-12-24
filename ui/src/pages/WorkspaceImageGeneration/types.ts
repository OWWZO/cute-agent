// 生图工作区 类型已下沉到 @/services/imageGenerationTypes（架构降熵 P0 批次4，消除
// services→pages 反向边）。本文件只做 re-export 兼容页面内部的
// 相对引用，新增类型请直接加到 services 侧，不要写回这里。
export * from "@/services/imageGenerationTypes";
