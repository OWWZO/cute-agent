// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it } from "vitest";
import { FeedBar } from "./Filters";
import { Sidebar } from "./shell";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let root: Root | null = null;
let container: HTMLDivElement | null = null;

async function render(node: ReactNode) {
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => {
    root?.render(
      <MemoryRouter initialEntries={["/hotspot/all"]}>{node}</MemoryRouter>
    );
  });
  return container;
}

afterEach(async () => {
  if (root) await act(async () => root?.unmount());
  container?.remove();
  root = null;
  container = null;
});

describe("Hotspot shell narrow-screen geometry", () => {
  it("FeedBar hides the wordmark text below 480px so it cannot overflow into the scope pill", async () => {
    // PhoneBar grid is minmax(0,1fr) auto minmax(0,1fr); at 390px with a
    // ~116px scope pill each side column is ~137px, less than the 122px
    // wordmark plus its 18px link padding. Icon-only (32px + padding) fits.
    const sideColumn = (390 - 116) / 2;
    expect(sideColumn).toBeLessThan(122 + 18);
    expect(32 + 18).toBeLessThan(sideColumn);

    const el = await render(<FeedBar base="/all" category={null} channel="all" />);
    const header = el.querySelector("[data-phone-bar]");
    expect(header).toBeTruthy();
    expect(header?.querySelector("[data-pill-track]")).toBeTruthy();

    const homeLink = header?.querySelector("a");
    expect(homeLink).toBeTruthy();
    // The link itself must be shrinkable/clipped inside its grid column.
    expect(homeLink?.className).toContain("min-w-0");
    expect(homeLink?.className).toContain("overflow-hidden");
    // Icon stays; only the text is hidden on narrow screens.
    expect(homeLink?.querySelector("svg")).toBeTruthy();
    const wordmarkText = [...(homeLink?.querySelectorAll("span") ?? [])].find((s) =>
      s.className.includes("text-ui-xl")
    );
    expect(wordmarkText).toBeTruthy();
    expect(wordmarkText?.className).toContain("hidden");
    expect(wordmarkText?.className).toContain("min-[480px]:inline");
  });

  it("SideLink keeps a fixed icon slot and lets the label flex/truncate", async () => {
    const el = await render(<Sidebar />);
    const link = [...el.querySelectorAll("a")].find(
      (a) => a.getAttribute("href") === "/hotspot/hot" && a.classList.contains("h-9")
    );
    expect(link).toBeTruthy();
    const [iconSlot, label] = link?.querySelectorAll(":scope > span") ?? [];
    expect(iconSlot?.className).toContain("size-5");
    expect(iconSlot?.className).toContain("flex-none");
    expect(label?.className).toContain("flex-1");
    expect(label?.className).toContain("min-w-0");
    expect(label?.className).toContain("truncate");
  });
});
