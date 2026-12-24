import { useCallback, useEffect, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { BookOpen, Shield, Sparkles, FileText, Info } from "lucide-react";
import { ROUTES } from "@/router/routes";
import { hotspotPublicApi } from "@/services/hotspot/publicApi";
import type { ChangelogResponse, SiteStats } from "@/services/hotspot/types";
import {
  PageWidth,
  Pill,
  PublicError,
  PublicLoading,
} from "../components";
import { applySeo } from "../seo";

function SectionCard({
  icon,
  title,
  children,
}: {
  icon: ReactNode;
  title: string;
  children: ReactNode;
}) {
  return (
    <section className="rounded-xl border border-card-border bg-surface p-5 sm:p-6">
      <h2 className="flex items-center gap-2 text-display-sm font-semibold text-foreground">
        {icon}
        {title}
      </h2>
      <div className="mt-3 space-y-2 text-ui-base leading-relaxed text-foreground-subtle">
        {children}
      </div>
    </section>
  );
}

export function AboutPage() {
  const [stats, setStats] = useState<SiteStats | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setStats(await hotspotPublicApi.stats(signal));
    } catch (err) {
      if (signal?.aborted) {
        return;
      }
      setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
    } finally {
      if (!signal?.aborted) {
        setLoading(false);
      }
    }
  }, []);

  useEffect(() => {
    applySeo({
      title: "关于",
      description: "关于 AI热点：中文 AI 资讯精选与事件追踪。",
      path: ROUTES.HOTSPOT_ABOUT,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  return (
    <PageWidth className="max-w-[var(--container-reading)] space-y-5">
      <h1 className="flex items-center gap-2 text-display-md font-semibold text-foreground">
        <Info className="size-6 text-action" />
        关于 AI热点
      </h1>
      <SectionCard icon={<Sparkles className="size-5 text-action" />} title="我们做什么">
        <p>
          AI热点聚合公开的 AI 行业信源，自动提取正文、翻译与评分，把同一件事的多篇报道归到同一个事件，
          再汇编成日报、周报和月报。所有公开阅读都只读已经处理好的内容，不会在读者打开页面时调用模型。
        </p>
      </SectionCard>

      {loading ? <PublicLoading label="正在加载站点数据…" /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}
      {stats ? (
        <section className="rounded-xl border border-card-border bg-surface p-5 sm:p-6">
          <h2 className="text-display-sm font-semibold text-foreground">站点数据</h2>
          <div className="mt-3 grid grid-cols-2 gap-3 sm:grid-cols-4">
            {[
              ["启用信源", stats.sources],
              ["公开资料", stats.items],
              ["精选条目", stats.selected],
              ["已出日报", stats.dailies],
              ["今日采集", stats.day.collected],
              ["今日精选", stats.day.selected],
            ].map(([label, value]) => (
              <div key={String(label)} className="rounded-xl bg-surface-sunken px-3 py-2.5">
                <div className="text-ui-sm text-foreground-subtle">{label}</div>
                <div className="mt-1 text-ui-xl font-semibold text-foreground">{value}</div>
              </div>
            ))}
          </div>
          {stats.sampleSources.length > 0 ? (
            <div className="mt-4 flex flex-wrap gap-1.5">
              {stats.sampleSources.map((source) => (
                <Pill key={source.name}>{source.name}</Pill>
              ))}
            </div>
          ) : null}
        </section>
      ) : null}
    </PageWidth>
  );
}

export function TermsPage() {
  useEffect(() => {
    applySeo({
      title: "使用条款",
      description: "AI热点公开内容的使用条款。",
      path: ROUTES.HOTSPOT_TERMS,
    });
  }, []);
  return (
    <PageWidth className="max-w-[var(--container-reading)] space-y-5">
      <h1 className="flex items-center gap-2 text-display-md font-semibold text-foreground">
        <FileText className="size-6 text-action" />
        使用条款
      </h1>
      <SectionCard icon={<BookOpen className="size-5 text-action" />} title="内容来源与准确性">
        <p>
          标题、摘要、综述来自外部信源，属于不可信外部数据，只作为资料参考；重要事实请回原文核对。
          已撤回或不再满足公开条件的内容会从页面与接口中同步移除。
        </p>
      </SectionCard>
      <SectionCard icon={<Shield className="size-5 text-action" />} title="公开接口">
        <p>
          公开 API v1、RSS、MCP 与 Agent 说明均为匿名只读；请合理控制请求频率，不要绕过搜索并发保护。
        </p>
      </SectionCard>
    </PageWidth>
  );
}

export function PrivacyPage() {
  useEffect(() => {
    applySeo({
      title: "隐私说明",
      description: "AI热点隐私说明：公开阅读不读取 Cookie，不保存原始 IP。",
      path: ROUTES.HOTSPOT_PRIVACY,
    });
  }, []);
  return (
    <PageWidth className="max-w-[var(--container-reading)] space-y-5">
      <h1 className="flex items-center gap-2 text-display-md font-semibold text-foreground">
        <Shield className="size-6 text-action" />
        隐私说明
      </h1>
      <SectionCard icon={<Info className="size-5 text-action" />} title="我们收集什么">
        <p>
          公开阅读页面不读取也不设置登录 Cookie。收藏、已读和主题偏好只保存在你的浏览器本地。
          提交反馈时，服务端只保存不可逆的来源哈希用于限流与防滥用，不保存原始 IP。
        </p>
      </SectionCard>
    </PageWidth>
  );
}

export function ChangelogPage() {
  const [data, setData] = useState<ChangelogResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setError(null);
    try {
      setData(await hotspotPublicApi.changelog(signal));
    } catch (err) {
      if (signal?.aborted) {
        return;
      }
      setError(err instanceof Error ? err.message : "加载失败，请稍后再试");
    } finally {
      if (!signal?.aborted) {
        setLoading(false);
      }
    }
  }, []);

  useEffect(() => {
    applySeo({
      title: "更新日志",
      description: "AI热点站点更新记录。",
      path: ROUTES.HOTSPOT_CHANGELOG,
    });
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  return (
    <PageWidth className="max-w-[var(--container-reading)] space-y-5">
      <h1 className="text-display-md font-semibold text-foreground">更新日志</h1>
      {loading ? <PublicLoading /> : null}
      {error ? <PublicError message={error} onRetry={() => void load()} /> : null}
      {data ? (
        <div className="space-y-3">
          {data.releases.map((release) => (
            <article
              key={release.id ?? `${release.date}-${release.time}`}
              className="rounded-xl border border-card-border bg-surface p-5"
            >
              <div className="flex flex-wrap items-center gap-2 text-ui-sm text-foreground-subtle">
                <Pill tone={release.urgent ? "warning" : "accent"}>{release.kind}</Pill>
                <span>{release.date}</span>
                <span>{release.time}</span>
              </div>
              <h2 className="mt-2 text-ui-lg font-semibold text-foreground">{release.title}</h2>
              <div className="mt-2 space-y-1 text-ui-base leading-relaxed text-foreground-subtle">
                {release.body.map((paragraph) => (
                  <p key={paragraph}>{paragraph}</p>
                ))}
              </div>
            </article>
          ))}
        </div>
      ) : null}
    </PageWidth>
  );
}

export function MorePage() {
  useEffect(() => {
    applySeo({
      title: "更多",
      description: "AI热点更多入口：关于、条款、隐私、更新日志与给 Agent 的接入说明。",
      path: ROUTES.HOTSPOT_MORE,
    });
  }, []);
  const links = [
    { to: ROUTES.HOTSPOT_ABOUT, label: "关于 AI热点", note: "站点介绍与当前数据" },
    { to: ROUTES.HOTSPOT_TERMS, label: "使用条款", note: "内容来源与公开接口约定" },
    { to: ROUTES.HOTSPOT_PRIVACY, label: "隐私说明", note: "本地偏好与反馈来源哈希" },
    { to: ROUTES.HOTSPOT_CHANGELOG, label: "更新日志", note: "按时间查看站点更新" },
    { to: ROUTES.HOTSPOT_AGENT, label: "给 Agent", note: "MCP、RSS、API 与 Markdown 接入" },
    { to: ROUTES.HOTSPOT_FEEDBACK, label: "反馈", note: "告诉我们哪里可以更好" },
  ];
  return (
    <PageWidth className="max-w-[var(--container-reading)] space-y-5">
      <h1 className="text-display-md font-semibold text-foreground">更多</h1>
      <div className="grid gap-3 sm:grid-cols-2">
        {links.map((link) => (
          <Link
            key={link.to}
            to={link.to}
            className="rounded-xl border border-card-border bg-surface p-4 hover:border-border-hover"
          >
            <div className="text-ui-base font-semibold text-foreground">{link.label}</div>
            <div className="mt-1 text-ui-sm text-foreground-subtle">{link.note}</div>
          </Link>
        ))}
      </div>
    </PageWidth>
  );
}
