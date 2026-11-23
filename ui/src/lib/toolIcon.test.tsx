import { describe, expect, it } from "vitest";
import {
  Bot,
  ClipboardCheck,
  CodeXml,
  FileText,
  Lightbulb,
  ListChecks,
  ListTodo,
  MessageCircleQuestion,
  MonitorSmartphone,
  Search,
  Wrench,
} from "lucide-react";

import { resolveToolIcon } from "./toolIcon";

describe("resolveToolIcon", () => {
  it("按 messageType 返回对应图标", () => {
    expect(resolveToolIcon("plan")).toBe(ListChecks);
    expect(resolveToolIcon("plan_thought")).toBe(Lightbulb);
    expect(resolveToolIcon("tool_call")).toBe(Wrench);
    expect(resolveToolIcon("tool_result")).toBe(Wrench);
    expect(resolveToolIcon("ask_user_question")).toBe(MessageCircleQuestion);
    expect(resolveToolIcon("desktop_control")).toBe(MonitorSmartphone);
    expect(resolveToolIcon("plan_approval")).toBe(ClipboardCheck);
    expect(resolveToolIcon("session_tasks")).toBe(ListTodo);
    expect(resolveToolIcon("browser")).toBe(Search);
    expect(resolveToolIcon("deep_search")).toBe(Search);
    expect(resolveToolIcon("file")).toBe(FileText);
    expect(resolveToolIcon("code")).toBe(CodeXml);
    expect(resolveToolIcon("html")).toBe(CodeXml);
    expect(resolveToolIcon("Agent")).toBe(Bot);
  });

  it("原型键与未知类型回退到通用工具图标", () => {
    for (const key of ["toString", "constructor", "hasOwnProperty", "valueOf"]) {
      expect(resolveToolIcon(key)).toBe(Wrench);
    }
    expect(resolveToolIcon("no-such-type")).toBe(Wrench);
  });
});
