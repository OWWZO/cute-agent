import { useCallback, useEffect, useState } from "react";

import request from "@/utils/request";

/**
 * 长期记忆页（spec 034 第 4 批 T048 最小版）：浏览/编辑 MEMORY.md 与
 * memory/**、搜索、遗忘两步确认。接口 /api/agent/memory，owner 由
 * 登录态注入。视觉沿用现有页面中性样式，不做大改。
 */

type MemoryFile = { path: string; exists: boolean; chars: number; tier: string };
type SearchHit = Record<string, unknown>;

async function api<T>(path: string, init?: RequestInit): Promise<T> {
  // 走现有 api client：统一注入登录 token、解包 {code, info, data}。
  return request({
    url: path,
    method: init?.method ?? "GET",
    data: init?.body ? JSON.parse(String(init.body)) : undefined,
  }) as Promise<T>;
}

/** 加载是否不完整：显式 truncated 或行段未覆盖全文都算截断，禁止保存回写。 */
export function isTruncatedMemoryLoad(data: {
  truncated?: boolean;
  to?: number;
  total_lines?: number;
}): boolean {
  return (
    data.truncated === true ||
    (typeof data.to === "number" &&
      typeof data.total_lines === "number" &&
      data.to < data.total_lines)
  );
}

export default function MemoryPage() {
  const [files, setFiles] = useState<MemoryFile[]>([]);
  const [path, setPath] = useState("MEMORY.md");
  const [content, setContent] = useState("");
  const [query, setQuery] = useState("");
  const [refined, setRefined] = useState<SearchHit[]>([]);
  const [raw, setRaw] = useState<SearchHit[]>([]);
  const [forgetQuery, setForgetQuery] = useState("");
  const [plan, setPlan] = useState<Record<string, unknown> | null>(null);
  const [message, setMessage] = useState("");
  const [loadedTruncated, setLoadedTruncated] = useState(false);

  const loadFiles = useCallback(async () => {
    const data = await api<{ files: MemoryFile[] }>("/api/agent/memory/files");
    setFiles(data.files ?? []);
  }, []);

  const loadFile = useCallback(async (p: string) => {
    setPath(p);
    // 不传 lines：后端全量返回。truncated/to 校验是第二道闸，
    // 加载不完整时禁止保存，防止截断内容回写丢尾。
    const data = await api<{
      content: string;
      truncated?: boolean;
      to?: number;
      total_lines?: number;
    }>(`/api/agent/memory/file?path=${encodeURIComponent(p)}`);
    const truncated = isTruncatedMemoryLoad(data);
    setLoadedTruncated(truncated);
    setContent(data.content ?? "");
    if (truncated) {
      setMessage("文件加载不完整（已截断），为防丢尾已禁止保存，请刷新重试");
    }
  }, []);

  useEffect(() => {
    loadFiles().then(() => loadFile("MEMORY.md")).catch((e) => setMessage(String(e)));
  }, [loadFiles, loadFile]);

  const save = async () => {
    if (loadedTruncated) {
      setMessage("文件加载不完整（已截断），为防丢尾已禁止保存，请刷新重试");
      return;
    }
    await api("/api/agent/memory/file", {
      method: "POST",
      body: JSON.stringify({ path, content }),
    });
    setMessage(`已保存并投影 ${path}`);
    await loadFiles();
  };

  const search = async () => {
    const data = await api<{ refined: SearchHit[]; raw: SearchHit[] }>(
      "/api/agent/memory/search",
      { method: "POST", body: JSON.stringify({ queries: [query] }) },
    );
    setRefined(data.refined ?? []);
    setRaw(data.raw ?? []);
  };

  const forgetPlan = async () => {
    const data = await api<Record<string, unknown>>("/api/agent/memory/forget/plan", {
      method: "POST",
      body: JSON.stringify({ query: forgetQuery }),
    });
    setPlan(data);
  };

  const forgetConfirm = async () => {
    if (!plan?.plan_id) return;
    const data = await api<Record<string, unknown>>(
      "/api/agent/memory/forget/confirm",
      { method: "POST", body: JSON.stringify({ plan_id: plan.plan_id }) },
    );
    setMessage(`遗忘完成：${JSON.stringify(data)}`);
    setPlan(null);
    await loadFiles();
    await loadFile(path);
  };

  const renderHit = (hit: SearchHit, i: number) => (
    <li key={i} style={{ marginBottom: 6 }}>
      <code>{String(hit.path ?? hit.session_id ?? "")}</code>{" "}
      {String(hit.text ?? hit.snippet ?? "")}
    </li>
  );

  return (
    <div style={{ padding: 24, maxWidth: 960, margin: "0 auto" }}>
      <h1>长期记忆</h1>
      <p>MEMORY.md 为核心层（40000 字符上限），细节在 memory/topics、people、groups。</p>
      {message && <p role="status">{message}</p>}

      <section>
        <h2>记忆文件</h2>
        <ul>
          {files.map((f) => (
            <li key={f.path}>
              <button type="button" onClick={() => loadFile(f.path)}>
                {f.path}
              </button>{" "}
              {f.exists ? `${f.chars} 字符` : "（不存在）"} · {f.tier}
            </li>
          ))}
        </ul>
        <textarea
          aria-label="记忆文件内容"
          value={content}
          onChange={(e) => setContent(e.target.value)}
          rows={18}
          style={{ width: "100%", fontFamily: "monospace" }}
        />
        <button type="button" onClick={save}>
          保存 {path}（自动投影索引）
        </button>
      </section>

      <section>
        <h2>搜索</h2>
        <input
          aria-label="搜索关键词"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="关键词"
        />
        <button type="button" onClick={search}>
          搜索
        </button>
        <h3>提炼结论</h3>
        <ul>{refined.map(renderHit)}</ul>
        <h3>对话原文（用户输入与最终回复）</h3>
        <ul>{raw.map(renderHit)}</ul>
      </section>

      <section>
        <h2>遗忘</h2>
        <input
          aria-label="要遗忘的内容"
          value={forgetQuery}
          onChange={(e) => setForgetQuery(e.target.value)}
          placeholder="要忘记的关键词"
        />
        <button type="button" onClick={forgetPlan}>
          生成遗忘计划
        </button>
        {plan && (
          <div>
            <pre>{JSON.stringify(plan, null, 2)}</pre>
            <button type="button" onClick={forgetConfirm}>
              确认遗忘（清文件段/结论/索引/原文）
            </button>
          </div>
        )}
      </section>
    </div>
  );
}
