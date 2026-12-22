import { describe, expect, it } from "vitest";

import {
  closeConfirm,
  confirm,
  getConfirmState,
  submitConfirm,
} from "./confirm-dialog";

describe("confirm-dialog store", () => {
  it("取消只关 open 不卸载，退出动画有挂载可播", () => {
    confirm({ title: "删除会话？" });
    expect(getConfirmState()?.open).toBe(true);

    closeConfirm();

    const state = getConfirmState();
    expect(state).not.toBeNull();
    expect(state?.open).toBe(false);
    expect(state?.title).toBe("删除会话？");
  });

  it("异步 onOk 期间 pending 且拒绝关闭，成功后才关框", async () => {
    let resolveOk: () => void = () => {};
    confirm({
      title: "保存？",
      onOk: () =>
        new Promise<void>((resolve) => {
          resolveOk = resolve;
        }),
    });

    const submitting = submitConfirm();
    expect(getConfirmState()?.pending).toBe(true);
    expect(getConfirmState()?.open).toBe(true);

    closeConfirm();
    expect(getConfirmState()?.open).toBe(true);

    resolveOk();
    await submitting;
    expect(getConfirmState()?.pending).toBe(false);
    expect(getConfirmState()?.open).toBe(false);
  });

  it("onOk 失败时框内报错且不关框，可重试", async () => {
    let attempts = 0;
    confirm({
      title: "删除？",
      onOk: async () => {
        attempts += 1;
        if (attempts === 1) throw new Error("网络错误");
      },
    });

    await submitConfirm();
    expect(getConfirmState()?.open).toBe(true);
    expect(getConfirmState()?.pending).toBe(false);
    expect(getConfirmState()?.error).toBe("网络错误");

    await submitConfirm();
    expect(getConfirmState()?.error).toBeNull();
    expect(getConfirmState()?.open).toBe(false);
  });
});
