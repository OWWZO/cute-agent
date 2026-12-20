/** Read an --apple-* token at runtime (canvas/chart code cannot use var()).
 *  Fallback is the light-mode token value for non-DOM/test environments. */
export function readAppleToken(name: string, fallback: string): string {
  if (typeof document === "undefined" || typeof getComputedStyle === "undefined")
    return fallback;
  const value = getComputedStyle(document.documentElement)
    .getPropertyValue(name)
    .trim();
  return value || fallback;
}

export const appleChartPalette = () => [
  readAppleToken("--apple-system-blue", "#007aff"),
  readAppleToken("--apple-system-teal", "#5ac8fa"),
  readAppleToken("--apple-system-green", "#34c759"),
  readAppleToken("--apple-system-yellow", "#ffcc00"),
  readAppleToken("--apple-system-purple", "#af52de"),
  readAppleToken("--apple-system-pink", "#ff2d55"),
  readAppleToken("--apple-system-indigo", "#5856d6"),
  readAppleToken("--apple-system-orange", "#ff9500"),
  readAppleToken("--apple-system-mint", "#00c7be"),
  readAppleToken("--apple-system-brown", "#a2845e"),
  readAppleToken("--apple-system-gray", "#8e8e93"),
];
