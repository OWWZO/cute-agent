export type JsonValue =
  | string
  | number
  | boolean
  | null
  | JsonValue[]
  | { [key: string]: JsonValue };

/** 视图树协议（阶段 1 定版，之后只增不改） */
export interface ViewNode {
  tag: string;
  props: Record<string, JsonValue>;
  children: Array<ViewNode | string>;
  handlers?: Record<string, string>;
  key?: string;
}

export type SandboxActionName = 'toAssistant' | 'openUrl' | 'copy';

export interface SandboxAction {
  action: SandboxActionName;
  payload: JsonValue;
}

export type SandboxDiagnosticType =
  | 'runtime'
  | 'banned-api'
  | 'budget'
  | 'tree-limit'
  | 'collision'
  | 'props'
  | 'unknown-component';

export interface SandboxDiagnostic {
  blockId?: string;
  phase: 'runtime' | 'validate';
  errorType: SandboxDiagnosticType;
  message: string;
  sourceHash?: string;
}

export interface SandboxQueryRequest {
  key: string;
  url: string;
  options?: JsonValue;
  force?: boolean;
}

export interface SandboxIntervalRequest {
  id: string;
  delayMs: number;
  enabled: boolean;
}

export interface SandboxRender {
  view: ViewNode | null;
  actions: SandboxAction[];
  diagnostics: SandboxDiagnostic[];
  collisions: string[];
  /** 本次渲染/事件产生的 useValue 变化，由主线程广播给同消息其他块 */
  sharedUpdates?: SharedUpdate[];
  /** 当前块已知的全部 useValue；用于新块加入时与消息级状态对齐 */
  sharedValues?: Record<string, JsonValue>;
  /** useQuery 产生的宿主请求；宿主拉取后通过 __query: 前缀回灌 */
  queries?: SandboxQueryRequest[];
  /** useInterval 产生的宿主定时器声明；只调度，不逐帧穿过沙箱 */
  intervals?: SandboxIntervalRequest[];
}

export interface SharedUpdate {
  key: string;
  value: JsonValue;
}
