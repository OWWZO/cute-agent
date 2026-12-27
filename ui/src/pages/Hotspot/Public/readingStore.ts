import { create } from "zustand";
import { applyTheme, type ThemePreference } from "@/lib/theme";

export type HotspotTheme = "light" | "dark" | "system";
export type HotspotFont = "system" | "sans" | "serif";

export interface FavoriteEntry {
  id: string;
  title: string;
  savedAt: string;
  sourceName?: string | null;
}

export interface ReadEntry {
  id: string;
  readAt: string;
}

export interface FeedbackDraft {
  content: string;
  email: string;
  pageUrl: string;
  savedAt?: string;
}

export interface ImportFavoritesResult {
  added: number;
  skipped: number;
}

export const HOTSPOT_STORAGE_KEYS = {
  favorites: "hotspot:favorites",
  read: "hotspot:read",
  theme: "hotspot:theme",
  font: "hotspot:font",
  recentSearches: "hotspot:recent-searches",
  feedbackDraft: "hotspot:feedback-draft",
} as const;

const MAX_RECENT_SEARCHES = 10;
const THEMES: HotspotTheme[] = ["light", "dark", "system"];
const FONTS: HotspotFont[] = ["system", "sans", "serif"];

function storage(): Storage | null {
  try {
    return typeof window !== "undefined" ? window.localStorage : null;
  } catch {
    return null;
  }
}

function readJson(key: string): unknown {
  const store = storage();
  if (!store) {
    return null;
  }
  try {
    const raw = store.getItem(key);
    return raw === null ? null : JSON.parse(raw);
  } catch {
    return null;
  }
}

function writeJson(key: string, value: unknown): void {
  const store = storage();
  if (!store) {
    return;
  }
  try {
    if (value === null || value === undefined) {
      store.removeItem(key);
    } else {
      store.setItem(key, JSON.stringify(value));
    }
  } catch {
    // 本地存储不可用或已满时不阻塞阅读
  }
}

function readString(key: string): string | null {
  const store = storage();
  if (!store) {
    return null;
  }
  try {
    return store.getItem(key);
  } catch {
    return null;
  }
}

function writeString(key: string, value: string | null): void {
  const store = storage();
  if (!store) {
    return;
  }
  try {
    if (value === null) {
      store.removeItem(key);
    } else {
      store.setItem(key, value);
    }
  } catch {
    // 忽略存储失败
  }
}

function isValidFavorite(value: unknown): value is FavoriteEntry {
  if (!value || typeof value !== "object") {
    return false;
  }
  const entry = value as Record<string, unknown>;
  return (
    typeof entry.id === "string" &&
    entry.id.trim().length > 0 &&
    typeof entry.title === "string" &&
    typeof entry.savedAt === "string" &&
    !Number.isNaN(Date.parse(entry.savedAt))
  );
}

function isValidRead(value: unknown): value is ReadEntry {
  if (!value || typeof value !== "object") {
    return false;
  }
  const entry = value as Record<string, unknown>;
  return (
    typeof entry.id === "string" &&
    entry.id.trim().length > 0 &&
    typeof entry.readAt === "string" &&
    !Number.isNaN(Date.parse(entry.readAt))
  );
}

function initialFavorites(): FavoriteEntry[] {
  const raw = readJson(HOTSPOT_STORAGE_KEYS.favorites);
  if (!Array.isArray(raw)) {
    return [];
  }
  const seen = new Set<string>();
  const result: FavoriteEntry[] = [];
  for (const item of raw) {
    if (isValidFavorite(item) && !seen.has(item.id)) {
      seen.add(item.id);
      result.push(item);
    }
  }
  return result;
}

function initialRead(): ReadEntry[] {
  const raw = readJson(HOTSPOT_STORAGE_KEYS.read);
  if (!Array.isArray(raw)) {
    return [];
  }
  const seen = new Set<string>();
  const result: ReadEntry[] = [];
  for (const item of raw) {
    if (isValidRead(item) && !seen.has(item.id)) {
      seen.add(item.id);
      result.push(item);
    }
  }
  return result;
}

