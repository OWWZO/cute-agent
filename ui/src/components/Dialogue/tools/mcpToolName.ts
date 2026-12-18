/** 结果是否短到可以当一句话展示（ZCode `isCompactResult`）。 */
const COMPACT_RESULT_MAX_LENGTH = 160;

export function looksLikeJson(value: string): boolean {
  const trimmed = value.trim();
  if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return false;
  try {
    JSON.parse(trimmed);
    return true;
  } catch {
    return false;
  }
}

export function isCompactMcpResult(value: string): boolean {
  const trimmed = value.trim();
  return (
    trimmed.length > 0 &&
    trimmed.length <= COMPACT_RESULT_MAX_LENGTH &&
    !trimmed.includes("\n") &&
    !looksLikeJson(trimmed)
  );
}

export function formatMcpIdentifier(value: string): string {
  const words = value.trim().replace(/[-_]+/gu, " ").replace(/\s+/gu, " ");
  if (!words) return value;
  return words[0]!.toLocaleUpperCase() + words.slice(1);
}

export function formatMcpServerLabel(value: string): string {
  const namespaceSegments = value
    .split(":")
    .map((segment) => segment.trim())
    .filter(Boolean);
  const displayIdentifier =
    namespaceSegments[0]?.toLocaleLowerCase() === "plugin" &&
    namespaceSegments.length > 1
      ? namespaceSegments.at(-1)!
      : value;
  return formatMcpIdentifier(displayIdentifier);
}

export function formatMcpToolLabel(
  toolName: string,
  serverLabel: string
): string {
  const formattedToolName = formatMcpIdentifier(toolName);
  const repeatedPrefix = `${serverLabel} `;
  return formattedToolName
    .toLocaleLowerCase()
    .startsWith(repeatedPrefix.toLocaleLowerCase())
    ? formatMcpIdentifier(formattedToolName.slice(repeatedPrefix.length))
    : formattedToolName;
}
