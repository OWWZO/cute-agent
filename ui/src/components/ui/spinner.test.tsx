import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Spinner } from "./spinner";

describe("Spinner", () => {
  it("is aria-hidden by default for inline use", () => {
    const html = renderToStaticMarkup(<Spinner className="size-6 text-action" />);
    expect(html).toContain('data-slot="spinner"');
    expect(html).toContain('aria-hidden="true"');
    expect(html).toContain("animate-spin");
    expect(html).toContain("size-6");
    expect(html).not.toContain("size-4");
  });

  it("announces as status when given an aria-label", () => {
    const html = renderToStaticMarkup(<Spinner aria-label="Loading" />);
    expect(html).toContain('role="status"');
    expect(html).toContain('aria-label="Loading"');
    expect(html).not.toContain("aria-hidden");
  });
});