function initialTheme(): HotspotTheme {
  const globalTheme = readString("cute:theme");
  if (THEMES.includes(globalTheme as HotspotTheme)) return globalTheme as HotspotTheme;
  return "system";
}

function initialFont(): HotspotFont {
  const raw = readString(HOTSPOT_STORAGE_KEYS.font);
  return FONTS.includes(raw as HotspotFont) ? (raw as HotspotFont) : "system";
}

function initialRecentSearches(): string[] {
  const raw = readJson(HOTSPOT_STORAGE_KEYS.recentSearches);
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .filter((item): item is string => typeof item === "string" && item.trim().length > 0)
    .map((item) => item.trim())
    .slice(0, MAX_RECENT_SEARCHES);
}

function initialFeedbackDraft(): FeedbackDraft | null {
  const raw = readJson(HOTSPOT_STORAGE_KEYS.feedbackDraft);
  if (!raw || typeof raw !== "object") {
    return null;
  }
  const draft = raw as Record<string, unknown>;
  return {
    content: typeof draft.content === "string" ? draft.content : "",
    email: typeof draft.email === "string" ? draft.email : "",
    pageUrl: typeof draft.pageUrl === "string" ? draft.pageUrl : "",
    savedAt: typeof draft.savedAt === "string" ? draft.savedAt : undefined,
  };
}

export function serializeFavorites(favorites: FavoriteEntry[], now = new Date()): string {
  return JSON.stringify(
    { version: 1, exportedAt: now.toISOString(), favorites },
    null,
    2
  );
}

export function parseFavoritesImport(raw: string): {
  favorites: FavoriteEntry[];
  skipped: number;
} {
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new Error("收藏文件不是有效的 JSON");
  }
  const list = Array.isArray(parsed)
    ? parsed
    : parsed && typeof parsed === "object" && Array.isArray((parsed as { favorites?: unknown }).favorites)
      ? ((parsed as { favorites: unknown[] }).favorites)
      : null;
  if (!list) {
    throw new Error("收藏文件缺少 favorites 数组");
  }
  const seen = new Set<string>();
  const favorites: FavoriteEntry[] = [];
  let skipped = 0;
  for (const item of list) {
    if (!isValidFavorite(item) || seen.has(item.id)) {
      skipped += 1;
      continue;
    }
    seen.add(item.id);
    favorites.push({
      id: item.id,
      title: item.title,
      savedAt: item.savedAt,
      sourceName: typeof item.sourceName === "string" ? item.sourceName : null,
    });
  }
  return { favorites, skipped };
}

interface ReadingState {
  favorites: FavoriteEntry[];
  read: ReadEntry[];
  theme: HotspotTheme;
  font: HotspotFont;
  recentSearches: string[];
  feedbackDraft: FeedbackDraft | null;
  toggleFavorite: (entry: { id: string; title: string; sourceName?: string | null }) => void;
  removeFavorite: (id: string) => void;
  markRead: (id: string) => void;
  unmarkRead: (id: string) => void;
  clearRead: () => void;
  setTheme: (theme: HotspotTheme) => void;
  setFont: (font: HotspotFont) => void;
  addRecentSearch: (query: string) => void;
  clearRecentSearches: () => void;
  saveFeedbackDraft: (draft: Omit<FeedbackDraft, "savedAt">) => void;
  clearFeedbackDraft: () => void;
  exportFavorites: () => string;
  importFavorites: (raw: string) => ImportFavoritesResult;
}

