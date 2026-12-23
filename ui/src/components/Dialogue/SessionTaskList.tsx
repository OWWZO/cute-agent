import { FC, memo, useMemo } from "react";
import { CheckIcon, CircleDotIcon } from "lucide-react";
import type { SessionTaskCardModel } from "@/conversation/render/sessionTaskCardModel";
import { diffSessionTaskTransitions } from "./sessionTaskModel";

type SessionTaskListProps = {
  model: SessionTaskCardModel;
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
const SessionTaskList: FC<SessionTaskListProps> = memo(({ model }) => {
  const previous = useMemo(
    () => model.previous?.tasks || null,
    [model.previous]
  );
  const transitions = useMemo(
    () =>
      model.current
        ? diffSessionTaskTransitions(previous, model.current.tasks)
        : [],
    [model.current, previous]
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
          className="flex min-w-0 items-center gap-2 text-ui-base leading-6 text-chat-text-muted"
        >
          {item.kind === "completed" ? (
            <span className="cute-task-check-in inline-flex size-4 shrink-0 items-center justify-center rounded-full bg-[var(--apple-success)] text-white"><CheckIcon className="size-3" strokeWidth={2.5} /></span>
          ) : (
            <CircleDotIcon className="size-4 shrink-0 text-chat-accent" />
          )}
          <span className="min-w-0 truncate">
            {KIND_LABELS[item.kind] ?? item.kind}
            <span className="text-chat-text-soft">「{item.label}」</span>
          </span>
        </div>
      ))}
    </div>
  );
});

SessionTaskList.displayName = "SessionTaskList";

export default SessionTaskList;
