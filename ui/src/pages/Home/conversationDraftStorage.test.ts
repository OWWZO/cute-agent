import { afterEach, describe, expect, it } from "vitest";

import {
  readConversationDrafts,
  writeConversationDrafts,
} from "./conversationDraftStorage";

const storage = new Map<string, string>();

Object.defineProperty(globalThis, "window", {
  configurable: true,
  value: {
    sessionStorage: {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => storage.set(key, value),
      removeItem: (key: string) => storage.delete(key),
    },
  },
});

describe("conversationDraftStorage", () => {
  afterEach(() => storage.clear());

  it("writes and restores non-empty drafts by scope", () => {
    writeConversationDrafts("generic", {
      "session-1": "EDIT_TARGET_ONE",
      "session-2": "",
    });

    expect(readConversationDrafts("generic")).toEqual({
      "session-1": "EDIT_TARGET_ONE",
    });
    expect(readConversationDrafts("other")).toEqual({});
  });

  it("removes the storage entry when all drafts are empty", () => {
    writeConversationDrafts("generic", { "session-1": "draft" });
    writeConversationDrafts("generic", { "session-1": "" });

    expect(readConversationDrafts("generic")).toEqual({});
    expect(storage.size).toBe(0);
  });
});
