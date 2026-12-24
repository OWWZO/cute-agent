// 工作区视图 chunk 预载登记表（架构降熵 P0 批次4 从 router/index.tsx 抽出）。
//
// 为什么单独成文件：components 里的 hover/focus 预取（如 MessageToolbar 预载
// 复盘视图、ModelPicker 预载模型管理）此前直接 import 页面模块，形成
// components→pages 反向边，被 ESLint 边界规则禁止。预载登记归 router 所有，
// components 只调 preloadWorkspaceView(view)，不再认识页面模块路径。
// import 说明符与 Home 内的 lazy 保持一致，仍是同一 chunk，不改变加载行为。
export const workspaceViewLoaders: Record<string, () => Promise<unknown>> = {
  mrag: () => import('@/pages/WorkspaceMRag'),
  'image-generation': () => import('@/pages/WorkspaceImageGeneration'),
  'sub-agents': () => import('@/pages/SubAgentAdmin'),
  models: () => import('@/pages/ModelAdmin'),
  capabilities: () => import('@/pages/CapabilityLibrary'),
  tools: () => import('@/pages/ToolCatalog'),
  featured: () => import('@/pages/FeaturedConversations'),
  channels: () => import('@/pages/ChannelAdmin'),
  'task-review': () => import('@/pages/TaskReview'),
};

/** 预载某个工作区视图 chunk；未知 view 直接 resolve，不抛错。 */
export function preloadWorkspaceView(view: string): Promise<unknown> {
  return workspaceViewLoaders[view]?.() ?? Promise.resolve();
}
