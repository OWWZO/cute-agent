"use client";

import { LUCIDE_ICONS } from "../lucide-icon-set";

/** "MapPin", "map_pin" and "map pin" all mean the lucide icon "map-pin". */
function iconName(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const name = value
    .trim()
    .replace(/([a-z0-9])([A-Z])/g, "$1-$2")
    .replace(/[\s_]+/g, "-")
    .toLowerCase();
  return name in LUCIDE_ICONS ? name : null;
}

/** A lucide icon from the statically bundled common set. Unknown names render nothing. */
export function Glyph({ name, size = 18, className }: { name: unknown; size?: number; className?: string }) {
  const icon = iconName(name);
  if (!icon) return null;
  const Icon = LUCIDE_ICONS[icon];
  return <Icon size={size} strokeWidth={1.8} aria-hidden className={className} />;
}
