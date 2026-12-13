import { describe, expect, it } from "vitest";

import { resolveBrowserExtensionReady } from "./browserExtensionReady";

describe("resolveBrowserExtensionReady", () => {
  it("识别老 Cute 扩展就绪消息", () => {
    expect(
      resolveBrowserExtensionReady({ source: "cute-extension", type: "browser-extension-ready" })
    ).toBe("legacy");
  });

  it("识别 bsk 扩展就绪消息", () => {
    expect(
      resolveBrowserExtensionReady({ source: "cute-bsk-extension", type: "bsk-extension-ready" })
    ).toBe("bsk");
  });

  it("配对结果消息不算就绪", () => {
    expect(
      resolveBrowserExtensionReady({ source: "cute-extension", type: "browser-pair-result" })
    ).toBeNull();
    expect(resolveBrowserExtensionReady(null)).toBeNull();
  });
});
