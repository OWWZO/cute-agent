import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

const layoutCss = readFileSync(
  resolve(import.meta.dirname, "../../styles/global-legacy.css"),
  "utf8"
);

describe("collapsed workspace layout", () => {
  it("hides the retained workspace panel and gives chat the full row", () => {
    expect(layoutCss).toContain(
      '.cute-chat-workspace-layout[data-workspace-open="false"] > #chat'
    );
    expect(layoutCss).toContain(
      '.cute-chat-workspace-layout[data-workspace-open="false"] > #workspace'
    );
  });
});
