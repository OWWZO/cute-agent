import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Button } from "./button";

describe("Button", () => {
  it("marks data-slot so the native-button hover fallback skips it", () => {
    const html = renderToStaticMarkup(<Button>Save</Button>);
    expect(html).toContain('data-slot="button"');
    expect(html).toContain('data-variant="default"');
  });

  it("plain variant keeps caller colours and only adds hover overlay", () => {
    const html = renderToStaticMarkup(
      <Button variant="plain" size="sm" className="bg-action text-text-on-accent">
        Send
      </Button>
    );
    expect(html).toContain('data-variant="plain"');
    expect(html).toContain("bg-action");
    expect(html).toContain("hover:shadow-[inset_0_0_0_999px_var(--apple-fill-2)]");
    expect(html).not.toContain("bg-primary");
  });

  it("caller classes win over variant classes via tailwind-merge", () => {
    const html = renderToStaticMarkup(
      <Button variant="ghost" size="icon-sm" className="h-8 w-8 rounded-lg">
        <span />
      </Button>
    );
    expect(html).toContain("rounded-lg");
    expect(html).not.toMatch(/class="[^"]*\brounded-full\b[^"]*"/);
  });
});
