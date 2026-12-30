import { describe, expect, it } from "vitest";

import {
  CHAT_PANEL_DEFAULT_SIZE,
  CHAT_PANEL_MIN_SIZE,
  clampWorkspaceLeftWidth,
  panelPercent,
  resolveDefaultLeftWidth,
  resolveWorkspacePanelLayout,
  WORKSPACE_PANEL_MIN_SIZE,
} from "./useWorkspacePanels";

describe("workspace panel width calculation", () => {
  it("clamps widths to the supported desktop range", () => {
    expect(clampWorkspaceLeftWidth(10)).toBe(24);
    expect(clampWorkspaceLeftWidth(42)).toBe(42);
    expect(clampWorkspaceLeftWidth(80)).toBe(68);
  });

  // react-resizable-panels 把裸数字解释为像素（24 = 24px），只有字符串才是百分比。
  // 回归：曾直接传 24 / 56，对话区被压成 56px 宽，工作区吃掉整屏。
  it("emits percentage strings for Panel size props", () => {
    expect(panelPercent(24)).toBe("24%");
    expect(panelPercent(50)).toBe("50%");
    expect(panelPercent(56)).toBe("56%");
  });

  // 回归：defaultSize 曾绑定拖拽中变化的宽度 state，库会把布局重置回原值，
  // 分隔条只能挪动一两像素就被拽回 —— 表现为「中间那条线拖不动」。
  it("对话列像素下限是 px 字符串，不是裸数字/百分比", () => {
    expect(CHAT_PANEL_MIN_SIZE).toBe("320px");
  });

  it("keeps the panel default size a static percentage", () => {
    expect(CHAT_PANEL_DEFAULT_SIZE).toMatch(/^\d+(\.\d+)?%$/);
  });

  it("默认工作区约 400px：宽屏对话列占比随视口放大，窄屏退回 50/50", () => {
    // 1440 视口扣 280 侧栏 = 1160 容器，工作区 400 → 对话约 65.5%
    expect(resolveDefaultLeftWidth(1440)).toBeCloseTo(65.5, 0);
    expect(resolveDefaultLeftWidth(1280)).toBeCloseTo(60, 0);
    expect(resolveDefaultLeftWidth(1024)).toBe(50);
    expect(resolveDefaultLeftWidth(2560)).toBe(68);
  });

  it("collapses the workspace to zero width instead of redistributing it", () => {
    expect(resolveWorkspacePanelLayout(56, true)).toEqual({
      chat: 100,
      workspace: 0,
    });
    expect(resolveWorkspacePanelLayout(56, false)).toEqual({
      chat: 56,
      workspace: 44,
    });
  });
});

describe("右面板挤压回归", () => {
  it("工作区有像素下限，不被百分比压扁", () => {
    expect(WORKSPACE_PANEL_MIN_SIZE).toBe("320px");
  });
});
