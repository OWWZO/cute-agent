/**
 * 有界字符串结果缓存。
 *
 * 渲染期会对同一批文件 URL、相对路径反复归一化（每次渲染、每一行都会重算），
 * 输入重复率很高。这里只缓存“输入字符串 → 输出字符串”，不做跨进程或持久化。
 * 超过上限按插入顺序淘汰最旧一项，避免长会话把内存撑大。
 */
export interface StringMemo {
  get(key: string): string | undefined;
  set(key: string, value: string): void;
  clear(): void;
  size(): number;
}

export function createStringMemo(limit = 500): StringMemo {
  const cache = new Map<string, string>();
  const max = Math.max(1, limit);
  return {
    get(key) {
      return cache.get(key);
    },
    set(key, value) {
      cache.set(key, value);
      if (cache.size > max) {
        const oldest = cache.keys().next();
        if (!oldest.done) {
          cache.delete(oldest.value);
        }
      }
    },
    clear() {
      cache.clear();
    },
    size() {
      return cache.size;
    },
  };
}
