import { describe, expect, it } from "vitest";

import {
  asSessionTaskSnapshot,
  asSessionTasks,
  diffSessionTaskTransitions,
} from "./sessionTaskModel";

describe("asSessionTaskSnapshot", () => {
  it("恢复 bootstrap 返回的会话当前 Todo 快照", () => {
    const snapshot = asSessionTaskSnapshot({
      listId: "session-1",
      tasks: [
        { id: "1", subject: "进行中", status: "in_progress" },
        { id: "2", subject: "已完成", status: "completed" },
      ],
      total: 2,
      pending: 0,
      inProgress: 1,
      completed: 1,
    });

    expect(snapshot).toEqual({
      tasks: [
        {
          id: "1",
          subject: "进行中",
          description: undefined,
          status: "in_progress",
          activeForm: undefined,
          blockedBy: undefined,
        },
        {
          id: "2",
          subject: "已完成",
          description: undefined,
          status: "completed",
          activeForm: undefined,
          blockedBy: undefined,
        },
      ],
      total: 2,
      completed: 1,
      inProgress: 1,
    });
  });

  it("空列表不产生可见快照", () => {
    expect(
      asSessionTaskSnapshot({
        tasks: [],
        total: 0,
        completed: 0,
        inProgress: 0,
      })
    ).toBeNull();
  });

  it("缺失计数时按任务状态推导", () => {
    const snapshot = asSessionTaskSnapshot({
      tasks: [
        { id: "1", subject: "A", status: "completed" },
        { id: "2", subject: "B", status: "in_progress" },
        { id: "3", subject: "C", status: "pending" },
      ],
    });

    expect(snapshot).toMatchObject({
      total: 3,
      completed: 1,
      inProgress: 1,
    });
  });

  it("没有 id 也没有标题的条目被丢弃", () => {
    expect(asSessionTasks([{ status: "pending" }, { id: "1" }])).toEqual([
      {
        id: "1",
        subject: undefined,
        description: undefined,
        status: "pending",
        activeForm: undefined,
        blockedBy: undefined,
      },
    ]);
  });
});

describe("diffSessionTaskTransitions", () => {
  it("首份快照只播报进行中的任务", () => {
    expect(
      diffSessionTaskTransitions(null, [
        { id: "1", subject: "已完成", status: "completed" },
        { id: "2", subject: "进行中", status: "in_progress" },
      ])
    ).toEqual([{ id: "2-started", kind: "started", label: "进行中" }]);
  });

  it("状态变化产出开始 / 完成两条静默行", () => {
    const previous = [
      { id: "1", subject: "任务一", status: "in_progress" },
      { id: "2", subject: "任务二", status: "pending" },
    ];
    const current = [
      { id: "1", subject: "任务一", status: "completed" },
      { id: "2", subject: "任务二", status: "in_progress" },
    ];

    expect(diffSessionTaskTransitions(previous, current)).toEqual([
      { id: "1-completed", kind: "completed", label: "任务一" },
      { id: "2-started", kind: "started", label: "任务二" },
    ]);
  });

  it("状态没变时不产生任何行", () => {
    const tasks = [{ id: "1", subject: "任务一", status: "in_progress" }];
    expect(diffSessionTaskTransitions(tasks, tasks)).toEqual([]);
  });

  it("已完成任务回退到 pending 不算重新开始", () => {
    expect(
      diffSessionTaskTransitions(
        [{ id: "1", subject: "任务一", status: "completed" }],
        [{ id: "1", subject: "任务一", status: "pending" }]
      )
    ).toEqual([]);
  });

  it("没有标题时用描述 / 进行中文案兜底", () => {
    expect(
      diffSessionTaskTransitions(null, [
        { id: "1", description: "描述", status: "in_progress" },
        { id: "2", activeForm: "正在跑", status: "in_progress" },
        { id: "3", status: "in_progress" },
      ]).map((item) => item.label)
    ).toEqual(["描述", "正在跑", "未命名任务"]);
  });
});
