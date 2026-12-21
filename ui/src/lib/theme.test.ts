import { beforeEach, describe, expect, it, vi } from "vitest";

const STORAGE_KEY = "cute:theme";

/**
 * node 环境无 jsdom：用假 window/document 顶上。模块级 preference 在
 * import 时读存储，每个用例 resetModules 后重新 import，模拟刷新。
 */
function createStorage(initial: Record<string, string> = {}) {
  const map = new Map<string, string>(Object.entries(initial));
  return {
    map,
    getItem: (key: string) => (map.has(key) ? (map.get(key) as string) : null),
    setItem: (key: string, value: string) => {
      map.set(key, value);
    },
    removeItem: (key: string) => {
      map.delete(key);
    },
  };
}

async function loadTheme(
  storage: ReturnType<typeof createStorage>,
  systemDark = false
) {
  vi.resetModules();
  const classes = new Set<string>();
  const root = {
    classList: {
      toggle: (name: string, force?: boolean) => {
        if (force) classes.add(name);
        else classes.delete(name);
      },
      contains: (name: string) => classes.has(name),
    },
    dataset: {} as Record<string, string>,
    style: {} as Record<string, string>,
  };
  vi.stubGlobal("window", {
    localStorage: storage,
    matchMedia: () => ({
      matches: systemDark,
      addEventListener: () => undefined,
    }),
  });
  vi.stubGlobal("document", { documentElement: root });
  const mod = await import("./theme");
  return { mod, root };
}

describe("theme", () => {
  beforeEach(() => {
    vi.unstubAllGlobals();
  });

  it("三态都显式落盘，含跟随系统", async () => {
    const storage = createStorage();
    const { mod } = await loadTheme(storage);
    mod.setThemePreference("dark");
    expect(storage.map.get(STORAGE_KEY)).toBe("dark");
    mod.setThemePreference("system");
    expect(storage.map.get(STORAGE_KEY)).toBe("system");
    mod.setThemePreference("light");
    expect(storage.map.get(STORAGE_KEY)).toBe("light");
  });

  it("刷新后保持上次选择（重新 import 读存储）", async () => {
    const storage = createStorage({ [STORAGE_KEY]: "dark" });
    const { mod, root } = await loadTheme(storage);
    mod.initTheme();
    expect(root.classList.contains("dark")).toBe(true);
    expect(root.dataset.theme).toBe("dark");
  });

  it("跟随系统时按系统明暗解析", async () => {
    const storage = createStorage({ [STORAGE_KEY]: "system" });
    const dark = await loadTheme(storage, true);
    dark.mod.initTheme();
    expect(dark.root.classList.contains("dark")).toBe(true);
    const light = await loadTheme(storage, false);
    light.mod.initTheme();
    expect(light.root.classList.contains("dark")).toBe(false);
  });

  it("直达切换一次必翻转实际明暗（系统亮色时一击到暗色）", async () => {
    const storage = createStorage({ [STORAGE_KEY]: "system" });
    const { mod, root } = await loadTheme(storage, false);
    mod.initTheme();
    expect(root.classList.contains("dark")).toBe(false);
    mod.toggleThemePreference();
    expect(root.classList.contains("dark")).toBe(true);
    expect(storage.map.get(STORAGE_KEY)).toBe("dark");
    mod.toggleThemePreference();
    expect(root.classList.contains("dark")).toBe(false);
    expect(storage.map.get(STORAGE_KEY)).toBe("light");
  });
});
