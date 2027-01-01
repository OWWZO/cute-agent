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

  it("按压只用 transform 一处缩放，不与全局 transform 叠成双重 scale", () => {
    // global.css 已给 button/[role=button] 写 transform: scale(0.97)；
    // Tailwind scale-* 是独立 scale 属性，两者相乘成 0.9409 且
    // transition-[...transform] 还覆盖不到 scale。Button 必须同写
    // transform（覆盖全局同值、asChild 锚点也有反馈），haspopup
    // 触发器显式关掉，reduced 下不瞬间缩放。
    const html = renderToStaticMarkup(<Button>Save</Button>);
    expect(html).toContain(
      "active:not-aria-[haspopup]:[transform:scale(0.97)]"
    );
    expect(html).toContain("active:aria-[haspopup]:[transform:none]");
    expect(html).toContain("motion-reduce:active:[transform:none]");
    expect(html).not.toContain("active:scale-");
    expect(html).not.toContain("scale-[0.97]");
    expect(html).toContain(
      "transition-[background-color,color,border-color,box-shadow,opacity,transform]"
    );
  });

  it("loading 立即禁用并 aria-busy，快请求不闪 spinner、内容保宽", () => {
    const html = renderToStaticMarkup(<Button loading>Save</Button>);
    expect(html).toContain('data-loading="true"');
    expect(html).toContain('aria-busy="true"');
    expect(html).toContain("disabled");
    // 内容仍在（保宽），300ms 防闪期内 MoonSpinner 不出现
    expect(html).toContain("Save");
    expect(html).not.toContain("加载中");
  });

  it("asChild 锚点同样带单处按压反馈", () => {
    const html = renderToStaticMarkup(
      <Button asChild>
        <a href="/x">Open</a>
      </Button>
    );
    expect(html).toContain("[transform:scale(0.97)]");
    expect(html).not.toContain("active:scale-");
  });
});
