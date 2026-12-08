/**
 * run / agent 两套状态词表。
 *
 * 文件状态、渠道状态、SOP 状态属于不同领域，各自保留本地映射，不并入这里。
 */
export const RUN_STATUS_LABELS = {
  RUNNING: "进行中",
  SUCCESS: "成功",
  FAILED: "失败",
  TIMEOUT: "超时",
  STOPPED: "已停止",
  WAITING_INPUT: "等待回答",
  REQUESTED: "已发起",
  MODEL_STEP: "模型步骤",
  COMPLETED: "已完成",
} as const;

export const AGENT_STATE_LABELS = {
  run: "运行中",
  done: "已完成",
  fail: "失败",
  stopped: "已停止",
} as const;
