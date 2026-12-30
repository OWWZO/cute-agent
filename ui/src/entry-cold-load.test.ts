import { existsSync, readFileSync, statSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

/**
 * 冷加载回归门：入口静态 import 图（main.tsx 出发，只跟静态 import，
 * 不跟动态 import）不得再拖进 lucide-react / radix-ui 两个 barrel 包。
 * dev 下 barrel 会被拆成上千个图标/原语模块逐个请求，骨架屏因此挂
 * 十几秒；图标改内联 SVG、Toaster/ConfirmDialogHost 改 lazy 后，
 * 这两个包只能出现在懒加载 chunk 里。
 */
const SRC = path.resolve(process.cwd(), "src");

function staticSpecifiers(text: string): string[] {
  const specs: string[] = [];
  const re =
    /(?:^|\n)\s*(?:import|export)\s+(?!type\s)(?:[^'";]*?\sfrom\s+)?['"]([^'"]+)['"]/g;
  for (const match of text.matchAll(re)) specs.push(match[1]);
  return specs;
}

function resolveLocal(spec: string, fromFile: string): string | null {
  const base = spec.startsWith("@/")
    ? path.join(SRC, spec.slice(2))
    : path.resolve(path.dirname(fromFile), spec);
  const candidates = [
    base,
    `${base}.tsx`,
    `${base}.ts`,
    `${base}.css`,
    path.join(base, "index.tsx"),
    path.join(base, "index.ts"),
  ];
  for (const candidate of candidates) {
    if (existsSync(candidate) && statSync(candidate).isFile()) return candidate;
  }
  return null;
}

function entryGraph() {
  const files = new Map<string, number>();
  const bare = new Map<string, string[]>();
  const stack = [path.join(SRC, "main.tsx")];
  while (stack.length) {
    const file = stack.pop() as string;
    if (files.has(file)) continue;
    const text = readFileSync(file, "utf8");
    files.set(file, Buffer.byteLength(text));
    if (file.endsWith(".css")) continue;
    for (const spec of staticSpecifiers(text)) {
      if (!spec.startsWith(".") && !spec.startsWith("@/")) {
        const from = bare.get(spec) ?? [];
        from.push(path.relative(SRC, file));
        bare.set(spec, from);
        continue;
      }
      const resolved = resolveLocal(spec, file);
      if (resolved && !files.has(resolved)) stack.push(resolved);
    }
  }
  return { files, bare };
}

const read = (rel: string) => readFileSync(path.join(SRC, rel), "utf8");

describe("冷加载入口图", () => {
  it("入口静态图不含 lucide-react / radix-ui barrel", () => {
    const { bare } = entryGraph();
    expect(bare.get("lucide-react") ?? []).toEqual([]);
    expect(bare.get("radix-ui") ?? []).toEqual([]);
  });

  it("spinner/sonner/dialog 图标内联，不 import lucide-react", () => {
    for (const rel of [
      "components/ui/spinner.tsx",
      "components/ui/sonner.tsx",
      "components/ui/dialog.tsx",
      "components/ui/alert-dialog.tsx",
    ]) {
      expect(read(rel), rel).not.toContain("lucide-react");
    }
  });

  it("Layout 的 Toaster/ConfirmDialogHost 走 lazy，不静态 import", () => {
    const layout = read("layout/index.tsx");
    expect(layout).not.toMatch(
      /import\s*\{[^}]*\}\s*from\s*["']@\/components\/ui\/(sonner|confirm-dialog)["']/
    );
    expect(layout).toContain('import("@/components/ui/sonner")');
    expect(layout).toContain('import("@/components/ui/confirm-dialog")');
  });

  it("App 并行预载 Home 与 restoreAuthSession（不串行等登录态）", () => {
    const app = read("App.tsx");
    expect(app).toContain("preloadHome");
    expect(app).toContain("restoreAuthSession");
    // 预载与恢复登录态必须在同一 effect 里并行触发，
    // 不能等 status 离开 initializing 后靠路由渲染才开始下 Home chunk。
    const effect = app.slice(app.indexOf("useEffect(() =>"));
    expect(effect.indexOf("preloadHome")).toBeGreaterThanOrEqual(0);
    expect(effect.indexOf("preloadHome")).toBeLessThan(
      effect.indexOf("restoreAuthSession")
    );
  });

  it("cuteui idle 预热延后，不抢首屏（timeout/延迟 >= 8s）", () => {
    const main = read("main.tsx");
    const delay = Number(
      main.match(/CUTEUI_PREWARM_DELAY_MS\s*=\s*(\d+)/)?.[1] ?? 0
    );
    expect(delay).toBeGreaterThanOrEqual(8000);
    // 硬延后之后才允许 idle 预热，不能入口一执行就排 idle 回调。
    expect(main.indexOf("CUTEUI_PREWARM_DELAY_MS")).toBeLessThan(
      main.indexOf("requestIdleCallback(prewarmCuteUi")
    );
  });
});
