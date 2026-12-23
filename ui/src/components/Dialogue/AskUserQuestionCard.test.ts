import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import AskUserQuestionCard, {
  bypassesAskUserEnterShortcut,
} from "./AskUserQuestionCard";
import DesktopControlCard from "./DesktopControlCard";
import type {
  AskUserHitlCardModel,
  DesktopHitlCardModel,
} from "@/conversation/render/hitlCardModel";

function askModel(
  overrides: Partial<AskUserHitlCardModel> = {}
): AskUserHitlCardModel {
  return {
    kind: "ask_user",
    rowId: "ask-1",
    identity: "ask_user_question:ask-1",
    createdAt: "2026-12-23T10:00:00Z",
    pending: true,
    settled: false,
    questionId: "ask-1",
    isFinal: false,
    sessionId: "session-1",
    questions: [
      {
        question: "选择方案",
        header: "",
        multiSelect: false,
        options: [
          { label: "方案 A", description: "" },
          { label: "方案 B", description: "" },
        ],
      },
    ],
    output: { recognized: false, answers: {}, note: "" },
    rawLines: [],
    status: "pending",
    hasNoAnswer: false,
    noAnswerText: "",
    ...overrides,
  };
}

function desktopModel(
  overrides: Partial<DesktopHitlCardModel> = {}
): DesktopHitlCardModel {
  return {
    kind: "desktop_control",
    rowId: "desktop-1",
    identity: "desktop_control:control-1",
    createdAt: "2026-12-23T10:00:00Z",
    pending: true,
    settled: false,
    controlId: "control-1",
    reason: "",
    streamUrl: "",
    status: "pending",
    sessionId: "session-1",
    done: false,
    ...overrides,
  };
}

describe("AskUserQuestionCard keyboard handling", () => {
  it("leaves Enter to native buttons, links, selects and text fields", () => {
    for (const tagName of ["BUTTON", "A", "SELECT", "INPUT", "TEXTAREA"]) {
      expect(bypassesAskUserEnterShortcut(tagName)).toBe(true);
    }
    expect(bypassesAskUserEnterShortcut("DIV")).toBe(false);
  });
});

describe("AskUserQuestionCard visual language", () => {
  it("uses Lucide icons instead of text or emoji glyphs", () => {
    const html = renderToStaticMarkup(
      createElement(AskUserQuestionCard, {
        model: askModel(),
      })
    );

    expect(html).toContain("lucide-circle-question-mark");
    expect(html).toContain("lucide-circle");
    expect(html).not.toContain(">?</span>");
  });

  it("renders desktop control with a Lucide monitor icon", () => {
    const html = renderToStaticMarkup(
      createElement(DesktopControlCard, {
        model: desktopModel(),
      })
    );

    expect(html).toContain("lucide-monitor");
    expect(html).not.toContain("🖥");
  });
});
