export type SessionTask = {
  id: string;
  subject?: string;
  description?: string;
  status?: string;
  activeForm?: string;
  blockedBy?: string[];
};

export type SessionTaskSnapshot = {
  tasks: SessionTask[];
  total: number;
  completed: number;
  inProgress: number;
};

export type SessionTaskTransition = {
  id: string;
  kind: "completed" | "started";
  label: string;
};

function asRecord(value: unknown): Record<string, unknown> {
  return typeof value === "object" && value !== null
    ? (value as Record<string, unknown>)
    : {};
}

export function asSessionTasks(raw: unknown): SessionTask[] {
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .filter((item): item is Record<string, unknown> => typeof item === "object" && item !== null)
    .map((item) => ({
      id: String(item.id || ""),
      subject: item.subject ? String(item.subject) : undefined,
      description: item.description ? String(item.description) : undefined,
      status: item.status ? String(item.status) : "pending",
      activeForm: item.activeForm ? String(item.activeForm) : undefined,
      blockedBy: Array.isArray(item.blockedBy)
        ? item.blockedBy.map((id) => String(id))
        : undefined,
    }))
    .filter((item) => item.id || item.subject);
}

export function asSessionTaskSnapshot(raw?: unknown): SessionTaskSnapshot | null {
  const root = asRecord(raw);
  const tasks = asSessionTasks(root.tasks);
  if (!tasks.length) {
    return null;
  }
  const total = Number(root.total ?? tasks.length);
  const completed = Number(
    root.completed ??
      tasks.filter((task) => task.status === "completed").length
  );
  const inProgress = Number(
    root.inProgress ??
      tasks.filter((task) => task.status === "in_progress").length
  );
  return { tasks, total, completed, inProgress };
}

function taskLabel(task: SessionTask): string {
  return (task.subject || task.description || task.activeForm || "未命名任务").trim();
}

/**
 * Diff consecutive session_tasks snapshots into quiet timeline lines.
 */
export function diffSessionTaskTransitions(
  previous: SessionTask[] | null | undefined,
  current: SessionTask[]
): SessionTaskTransition[] {
  const prevMap = new Map((previous || []).map((task) => [task.id, task]));
  const transitions: SessionTaskTransition[] = [];

  for (const task of current) {
    const prev = prevMap.get(task.id);
    const label = taskLabel(task);
    const prevStatus = prev?.status || "";
    const nextStatus = task.status || "pending";

    if (nextStatus === "completed" && prevStatus !== "completed") {
      transitions.push({
        id: `${task.id}-completed`,
        kind: "completed",
        label,
      });
      continue;
    }

    if (
      nextStatus === "in_progress" &&
      prevStatus !== "in_progress" &&
      prevStatus !== "completed"
    ) {
      transitions.push({
        id: `${task.id}-started`,
        kind: "started",
        label,
      });
    }
  }

  // First snapshot: announce started tasks only
  if (!previous?.length) {
    return current
      .filter((task) => task.status === "in_progress")
      .map((task) => ({
        id: `${task.id}-started`,
        kind: "started" as const,
        label: taskLabel(task),
      }));
  }

  return transitions;
}
