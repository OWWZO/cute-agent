import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { EmptyState } from "./empty-state";

describe("EmptyState", () => {
  it("renders title, description and action with data-slot", () => {
    const html = renderToStaticMarkup(
      <EmptyState title="Nothing here" description="Try again" action={<button type="button">Retry</button>} />
    );
    expect(html).toContain('data-slot="empty-state"');
    expect(html).toContain("Nothing here");
    expect(html).toContain("Try again");
    expect(html).toContain("Retry");
  });

  it("accepts ReactNode title for page-level empties like 404", () => {
    const html = renderToStaticMarkup(
      <EmptyState title={<span className="text-4xl">404</span>} variant="compact" />
    );
    expect(html).toContain("404");
    expect(html).toContain("py-6");
  });
});
