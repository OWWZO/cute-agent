import { useEffect, useState } from "react";

import { cn } from "@/lib/utils";
import { resolveServiceBaseUrl } from "@/utils/origin";

type IconSource = "provider" | "backend" | "fallback";

function backendFaviconUrl(domain: string): string {
  const base = resolveServiceBaseUrl(SERVICE_BASE_URL);
  return `${base}/api/agent/favicon?domain=${encodeURIComponent(domain)}`;
}

export function SearchSiteIcon({
  domain,
  faviconUrl,
  className,
}: {
  domain?: string;
  faviconUrl?: string;
  className?: string;
}) {
  const safeDomain = domain?.trim() ?? "";
  const [source, setSource] = useState<IconSource>(() => {
    if (faviconUrl) return "provider";
    return safeDomain ? "backend" : "fallback";
  });

  useEffect(() => {
    if (faviconUrl) {
      setSource("provider");
    } else {
      setSource(safeDomain ? "backend" : "fallback");
    }
  }, [faviconUrl, safeDomain]);

  const src =
    source === "provider"
      ? faviconUrl
      : source === "backend" && safeDomain
        ? backendFaviconUrl(safeDomain)
        : undefined;
  if (!src) {
    return (
      <span
        className={cn(
          "flex size-4 shrink-0 items-center justify-center rounded-full bg-foreground/10 text-ui-xs font-normal leading-none text-foreground-subtle",
          className
        )}
        aria-hidden="true"
      >
        {safeDomain ? safeDomain.charAt(0).toUpperCase() : ""}
      </span>
    );
  }
  return (
    <img
      src={src}
      alt=""
      width={16}
      height={16}
      className={cn("size-4 shrink-0 rounded-sm", className)}
      loading="lazy"
      referrerPolicy="no-referrer"
      onError={() =>
        setSource((current) => {
          if (current === "provider" && safeDomain) return "backend";
          return "fallback";
        })
      }
    />
  );
}

export default SearchSiteIcon;
