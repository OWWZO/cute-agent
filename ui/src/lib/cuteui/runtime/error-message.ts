/** 把 Error、QuickJS 错误对象和普通对象统一成可读文案，避免界面出现 [object Object]。 */
export function formatRuntimeError(error: unknown): string {
  if (error instanceof Error) {
    return error.message || error.name;
  }
  if (error && typeof error === 'object') {
    const info = error as { name?: unknown; message?: unknown };
    const name = typeof info.name === 'string' ? info.name : '';
    const message = typeof info.message === 'string' ? info.message : '';
    if (name && message) return `${name}: ${message}`;
    if (message) return message;
    if (name) return name;
    try {
      const json = JSON.stringify(error);
      if (json && json !== '{}') return json;
    } catch {
      // 循环引用等无法序列化时继续走 String(error) 兜底。
    }
  }
  return String(error);
}
