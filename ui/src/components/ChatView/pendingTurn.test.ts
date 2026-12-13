import { describe, expect, it } from "vitest";

import {
  resolvePendingTurnQuery,
  shouldShowPendingTurn,
} from "./pendingTurn";

describe("pendingTurn", () => {
  it("提交快照优先于上一轮 canonical 文本", () => {
    expect(resolvePendingTurnQuery("本次新提示词", "上一轮提示词")).toBe(
      "本次新提示词"
    );
  });

  it("新 run 还没进投影时显示占位轮", () => {
    expect(
      shouldShowPendingTurn({
        mainRowsMode: true,
        loading: true,
        requestId: "req-new",
        query: "本次新提示词",
        turnIds: ["turn-previous"],
        lastTurnStatus: "SUCCESS",
        lastTurnText: "上一轮提示词",
        isContinuation: false,
      })
    ).toBe(true);
  });

  it("同一 requestId 进入投影后占位轮立即退场", () => {
    expect(
      shouldShowPendingTurn({
        mainRowsMode: true,
        loading: true,
        requestId: "req-new",
        query: "本次新提示词",
        turnIds: ["req-new"],
        lastTurnStatus: "RUNNING",
        lastTurnText: "本次新提示词",
        isContinuation: false,
      })
    ).toBe(false);
  });

  it("运行中投影已带同一句提示词时不再重复渲染", () => {
    expect(
      shouldShowPendingTurn({
        mainRowsMode: true,
        loading: true,
        requestId: "req-new",
        query: "本次新提示词",
        turnIds: ["turn-running"],
        lastTurnStatus: "RUNNING",
        lastTurnText: "本次新提示词",
        isContinuation: false,
      })
    ).toBe(false);
  });

  it("续跑 run 不生成新的占位轮", () => {
    expect(
      shouldShowPendingTurn({
        mainRowsMode: true,
        loading: true,
        requestId: "req-continuation",
        query: "上一轮提示词",
        turnIds: ["turn-previous"],
        lastTurnStatus: "SUCCESS",
        lastTurnText: "上一轮提示词",
        isContinuation: true,
      })
    ).toBe(false);
  });

  it("没有本次提交文本时不显示占位轮", () => {
    expect(
      shouldShowPendingTurn({
        mainRowsMode: true,
        loading: true,
        requestId: "req-new",
        query: "",
        turnIds: [],
        isContinuation: false,
      })
    ).toBe(false);
  });
});
