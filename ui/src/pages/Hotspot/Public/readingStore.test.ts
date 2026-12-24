import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

function memoryStorage() {
  const data = new Map<string, string>();
  return {
    get length() {
      return data.size;
    },
    clear: () => data.clear(),
    getItem: (key: string) => (data.has(key) ? data.get(key)! : null),
    key: (index: number) => Array.from(data.keys())[index] ?? null,
    removeItem: (key: string) => {
      data.delete(key);
    },
    setItem: (key: string, value: string) => {
      data.set(key, String(value));
    },
  } satisfies Storage;
}

let storage: Storage;

beforeEach(() => {
  vi.resetModules();
  storage = memoryStorage();
  vi.stubGlobal("window", { localStorage: storage });
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetModules();
});

async function loadStore() {
  return import("./readingStore");
}

describe("hotspot reading store", () => {
  it("收藏可增删并写入 localStorage，刷新后还能恢复", async () => {
    const { useHotspotReadingStore } = await loadStore();
    useHotspotReadingStore.getState().toggleFavorite({
      id: "item-1",
      title: "OpenAI 发布 GPT-5.2",
      sourceName: "示例来源",
    });
    expect(useHotspotReadingStore.getState().favorites).toHaveLength(1);
    expect(storage.getItem("hotspot:favorites")).toContain("item-1");

    vi.resetModules();
    const reloaded = await loadStore();
    expect(reloaded.useHotspotReadingStore.getState().favorites[0].title).toBe(
      "OpenAI 发布 GPT-5.2"
    );

    reloaded.useHotspotReadingStore.getState().toggleFavorite({
      id: "item-1",
      title: "OpenAI 发布 GPT-5.2",
    });
    expect(reloaded.useHotspotReadingStore.getState().favorites).toHaveLength(0);
  });

  it("已读记录去重、可清除", async () => {
    const { useHotspotReadingStore } = await loadStore();
    const store = useHotspotReadingStore.getState();
    store.markRead("item-1");
    store.markRead("item-1");
    store.markRead("item-2");
    expect(useHotspotReadingStore.getState().read.map((entry) => entry.id)).toEqual([
      "item-2",
      "item-1",
    ]);
    store.unmarkRead("item-1");
    expect(useHotspotReadingStore.getState().read.map((entry) => entry.id)).toEqual(["item-2"]);
    store.clearRead();
    expect(useHotspotReadingStore.getState().read).toEqual([]);
    expect(storage.getItem("hotspot:read")).toBeNull();
  });

  it("主题和字体持久化，并忽略非法值", async () => {
    const { useHotspotReadingStore } = await loadStore();
    useHotspotReadingStore.getState().setTheme("dark");
    useHotspotReadingStore.getState().setFont("serif");
    expect(storage.getItem("hotspot:theme")).toBe("dark");
    expect(storage.getItem("hotspot:font")).toBe("serif");

    vi.resetModules();
    storage.setItem("hotspot:theme", "amoled");
    storage.setItem("hotspot:font", "comic");
    const reloaded = await loadStore();
    expect(reloaded.useHotspotReadingStore.getState().theme).toBe("system");
    expect(reloaded.useHotspotReadingStore.getState().font).toBe("system");
  });

  it("最近搜索最多 10 条、去重置顶并可清空", async () => {
    const { useHotspotReadingStore } = await loadStore();
    const store = useHotspotReadingStore.getState();
    for (let i = 1; i <= 11; i += 1) {
      store.addRecentSearch(`关键词 ${i}`);
    }
    expect(useHotspotReadingStore.getState().recentSearches).toHaveLength(10);
    expect(useHotspotReadingStore.getState().recentSearches[0]).toBe("关键词 11");

    store.addRecentSearch("关键词 5");
    expect(useHotspotReadingStore.getState().recentSearches[0]).toBe("关键词 5");
    expect(
      useHotspotReadingStore.getState().recentSearches.filter((item) => item === "关键词 5")
    ).toHaveLength(1);

    store.clearRecentSearches();
    expect(useHotspotReadingStore.getState().recentSearches).toEqual([]);
  });

  it("反馈草稿可保存和清除", async () => {
    const { useHotspotReadingStore } = await loadStore();
    useHotspotReadingStore.getState().saveFeedbackDraft({
      content: "加载有点慢",
      email: "reader@example.com",
      pageUrl: "/hotspot/all",
    });
    expect(storage.getItem("hotspot:feedback-draft")).toContain("加载有点慢");
    expect(useHotspotReadingStore.getState().feedbackDraft?.savedAt).toBeTruthy();

    useHotspotReadingStore.getState().clearFeedbackDraft();
    expect(useHotspotReadingStore.getState().feedbackDraft).toBeNull();
    expect(storage.getItem("hotspot:feedback-draft")).toBeNull();
  });

  it("收藏导出结构正确，导入会去重并跳过非法条目", async () => {
    const { useHotspotReadingStore, parseFavoritesImport, serializeFavorites } =
      await loadStore();
    const store = useHotspotReadingStore.getState();
    store.toggleFavorite({ id: "item-1", title: "已有收藏" });

    const exported = store.exportFavorites();
    const parsed = JSON.parse(exported) as {
      version: number;
      exportedAt: string;
      favorites: Array<{ id: string }>;
    };
    expect(parsed.version).toBe(1);
    expect(Date.parse(parsed.exportedAt)).not.toBeNaN();
    expect(parsed.favorites[0].id).toBe("item-1");

    const raw = JSON.stringify({
      version: 1,
      favorites: [
        { id: "item-1", title: "重复收藏", savedAt: "2026-12-23T00:00:00.000Z" },
        { id: "item-2", title: "新收藏", savedAt: "2026-12-23T00:00:00.000Z" },
        { id: "item-3", title: "同文件重复", savedAt: "2026-12-23T00:00:00.000Z" },
        { id: "item-3", title: "同文件重复", savedAt: "2026-12-23T00:00:00.000Z" },
        { title: "缺少 id" },
      ],
    });
    const result = store.importFavorites(raw);
    expect(result).toEqual({ added: 2, skipped: 3 });
    expect(useHotspotReadingStore.getState().favorites.map((entry) => entry.id)).toEqual([
      "item-1",
      "item-2",
      "item-3",
    ]);
    expect(parseFavoritesImport(serializeFavorites([])).favorites).toEqual([]);
  });

  it("损坏的导入文件不会覆盖已有收藏", async () => {
    const { useHotspotReadingStore } = await loadStore();
    useHotspotReadingStore.getState().toggleFavorite({ id: "item-1", title: "保留我" });
    expect(() => useHotspotReadingStore.getState().importFavorites("{not-json")).toThrow(
      "收藏文件不是有效的 JSON"
    );
    expect(() =>
      useHotspotReadingStore.getState().importFavorites(JSON.stringify({ items: [] }))
    ).toThrow("收藏文件缺少 favorites 数组");
    expect(useHotspotReadingStore.getState().favorites.map((entry) => entry.id)).toEqual([
      "item-1",
    ]);
  });

  it("本地存储内容损坏时回退为空状态", async () => {
    storage.setItem("hotspot:favorites", "{broken");
    storage.setItem("hotspot:read", "null");
    const { useHotspotReadingStore } = await loadStore();
    expect(useHotspotReadingStore.getState().favorites).toEqual([]);
    expect(useHotspotReadingStore.getState().read).toEqual([]);
  });
});
