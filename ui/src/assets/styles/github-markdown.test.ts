import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const css = readFileSync(
  new URL("./github-markdown.css", import.meta.url),
  "utf8"
);

describe("github markdown theme variables", () => {
  it("defines light variables unconditionally for explicit light themes", () => {
    expect(css).toContain('.markdown-body, [data-theme="light"] {');
    expect(css).toContain("--fgColor-default: var(--apple-label);");
  });

  it("defines matching dark variables for system and explicit dark themes", () => {
    expect(css).toContain("@media (prefers-color-scheme: dark)");
    expect(css).toContain('.markdown-body:not([data-theme="light"]) {');
    expect(css).toContain('[data-theme="dark"] {');
    expect(css).toContain("--fgColor-default: var(--apple-label);");
    expect(css).toContain("--borderColor-default: var(--apple-separator);");
  });

  it("restores list markers cleared by the global reset", () => {
    expect(css).toMatch(/\.markdown-body ul \{[^}]*list-style-type: disc;/);
    expect(css).toMatch(/\.markdown-body ol \{[^}]*list-style-type: decimal;/);
    expect(css).toMatch(/\.markdown-body ul ul \{[^}]*list-style-type: circle;/);
    expect(css).toMatch(/\.markdown-body ul ul ul \{[^}]*list-style-type: square;/);
  });
});
