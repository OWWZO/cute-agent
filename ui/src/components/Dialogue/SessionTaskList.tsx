import { FC, memo, useMemo } from "react";
import { ListIcon } from "lucide-react";
import type { SessionTaskCardModel } from "@/conversation/render/sessionTaskCardModel";
import {
  diffSessionTaskTransitions,
  extractSessionTaskSnapshot,
  findPreviousSessionTasks,
} from "./sessionTaskModel";

type SessionTaskListProps = {
  tool?: CHAT.Task;
  model?: SessionTaskCardModel;
  chat?: CHAT.SessionTurnSummary;
};

/** 未知 kind 原样展示，避免新增状态被静默误标成「开始」。 */
const KIND_LABELS: Record<string, string> = {
  completed: "完成",
  started: "开始",
};

/**
 * 时间线内：仅渲染 todo 状态变化（完成 / 开始）。
 * 完整列表见输入框上方 SessionTaskComposerBar。
 */
const SessionTaskList: FC<SessionTaskListProps> = memo(({ tool, model, chat }) => {
  const current = useMemo(
    () => model?.current ?? extractSessionTaskSnapshot(tool),
    [model, tool]
  );
  const previousTool = useMemo(
    () => (model ? undefined : tool ? findPreviousSessionTasks(chat, tool) : undefined),
    [chat, model, tool]
  );
  const previous = useMemo(
    () =>
      model
        ? model.previous?.tasks || null
        : extractSessionTaskSnapshot(previousTool)?.tasks || null,
    [model, previousTool]
  );
  const transitions = useMemo(
    () =>
      current
        ? diffSessionTaskTransitions(previous, current.tasks)
        : [],
    [current, previous]
  );

  if (!transitions.length) {
    return null;
  }

  return (
    <div
      className="timeline-segment-enter mt-1 flex flex-col gap-1 py-0.5 pl-0.5"
      data-testid="session-task-transitions"
    >
      {transitions.map((item) => (
        <div
          key={item.id}
          className="flex min-w-0 items-center gap-2 text-ui-base leading-6 text-[var(--chat-text-muted)]"
        >
          <ListIcon className="size-3.5 shrink-0 opacity-70" strokeWidth={1.75} />
          <span className="min-w-0 truncate">
            {KIND_LABELS[item.kind] ?? item.kind}
            <span className="text-[var(--chat-text-soft)]">「{item.label}」</span>
          </span>
        </div>
      ))}
    </div>
  );
});

SessionTaskList.displayName = "SessionTaskList";

export default SessionTaskList;
