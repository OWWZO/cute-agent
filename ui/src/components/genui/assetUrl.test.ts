import { afterEach, describe, expect, it, vi } from "vitest";
import { genUiAssetHomePath, resolveGenUiAssetUrl } from "./assetUrl";

describe("resolveGenUiAssetUrl", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("rewrites loopback preview urls onto the current origin", () => {
    vi.stubGlobal("window", {
      location: {
        host: "localhost:3000",
        hostname: "localhost",
        protocol: "http:",
      },
    });

    expect(
      resolveGenUiAssetUrl(
        "http://127.0.0.1:1601/v1/file_tool/preview/session-1/bear 3d model.glb"
      )
    ).toBe(
      "http://localhost:3000/tool/v1/file_tool/preview/session-1/bear%203d%20model.glb"
    );
  });

  it("does not guess a preview url from a bare filename or homePath", () => {
    vi.stubGlobal("window", {
      location: {
        host: "localhost:3000",
        hostname: "localhost",
        protocol: "http:",
      },
    });

    expect(resolveGenUiAssetUrl("bear 3d model.glb")).toBe("");
    expect(resolveGenUiAssetUrl("workspace/models/bear.glb")).toBe("");
    // homePath 身份交给调用方 stat 换 previewUrl；裸名/宿主路径不猜。
    expect(genUiAssetHomePath("workspace/models/bear.glb")).toBe(
      "workspace/models/bear.glb"
    );
    expect(genUiAssetHomePath("bear.glb")).toBe("");
    expect(genUiAssetHomePath("/home/user/workspace/models/bear.glb")).toBe("");
    expect(genUiAssetHomePath("../secret.glb")).toBe("");
  });

  it("keeps blob and data urls unchanged", () => {
    expect(resolveGenUiAssetUrl("blob:http://localhost/abc")).toBe(
      "blob:http://localhost/abc"
    );
    expect(resolveGenUiAssetUrl("data:model/gltf-binary;base64,xx")).toBe(
      "data:model/gltf-binary;base64,xx"
    );
  });

  it.each([
    "javascript:alert(1)",
    "file:///etc/passwd",
    "ftp://example.com/a.bin",
  ])("rejects unsafe scheme %s", (value) => {
    expect(resolveGenUiAssetUrl(value)).toBe("");
  });

  it("keeps https asset urls", () => {
    expect(resolveGenUiAssetUrl("https://example.com/a.glb")).toBe(
      "https://example.com/a.glb"
    );
  });
});
