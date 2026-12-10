/**
 * canonical 行流是否作为会话唯一的实时传输。
 *
 * <p>默认开启；设置 {@code VITE_CANONICAL_STREAM_ONLY=0} 可回退到旧的
 * 常驻控制流，用于灰度或紧急回滚。旧 follow 流不在此开关内。</p>
 */
export function isCanonicalStreamOnly(): boolean {
  const raw = import.meta.env?.VITE_CANONICAL_STREAM_ONLY;
  if (raw === "0") {
    return false;
  }
  if (raw === "1") {
    return true;
  }
  // 单测默认保留旧链路夹具；显式 VITE_CANONICAL_STREAM_ONLY=1 才切新传输。
  return import.meta.env?.MODE !== "test";
}

/** follow GET 只在回退模式下保留。 */
export function shouldOpenFollowStream(): boolean {
  return !isCanonicalStreamOnly();
}
