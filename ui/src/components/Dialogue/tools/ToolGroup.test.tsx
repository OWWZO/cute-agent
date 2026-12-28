import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it } from "vitest";

import { ToolGroup } from "./ToolGroup";
import {
  resetToolCardOpenState,
  setToolCardOpen,
} from "./toolCardOpenState";

describe("ToolGroup", () => {
  beforeEach(() => {
    resetToolCardOpenState();
  });

  it("标题由调用方传入，不再自己拼「N 个工具 · 已完成」", () => {
    const html = renderToStaticMarkup(
      createElement(ToolGroup, {
        title: "执行了 3 个步骤",
        count: 3,
        defaultOpen: false,
        children: createElement("span", null, "child")
      })
    );

    expect(html).toContain("执行了 3 个步骤");
    // 旧 UI 的「· 已完成」副标题必须消失 —— 它和混合组的「执行了 N 个步骤」是两套
    expect(html).not.toContain("cute-tool-group-meta");
    expect(html).not.toContain("已完成");
  });

  it("不再渲染状态点与列表图标", () => {
    const html = renderToStaticMarkup(
      createElement(ToolGroup, {
        title: "正在执行 · 2 个步骤",
        count: 2,
        defaultOpen: true,
        children: createElement("span", null, "child")
      })
    );

    expect(html).not.toContain("cute-tool-group-meta");
    expect(html).not.toContain("lucide-list");
  });

  it("有失败时标题右侧红字聚合「N 次中 M 次失败」", () => {
    const html = renderToStaticMarkup(
      createElement(ToolGroup, {
        title: "执行了 5 个步骤",
        count: 5,
        failureCount: 2,
        defaultOpen: false,
        children: createElement("span", null, "child")
      })
    );
    expect(html).toContain("5 次中 2 次失败");
    expect(html).toContain("cute-tool-group-failures");
  });

  it("收起时不挂载 children", () => {
    const html = renderToStaticMarkup(
      createElement(ToolGroup, {
        title: "执行了 1 个步骤",
        count: 1,
        defaultOpen: false,
        children: createElement("span", null, "child")
      })
    );

    expect(html).not.toContain("child");
    expect(html).toContain("执行了 1 个步骤");
  });

  it("有稳定 storageKey 时沿用持久化的展开态", () => {
    setToolCardOpen("group:session-1:tool-1", true);

    const html = renderToStaticMarkup(
      createElement(ToolGroup, {
        title: "执行了 2 个步骤",
        count: 2,
        defaultOpen: false,
        storageKey: "group:session-1:tool-1",
        children: createElement("span", null, "child"),
      })
    );

    expect(html).toContain("child");
  });
});
