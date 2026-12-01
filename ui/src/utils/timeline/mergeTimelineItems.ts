import type { AgentTimelineItem } from "@/types/timeline";
import { TimelineStore } from "./timelineStore";

/**
 * 合并同一 run 的历史 timeline 与实时 timeline。
 *
 * 实时流只保证“从连接时刻开始继续推送”，不是历史快照的替代品。
 * 历史项在前、实时项在后；同 itemId 由 TimelineStore 按 seq/状态做幂等升级，
 * 因此新步骤只会追加，不会把已经落库的旧步骤覆盖掉。
 */
export function mergeTimelineItems(
  history: AgentTimelineItem[] | undefined,
  live: AgentTimelineItem[] | undefined
): AgentTimelineItem[] {
  if (!history?.length) {
    return live?.length ? [...live] : [];
  }
  if (!live?.length) {
    return [...history];
  }
  const store = new TimelineStore(history);
  // live.items 是 useRunTimeline 已经累积后的完整视图，不是待拼接的增量。
  // 合并到历史底稿时必须按 snapshot 覆盖，否则每次 live 更新都会把同一段
  // 累计正文再 append 一遍。
  store.upsertMany(live.map((item) => ({
    ...item,
    contentMode: "snapshot" as const,
  })));
  return store.values();
}

export default mergeTimelineItems;
