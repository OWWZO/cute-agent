import { beforeEach, describe, expect, it, vi } from "vitest";

const toastMock = vi.hoisted(() => {
  const fn = vi.fn();
  return Object.assign(fn, { error: vi.fn(), success: vi.fn() });
});

vi.mock("sonner", () => ({ toast: toastMock }));

import {
  toastDeletedWithUndo,
  toastErrorOnce,
  toastErrorWithRetry,
  toastSuccessOnce,
} from "./toastActions";

describe("toastActions", () => {
  beforeEach(() => {
    toastMock.mockClear();
    toastMock.error.mockClear();
    toastMock.success.mockClear();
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

  it("同文案错误共用 id 合并，成功反馈按调用方 id 合并", () => {
    toastErrorWithRetry("保存失败", vi.fn());
    toastErrorOnce("保存失败");
    const retryId = toastMock.error.mock.calls[0][1].id;
    const onceId = toastMock.error.mock.calls[1][1].id;
    expect(retryId).toBe(onceId);
    toastErrorOnce("另一条错误");
    expect(toastMock.error.mock.calls[2][1].id).not.toBe(retryId);
    toastSuccessOnce("pin:s1", "已置顶");
    toastSuccessOnce("pin:s1", "已取消置顶");
    expect(toastMock.success.mock.calls[0][1].id).toBe("pin:s1");
    expect(toastMock.success.mock.calls[1][1].id).toBe("pin:s1");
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
