import { describe, expect, it } from "vitest";

import {
  composerLayoutId,
  resolveComposerFlipLayoutId,
} from "./composerLayout";

describe("composerLayout", () => {
  it("同一会话在欢迎页与对话页拿到同一 layoutId", () => {
    expect(composerLayoutId("session-1")).toBe("composer-session-1");
    expect(resolveComposerFlipLayoutId("session-1", "session-1", false)).toBe(
      composerLayoutId("session-1")
    );
  });

  it("打开历史会话 / 新建会话时 sessionId 不同，不误飞", () => {
    expect(
      resolveComposerFlipLayoutId("session-1", "session-2", false)
    ).toBeUndefined();
    expect(resolveComposerFlipLayoutId(null, "session-1", false)).toBeUndefined();
  });

  it("减弱动态时不参与 shared layout", () => {
    expect(
      resolveComposerFlipLayoutId("session-1", "session-1", true)
    ).toBeUndefined();
  });
});
