import { describe, expect, it, vi } from "vitest";
import type { NavigateFunction } from "react-router-dom";
import {
  goBackOrFallback,
  resolveTaskReviewBack,
  type TaskReviewBackInput,
} from "./backNavigation";

const base: TaskReviewBackInput = {
  historyLength: 3,
  historyIndex: 2,
  fromChatPushState: false,
  backToChatMarker: false,
  preferHistoryBack: true,
  fallbackPath: "/",
};

describe("task review back navigation", () => {
  it("goes back when there is in-app history", () => {
    expect(resolveTaskReviewBack(base)).toEqual({ type: "back" });
  });

  it("goes back to the conversation for the ChatView pushState entry", () => {
    expect(
      resolveTaskReviewBack({
        ...base,
        historyIndex: null,
        fromChatPushState: true,
      })
    ).toEqual({ type: "back" });
  });

  it("goes back from a detail page started from the embedded review", () => {
    expect(
      resolveTaskReviewBack({
        ...base,
        historyIndex: 0,
        backToChatMarker: true,
        fallbackPath: "/?view=task-review",
      })
    ).toEqual({ type: "back" });
  });

  it("falls back home on a direct deep link with no history", () => {
    expect(
      resolveTaskReviewBack({
        ...base,
        historyLength: 1,
        historyIndex: 0,
        fromChatPushState: true,
      })
    ).toEqual({ type: "fallback", path: "/" });
  });

  it("falls back when the only previous entry is outside the app", () => {
    expect(
      resolveTaskReviewBack({ ...base, historyIndex: 0 })
    ).toEqual({ type: "fallback", path: "/" });
  });

  it("falls back to the chat view for the sidebar entry (replace switch)", () => {
    expect(
      resolveTaskReviewBack({ ...base, preferHistoryBack: false })
    ).toEqual({ type: "fallback", path: "/" });
  });

  it("executes navigate(-1) when going back", () => {
    const navigate = vi.fn();
    goBackOrFallback(navigate as unknown as NavigateFunction, {
      historyLength: 3,
      historyIndex: 2,
      fromChatPushState: false,
      backToChatMarker: false,
      preferHistoryBack: true,
      fallbackPath: "/",
    });
    expect(navigate).toHaveBeenCalledWith(-1);
  });

  it("executes a replace navigation to the fallback with no history", () => {
    const navigate = vi.fn();
    goBackOrFallback(navigate as unknown as NavigateFunction, {
      historyLength: 1,
      historyIndex: 0,
      fromChatPushState: false,
      backToChatMarker: false,
      preferHistoryBack: true,
      fallbackPath: "/?view=task-review",
    });
    expect(navigate).toHaveBeenCalledWith("/?view=task-review", {
      replace: true,
    });
  });
});
