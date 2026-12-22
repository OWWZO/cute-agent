import { beforeEach, describe, expect, it, vi } from "vitest";

const toastMock = vi.hoisted(() => {
  const fn = vi.fn();
  return Object.assign(fn, { error: vi.fn() });
});

vi.mock("sonner", () => ({ toast: toastMock }));

import { toastDeletedWithUndo, toastErrorWithRetry } from "./toastActions";

describe("toastActions", () => {
  beforeEach(() => {
    toastMock.mockClear();
    toastMock.error.mockClear();
  });

  it("错误 toast 带重试动作", () => {
    const onRetry = vi.fn();
    toastErrorWithRetry("保存失败", onRetry);
    expect(toastMock.error).toHaveBeenCalledWith(
      "保存失败",
      expect.objectContaining({
        action: expect.objectContaining({ label: "重试" }),
      })
    );
    const options = toastMock.error.mock.calls[0][1];
    options.action.onClick();
    expect(onRetry).toHaveBeenCalledOnce();
  });

  it("删除 toast 带 5s 撤销动作", () => {
    const onUndo = vi.fn();
    toastDeletedWithUndo("模型已删除", onUndo);
    expect(toastMock).toHaveBeenCalledWith(
      "模型已删除",
      expect.objectContaining({
        duration: 5000,
        action: expect.objectContaining({ label: "撤销" }),
      })
    );
    const options = toastMock.mock.calls[0][1];
    options.action.onClick();
    expect(onUndo).toHaveBeenCalledOnce();
  });
});
