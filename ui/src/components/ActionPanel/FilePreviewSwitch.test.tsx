// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { FilePreviewSwitch } from "./FilePreviewSwitch";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe("FilePreviewSwitch 图片预览失败上报", () => {
  let root: Root | undefined;
  let container: HTMLDivElement;
  beforeEach(() => {
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
  });
  afterEach(async () => {
    await act(async () => root?.unmount());
    container.remove();
  });

  it("chart 首开旧票破图时通知上层 stat 换新票，不等手动刷新", async () => {
    const onLoadError = vi.fn();
    await act(async () => {
      root!.render(
        <FilePreviewSwitch
          fileUrl="/api/agent/workspace/s1/content?path=workspace%2Fchart.png&ticket=old"
          fileName="chart.png"
          onLoadError={onLoadError}
        />
      );
    });
    const img = container.querySelector("img");
    expect(img).not.toBeNull();
    await act(async () => {
      img!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    expect(onLoadError).toHaveBeenCalledTimes(1);
  });
});
