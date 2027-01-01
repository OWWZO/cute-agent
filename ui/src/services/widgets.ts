import api from "./index";

const WIDGET_API_PREFIX = "/api/agent/conversation";

/**
 * 会话 widget 读模型（spec 034 第 5 批，runtime_widgets）。
 *
 * <p>后端暂无现成 UI 表面，本 client 先把契约钉住：列表按会话读，
 * 写入走 expectedVersion CAS（新建传 0），版本冲突由服务端报错。</p>
 */
export type RuntimeWidget = {
  widgetId: string;
  ownerUserId?: string | null;
  sessionId: string;
  messageId?: string | null;
  kind: string;
  dataJson?: string | null;
  stateJson?: string | null;
  stateVersion: number;
  createdAt?: string | null;
  updatedAt?: string | null;
};

export type UpsertWidgetRequest = {
  messageId?: string | null;
  kind: string;
  dataJson?: string | null;
  stateJson?: string | null;
  /** CAS 期望版本；新建传 0，更新传当前 stateVersion。 */
  expectedVersion: number;
};

export const widgetsApi = {
  list: (sessionId: string) =>
    api.get<RuntimeWidget[]>(
      `${WIDGET_API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/widgets`
    ) as unknown as Promise<RuntimeWidget[]>,

  upsert: (sessionId: string, widgetId: string, request: UpsertWidgetRequest) =>
    api.put<RuntimeWidget>(
      `${WIDGET_API_PREFIX}/sessions/${encodeURIComponent(
        sessionId
      )}/widgets/${encodeURIComponent(widgetId)}`,
      request
    ) as unknown as Promise<RuntimeWidget>,
};
