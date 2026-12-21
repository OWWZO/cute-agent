import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Alert, InlineError } from "./alert";

describe("error states", () => {
  it("Alert banner carries role=alert and destructive variant", () => {
    const html = renderToStaticMarkup(<Alert variant="destructive">Failed</Alert>);
    expect(html).toContain('role="alert"');
    expect(html).toContain('data-slot="alert"');
    expect(html).toContain("text-destructive");
  });

  it("InlineError is the line-level counterpart with caller class winning", () => {
    const html = renderToStaticMarkup(
      <InlineError className="mt-1 text-ui-sm text-danger">Bad field</InlineError>
    );
    expect(html).toContain('role="alert"');
    expect(html).toContain('data-slot="inline-error"');
    expect(html).toContain("text-danger");
    expect(html).not.toContain("text-destructive");
  });
});
