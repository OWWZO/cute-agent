export interface SeoInput {
  title: string;
  description?: string | null;
  path?: string;
  type?: "website" | "article";
  image?: string | null;
  jsonLd?: Record<string, unknown> | null;
  noindex?: boolean;
}

const SITE_NAME = "AI热点";

function upsertMeta(selector: string, attributes: Record<string, string>) {
  let element = document.head.querySelector<HTMLMetaElement>(selector);
  if (!element) {
    element = document.createElement("meta");
    document.head.appendChild(element);
  }
  for (const [key, value] of Object.entries(attributes)) {
    element.setAttribute(key, value);
  }
}

function upsertLink(rel: string, href: string) {
  let element = document.head.querySelector<HTMLLinkElement>(`link[rel="${rel}"]`);
  if (!element) {
    element = document.createElement("link");
    element.setAttribute("rel", rel);
    document.head.appendChild(element);
  }
  element.setAttribute("href", href);
}

export function applySeo(input: SeoInput) {
  if (typeof document === "undefined") {
    return;
  }
  const title = input.title.includes(SITE_NAME) ? input.title : `${input.title} · ${SITE_NAME}`;
  const description = input.description?.trim() || "AI热点：中文 AI 资讯精选、热点事件、日报周报月报与主题追踪。";
  const canonical = new URL(input.path || "/hotspot", window.location.origin).toString();
  document.title = title;
  upsertMeta('meta[name="description"]', { name: "description", content: description });
  upsertLink("canonical", canonical);
  upsertMeta('meta[property="og:title"]', { property: "og:title", content: title });
  upsertMeta('meta[property="og:description"]', {
    property: "og:description",
    content: description,
  });
  upsertMeta('meta[property="og:url"]', { property: "og:url", content: canonical });
  upsertMeta('meta[property="og:type"]', {
    property: "og:type",
    content: input.type ?? "website",
  });
  upsertMeta('meta[property="og:site_name"]', { property: "og:site_name", content: SITE_NAME });
  upsertMeta('meta[name="twitter:card"]', {
    name: "twitter:card",
    content: input.image ? "summary_large_image" : "summary",
  });
  if (input.image) {
    upsertMeta('meta[property="og:image"]', { property: "og:image", content: input.image });
    upsertMeta('meta[name="twitter:image"]', { name: "twitter:image", content: input.image });
  }
  if (input.noindex !== undefined) {
    upsertMeta('meta[name="robots"]', {
      name: "robots",
      content: input.noindex ? "noindex, nofollow" : "index, follow",
    });
  }
  const previous = document.head.querySelector('script[data-hotspot-jsonld="true"]');
  previous?.remove();
  if (input.jsonLd) {
    const script = document.createElement("script");
    script.type = "application/ld+json";
    script.dataset.hotspotJsonld = "true";
    script.textContent = JSON.stringify(input.jsonLd);
    document.head.appendChild(script);
  }
}