export const useHotspotReadingStore = create<ReadingState>((set, get) => ({
  favorites: initialFavorites(),
  read: initialRead(),
  theme: initialTheme(),
  font: initialFont(),
  recentSearches: initialRecentSearches(),
  feedbackDraft: initialFeedbackDraft(),

  toggleFavorite: (entry) => {
    const { favorites } = get();
    const exists = favorites.some((item) => item.id === entry.id);
    const next = exists
      ? favorites.filter((item) => item.id !== entry.id)
      : [
          {
            id: entry.id,
            title: entry.title,
            sourceName: entry.sourceName ?? null,
            savedAt: new Date().toISOString(),
          },
          ...favorites,
        ];
    writeJson(HOTSPOT_STORAGE_KEYS.favorites, next);
    set({ favorites: next });
  },

  removeFavorite: (id) => {
    const next = get().favorites.filter((item) => item.id !== id);
    writeJson(HOTSPOT_STORAGE_KEYS.favorites, next);
    set({ favorites: next });
  },

  markRead: (id) => {
    if (!id || get().read.some((item) => item.id === id)) {
      return;
    }
    const next = [{ id, readAt: new Date().toISOString() }, ...get().read];
    writeJson(HOTSPOT_STORAGE_KEYS.read, next);
    set({ read: next });
  },

  unmarkRead: (id) => {
    const next = get().read.filter((item) => item.id !== id);
    writeJson(HOTSPOT_STORAGE_KEYS.read, next);
    set({ read: next });
  },

  clearRead: () => {
    writeJson(HOTSPOT_STORAGE_KEYS.read, null);
    set({ read: [] });
  },

  setTheme: (theme) => {
    writeString("cute:theme", theme);
    writeString(HOTSPOT_STORAGE_KEYS.theme, theme);
    applyTheme(theme as ThemePreference, true);
    if (typeof window !== "undefined" && typeof window.dispatchEvent === "function") {
      window.dispatchEvent(new CustomEvent("cute:theme-change", { detail: theme }));
    }
    set({ theme });
  },

  setFont: (font) => {
    writeString(HOTSPOT_STORAGE_KEYS.font, font);
    set({ font });
  },

  addRecentSearch: (query) => {
    const trimmed = query.trim();
    if (!trimmed) {
      return;
    }
    const next = [
      trimmed,
      ...get().recentSearches.filter((item) => item.toLowerCase() !== trimmed.toLowerCase()),
    ].slice(0, MAX_RECENT_SEARCHES);
    writeJson(HOTSPOT_STORAGE_KEYS.recentSearches, next);
    set({ recentSearches: next });
  },

  clearRecentSearches: () => {
    writeJson(HOTSPOT_STORAGE_KEYS.recentSearches, null);
    set({ recentSearches: [] });
  },

  saveFeedbackDraft: (draft) => {
    const next: FeedbackDraft = { ...draft, savedAt: new Date().toISOString() };
    writeJson(HOTSPOT_STORAGE_KEYS.feedbackDraft, next);
    set({ feedbackDraft: next });
  },

  clearFeedbackDraft: () => {
    writeJson(HOTSPOT_STORAGE_KEYS.feedbackDraft, null);
    set({ feedbackDraft: null });
  },

  exportFavorites: () => serializeFavorites(get().favorites),

  importFavorites: (raw) => {
    const parsed = parseFavoritesImport(raw);
    const existing = get().favorites;
    const existingIds = new Set(existing.map((item) => item.id));
    const fresh = parsed.favorites.filter((item) => !existingIds.has(item.id));
    const next = [...existing, ...fresh];
    writeJson(HOTSPOT_STORAGE_KEYS.favorites, next);
    set({ favorites: next });
    return {
      added: fresh.length,
      skipped: parsed.skipped + (parsed.favorites.length - fresh.length),
    };
  },
}));

if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
  window.addEventListener("cute:theme-change", ((event: CustomEvent<HotspotTheme>) => {
    const next = event.detail;
    if (next && THEMES.includes(next) && useHotspotReadingStore.getState().theme !== next) {
      useHotspotReadingStore.setState({ theme: next });
    }
  }) as EventListener);
}

export function isHotspotRead(id: string): boolean {
  return useHotspotReadingStore.getState().read.some((item) => item.id === id);
}
