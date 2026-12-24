import { createHash } from "node:crypto";
import { createServer } from "node:http";
import { appendFileSync } from "node:fs";
import path from "node:path";

const HOST = process.env.FAKE_OPENAI_HOST || "0.0.0.0";
const PORT = Number(process.env.FAKE_OPENAI_PORT || 18080);
const DEFAULT_MODE = process.env.FAKE_OPENAI_MODE || "ok";
const TIMEOUT_MS = Number(process.env.FAKE_OPENAI_TIMEOUT_MS || 60000);
const LOG_FILE = process.env.FAKE_OPENAI_LOG_FILE
  ? path.resolve(process.env.FAKE_OPENAI_LOG_FILE)
  : null;
const MODES = new Set(["ok", "rate_limit", "server_error", "timeout", "accept_then_timeout"]);
const MAX_LOGS = 5000;

let mode = normalizeMode(DEFAULT_MODE);
let nextRequestId = 1;
const requests = [];
const openSockets = new Set();

function normalizeMode(value) {
  const normalized = String(value || "ok").trim().toLowerCase();
  if (!MODES.has(normalized)) {
    throw new Error(`unsupported fake mode: ${value}`);
  }
  return normalized;
}

function sha256(value) {
  return createHash("sha256").update(String(value)).digest("hex");
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > 4 * 1024 * 1024) {
        reject(new Error("request body too large"));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

function sendJson(res, status, payload, headers = {}) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(body),
    ...headers,
  });
  res.end(body);
}

function sendEmpty(res, status) {
  res.writeHead(status, { "content-length": 0 });
  res.end();
}

function messageText(content) {
  if (typeof content === "string") {
    return content;
  }
  if (Array.isArray(content)) {
    return content
      .map((part) => {
        if (typeof part === "string") return part;
        if (part && typeof part === "object") {
          return part.text ?? part.content ?? "";
        }
        return "";
      })
      .join("\n");
  }
  return content == null ? "" : JSON.stringify(content);
}

function requestMessages(body) {
  const messages = Array.isArray(body?.messages) ? body.messages : [];
  const system = messages
    .filter((message) => message?.role === "system")
    .map((message) => messageText(message.content))
    .join("\n");
  const user = messages
    .filter((message) => message?.role === "user")
    .map((message) => messageText(message.content))
    .join("\n");
  return { system, user };
}

function inferPurpose(body, system, user) {
  const explicit = body?.purpose ?? body?.metadata?.purpose;
  if (typeof explicit === "string" && explicit.trim()) {
    return explicit.trim();
  }
  const prompt = `${system}\n${user}`;
  const lower = prompt.toLowerCase();
  if (lower.includes("判断新报道与每个候选") || lower.includes("same_occurrence") && lower.includes("decisions")) {
    return "group_gray";
  }
  if (lower.includes("p1..pn") || lower.includes("每条帖子恰好输出一项")) {
    return "group_signal";
  }
  if (lower.includes("a 报道的发生") && lower.includes("difference")) {
    return "group_pair";
  }
  if (lower.includes("宽召回") || lower.includes("相关性预筛") || lower.includes("\"label\":\"pass|block|unknown\"")) {
    return "prefilter_article";
  }
  if (lower.includes("注意力评分") || lower.includes("attentionscore")) {
    return "score_article";
  }
  if (lower.includes("结构化抽取结果与读者中文文案")) {
    return "structure_summarize_article";
  }
  if (lower.includes("资料结构化助手") || lower.includes("字段：category, tags, subjects, scope, fact")) {
    return "structure_article";
  }
  if (lower.includes("内容理解编辑") || lower.includes("itemtype") && lower.includes("editorialjudgment")) {
    return "understand_article";
  }
  if (lower.includes("事件概览") || lower.includes("只输出 json：{\"title\"") && lower.includes("digest")) {
    return "story_digest";
  }
  if (lower.includes("addsvalue")) {
    return "selection_value";
  }
  if (lower.includes("改用词") || lower.includes("mend-wording") || lower.includes("reasonzh")) {
    return "mend_wording";
  }
  if (lower.includes("overview") && lower.includes("sections")) {
    return "report_period";
  }
  if (lower.includes("title_zh") && lower.includes("summary_zh")) {
    return "summarize_article";
  }
  if (lower.includes("translate-copy-en") || lower.includes("\"kind\":\"headline\"")) {
    return "translate_copy_en";
  }
  if (lower.includes("翻译") || lower.includes("translate")) {
    return "translate";
  }
  return "chat";
}

function unwrapText(value) {
  if (typeof value !== "string") {
    return "";
  }
  const trimmed = value.trim();
  if ((trimmed.startsWith("\"") && trimmed.endsWith("\""))
      || (trimmed.startsWith("{") && trimmed.endsWith("}"))) {
    try {
      const parsed = JSON.parse(trimmed);
      if (typeof parsed === "string") return parsed;
      if (parsed && typeof parsed === "object") {
        return JSON.stringify(parsed);
      }
    } catch {
      return trimmed;
    }
  }
  return trimmed;
}

function extractTitle(text) {
  const match = text.match(/【标题】\s*\n?([^\n]*)/);
  return match ? match[1].trim() : "";
}

function extractBody(text) {
  const match = text.match(/【(?:正文|完整正文)】\s*\n?([\s\S]*?)(?=\n【|\n*$)/);
  return match ? match[1].trim() : "";
}

function canonicalInput(user) {
  const text = unwrapText(user);
  try {
    const parsed = JSON.parse(text);
    if (parsed && typeof parsed === "object") {
      const title = typeof parsed.title === "string" ? parsed.title : "";
      const body = typeof parsed.body === "string" ? parsed.body : "";
      if (title || body) return `${title}\n${body}`.trim();
    }
  } catch {
    // plain prompt text
  }
  const title = extractTitle(text);
  const body = extractBody(text);
  return title || body ? `${title}\n${body}`.trim() : text;
}

function hashInt(value, offset = 0) {
  const digest = createHash("sha256").update(String(value)).digest();
  const start = offset % digest.length;
  return digest.readUInt32BE(start);
}

function hashNumber(value, min, max) {
  const span = max - min + 1;
  return min + (hashInt(value) % span);
}

function detectEntity(text) {
  const lower = text.toLowerCase();
  const entities = [
    ["openai", "OpenAI", ["openai", "chatgpt", "gpt", "sora"]],
    ["anthropic", "Anthropic", ["anthropic", "claude"]],
    ["deepseek", "DeepSeek", ["deepseek", "深度求索"]],
    ["google", "Google", ["google", "gemini", "deepmind"]],
    ["meta", "Meta", ["meta", "llama"]],
    ["microsoft", "Microsoft", ["microsoft", "copilot", "微软"]],
    ["xai", "xAI", ["xai", "grok"]],
    ["nvidia", "NVIDIA", ["nvidia", "英伟达"]],
    ["qwen", "千问 Qwen", ["qwen", "通义", "阿里"]],
    ["kimi", "月之暗面 / Kimi", ["kimi", "moonshot", "月之暗面"]],
    ["zhipu", "智谱 GLM", ["智谱", "glm", "zhipu"]],
  ];
  const matched = entities.find(([, , aliases]) => aliases.some((alias) => lower.includes(alias)));
  return matched ? { id: matched[0], name: matched[1] } : { id: "openai", name: "OpenAI" };
}

function detectCategory(text) {
  const lower = text.toLowerCase();
  if (/(论文|paper|arxiv|研究|benchmark|基准)/i.test(lower)) return "paper";
  if (/(融资|收购|ipo|诉讼|监管|政策|财报|估值|裁员|任命)/i.test(lower)) return "industry";
  if (/(教程|指南|方法|prompt|skill|技巧|实践|复盘)/i.test(lower)) return "tip";
  if (/(观点|认为|预测|评论|访谈|分析)/i.test(lower)) return "opinion";
  if (/(发布|模型|gpt|claude|gemini|llama|qwen|deepseek|权重|版本)/i.test(lower)) return "ai-models";
  if (/(产品|工具|应用|agent|api|平台|功能|插件)/i.test(lower)) return "ai-products";
  const categories = ["ai-models", "ai-products", "industry", "paper", "tip", "opinion"];
  return categories[hashInt(text) % categories.length];
}

const CATEGORY_TAGS = {
  "ai-models": "模型发布",
  "ai-products": "产品更新",
  industry: "行业动态",
  paper: "论文/研究",
  tip: "教程/实践",
  opinion: "大佬观点",
};

function topicTags(text) {
  const lower = text.toLowerCase();
  const tags = [];
  if (lower.includes("agent") || lower.includes("智能体")) tags.push("Agent");
  if (lower.includes("code") || lower.includes("编码") || lower.includes("编程")) tags.push("编码");
  if (lower.includes("video") || lower.includes("视频")) tags.push("视频");
  if (lower.includes("image") || lower.includes("图像")) tags.push("图像生成");
  if (lower.includes("rag") || lower.includes("检索")) tags.push("RAG");
  return tags.slice(0, 2);
}

function structureFor(input, withCopy = false) {
  const entity = detectEntity(input);
  const category = detectCategory(input);
  const title = extractTitle(input) || "AI 行业更新";
  const tags = [CATEGORY_TAGS[category], ...topicTags(input)];
  const fact = {
    title: title.slice(0, 30),
    subject: entity.name,
    action: "发布",
    object: "AI 产品",
    occurredAt: null,
    evidence: null,
    conditions: [],
  };
  const result = {
    category,
    tags,
    subjects: [entity.id],
    scope: "single",
    fact,
  };
  if (withCopy) {
    result.titleZh = title.slice(0, 120);
    result.summaryZh = (extractBody(input) || title).slice(0, 300);
  }
  return result;
}

function understandFor(input) {
  const entity = detectEntity(input);
  const category = detectCategory(input);
  const title = extractTitle(input) || "AI 行业更新";
  const body = extractBody(input);
  const itemType = {
    "ai-models": "model_release",
    "ai-products": "product_launch",
    industry: "industry_event",
    paper: "research_paper",
    tip: "tutorial_explainer",
    opinion: "opinion_analysis",
  }[category] || "product_launch";
  return {
    itemType,
    authorRole: "observer",
    tags: [CATEGORY_TAGS[category], ...topicTags(input)],
    editorialJudgment: "这条材料给出了具体变化和可用信息，读者可以据此判断它对现有工作流的影响。",
    titleZh: title.slice(0, 120),
    summaryZh: (body || title).slice(0, 300),
  };
}

function parseJson(value) {
  try {
    return JSON.parse(value);
  } catch {
    return null;
  }
}

function relationFor(query, candidate, seed) {
  const a = String(query || "").trim().toLowerCase();
  const b = String(candidate || "").trim().toLowerCase();
  if (a && a === b) return "SAME_OCCURRENCE";
  const relations = ["SAME_OCCURRENCE", "SAME_STORY", "UNRELATED", "ROUNDUP"];
  return relations[hashInt(`${seed}|${a}|${b}`) % relations.length];
}

function groupGray(user) {
  const payload = parseJson(unwrapText(user)) || {};
  const title = payload.title || "";
  const body = payload.body || "";
  const candidates = Array.isArray(payload.candidates) ? payload.candidates : [];
  return {
    decisions: candidates.map((candidate, index) => ({
      id: candidate?.id || `C${index + 1}`,
      relation: relationFor(title || body, candidate?.title, `${title}|${body}`),
      confidence: 0.82,
    })),
  };
}

function groupSignal(user) {
  const payload = parseJson(unwrapText(user)) || {};
  const posts = Array.isArray(payload.posts) ? payload.posts : [];
  const candidates = Array.isArray(payload.candidates) ? payload.candidates : [];
  return {
    items: posts.map((post, index) => {
      const best = candidates
        .map((candidate) => ({
          candidate,
          relation: relationFor(post?.text || post?.title, candidate?.title, "signal"),
        }))
        .find((item) => item.relation !== "UNRELATED");
      return {
        post: post?.id || `P${index + 1}`,
        target: best?.candidate?.id || null,
        relation: best?.relation || "UNRELATED",
        confidence: 0.78,
      };
    }),
  };
}

function groupPair(user) {
  const payload = parseJson(unwrapText(user)) || {};
  const a = payload.a || payload.titleA || "";
  const b = payload.b || payload.titleB || "";
  const relation = relationFor(a, b, "pair");
  return {
    a: String(a).slice(0, 80) || "A 报道",
    b: String(b).slice(0, 80) || "B 报道",
    relation,
    difference: relation === "SAME_OCCURRENCE" ? "" : "两次发生的主体、对象或时间不同",
    confidence: 0.82,
  };
}

function digestFor(input) {
  const title = extractTitle(input)
    || (unwrapText(input).match(/事件当前标题：([^\n]+)/) || [])[1]
    || "AI 行业事件";
  const cleanTitle = title.trim().slice(0, 30) || "AI 行业事件";
  return {
    title: cleanTitle,
    digest: `围绕${cleanTitle}的报道显示，相关进展已获得多个来源跟进，核心事实和适用条件以各来源披露为准。`,
  };
}

function reportPeriodFor() {
  return {
    overview: "本期 AI 行业动态集中在模型、产品与行业进展，多个来源给出了持续跟进。",
    sections: {},
  };
}

function translationFor(user) {
  const payload = parseJson(unwrapText(user));
  if (Array.isArray(payload?.texts)) {
    return { t: payload.texts.map((item) => ({ id: item.id, en: String(item.zh || item.original || "").slice(0, 500) })) };
  }
  if (Array.isArray(payload)) {
    return { t: payload.map((item) => String(item)) };
  }
  return { t: [String(user).slice(0, 500)] };
}

function chatContent(purpose, input, user) {
  if (purpose === "prefilter_article") {
    return JSON.stringify({ label: "PASS", reason: "确定性预筛通过" });
  }
  if (purpose === "score_article") {
    return JSON.stringify({ attentionScore: hashNumber(input, 55, 95) });
  }
  if (purpose === "structure_article") {
    return JSON.stringify(structureFor(input));
  }
  if (purpose === "structure_summarize_article") {
    return JSON.stringify(structureFor(input, true));
  }
  if (purpose === "understand_article") {
    return JSON.stringify(understandFor(input));
  }
  if (purpose === "group_gray") {
    return JSON.stringify(groupGray(user));
  }
  if (purpose === "group_signal") {
    return JSON.stringify(groupSignal(user));
  }
  if (purpose === "group_pair") {
    return JSON.stringify(groupPair(user));
  }
  if (purpose === "story_digest") {
    return JSON.stringify(digestFor(user));
  }
  if (purpose === "selection_value") {
    return JSON.stringify({
      addsValue: hashInt(input) % 2 === 0,
      reason: "提供了新的细节与证据",
    });
  }
  if (purpose === "mend_wording") {
    const payload = parseJson(unwrapText(user)) || {};
    return JSON.stringify({
      titleZh: payload.titleZh || "AI 行业更新",
      summaryZh: payload.summaryZh || "AI 行业出现新的进展。",
      reasonZh: payload.reasonZh ?? null,
    });
  }
  if (purpose === "report_period") {
    return JSON.stringify(reportPeriodFor());
  }
  if (purpose === "summarize_article") {
    const title = extractTitle(input) || "AI 行业更新";
    const body = extractBody(input) || title;
    return `title_zh: ${title.slice(0, 80)}\nsummary_zh: ${body.slice(0, 180)}`;
  }
  if (purpose === "translate_copy_en" || purpose === "translate") {
    return JSON.stringify(translationFor(user));
  }
  return JSON.stringify({
    title: extractTitle(input) || "AI 行业更新",
    digest: "确定性假模型响应。",
  });
}

function embeddingFor(model, text, dimensions) {
  const vector = new Array(dimensions);
  let norm = 0;
  for (let index = 0; index < dimensions; index += 1) {
    const digest = createHash("sha256")
      .update(`${model}\n${text}\n${index}`)
      .digest();
    const value = (digest.readUInt16BE(0) / 32767.5) - 1;
    vector[index] = value;
    norm += value * value;
  }
  const length = Math.sqrt(norm) || 1;
  return vector.map((value) => Number((value / length).toFixed(6)));
}

function parseEmbeddingInputs(body) {
  const raw = body?.input ?? body?.inputs;
  if (Array.isArray(raw)) return raw.map((item) => String(item));
  if (raw == null) return [];
  return [String(raw)];
}

function recordRequest(entry) {
  const logged = { id: nextRequestId++, at: new Date().toISOString(), ...entry };
  requests.push(logged);
  if (requests.length > MAX_LOGS) {
    requests.splice(0, requests.length - MAX_LOGS);
  }
  if (LOG_FILE) {
    appendFileSync(LOG_FILE, `${JSON.stringify(logged)}\n`, "utf8");
  }
  return logged;
}

function resolveMode(req, url) {
  const requested = req.headers["x-fake-mode"] || url.searchParams.get("mode");
  return requested ? normalizeMode(requested) : mode;
}

function failResponse(res, activeMode) {
  if (activeMode === "rate_limit") {
    sendJson(res, 429, {
      error: { message: "fake rate limit", type: "rate_limit_error", code: "rate_limit" },
    }, { "retry-after": "1" });
    return true;
  }
  if (activeMode === "server_error") {
    sendJson(res, 500, {
      error: { message: "fake server error", type: "server_error", code: "internal_error" },
    });
    return true;
  }
  return false;
}

function hangResponse(req, res) {
  const timer = setTimeout(() => {
    if (!res.writableEnded) {
      res.destroy();
    }
  }, TIMEOUT_MS);
  timer.unref();
  req.on("close", () => clearTimeout(timer));
}

function handleChat(req, res, body, activeMode, url) {
  const { system, user } = requestMessages(body);
  const purpose = inferPurpose(body, system, user);
  const input = canonicalInput(user);
  const inputHash = sha256(`${body?.model || ""}\n${purpose}\n${input}`);
  const baseLog = {
    method: req.method,
    path: url.pathname,
    mode: activeMode,
    model: body?.model || "",
    purpose,
    inputHash,
    inputChars: input.length,
    accepted: true,
  };
  if (failResponse(res, activeMode)) {
    recordRequest({ ...baseLog, result: activeMode, status: activeMode === "rate_limit" ? 429 : 500 });
    return;
  }
  if (activeMode === "timeout" || activeMode === "accept_then_timeout") {
    recordRequest({ ...baseLog, result: activeMode, status: 0 });
    hangResponse(req, res);
    return;
  }
  const content = chatContent(purpose, input, user);
  recordRequest({ ...baseLog, result: "ok", status: 200, outputHash: sha256(content) });
  sendJson(res, 200, {
    id: `fake-chat-${nextRequestId}`,
    object: "chat.completion",
    created: Math.floor(Date.now() / 1000),
    model: body?.model || "fake-model",
    choices: [{
      index: 0,
      message: { role: "assistant", content },
      finish_reason: "stop",
    }],
    usage: {
      prompt_tokens: Math.max(1, Math.ceil(input.length / 4)),
      completion_tokens: Math.max(1, Math.ceil(content.length / 4)),
      total_tokens: Math.max(2, Math.ceil((input.length + content.length) / 4)),
    },
  });
}

function handleEmbeddings(req, res, body, activeMode, url) {
  const model = body?.model || "fake-embedding";
  const texts = parseEmbeddingInputs(body);
  const requestedDimensions = Number(body?.dimensions || body?.dims || 256);
  const dimensions = Number.isFinite(requestedDimensions) && requestedDimensions > 0
    ? Math.min(Math.floor(requestedDimensions), 2048)
    : 256;
  const inputHash = sha256(`${model}\n${texts.join("\n")}`);
  const baseLog = {
    method: req.method,
    path: url.pathname,
    mode: activeMode,
    model,
    purpose: "embedding",
    inputHash,
    inputChars: texts.reduce((total, text) => total + text.length, 0),
    accepted: true,
  };
  if (failResponse(res, activeMode)) {
    recordRequest({ ...baseLog, result: activeMode, status: activeMode === "rate_limit" ? 429 : 500 });
    return;
  }
  if (activeMode === "timeout" || activeMode === "accept_then_timeout") {
    recordRequest({ ...baseLog, result: activeMode, status: 0 });
    hangResponse(req, res);
    return;
  }
  const vectors = texts.map((text) => embeddingFor(model, text, dimensions));
  recordRequest({ ...baseLog, result: "ok", status: 200, dimensions });
  if (url.pathname.endsWith("/tool/embedding/text")) {
    sendJson(res, 200, { vectors });
    return;
  }
  sendJson(res, 200, {
    object: "list",
    data: vectors.map((embedding, index) => ({
      object: "embedding",
      index,
      embedding,
    })),
    model,
    usage: {
      prompt_tokens: Math.max(1, texts.reduce((total, text) => total + text.length, 0)),
      total_tokens: Math.max(1, texts.reduce((total, text) => total + text.length, 0)),
    },
  });
}

async function handle(req, res) {
  const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
  if (req.method === "GET" && url.pathname === "/health") {
    sendJson(res, 200, { ok: true, mode, requests: requests.length });
    return;
  }
  if (req.method === "GET" && url.pathname === "/__control/mode") {
    sendJson(res, 200, { mode });
    return;
  }
  if (req.method === "POST" && url.pathname === "/__control/mode") {
    const raw = await readBody(req);
    const payload = parseJson(raw);
    mode = normalizeMode(payload?.mode ?? raw);
    sendJson(res, 200, { mode });
    return;
  }
  if (req.method === "POST" && url.pathname === "/__control/reset") {
    requests.length = 0;
    nextRequestId = 1;
    sendJson(res, 200, { ok: true });
    return;
  }
  if (req.method === "GET" && url.pathname === "/__control/requests") {
    const since = Number(url.searchParams.get("since") || 0);
    sendJson(res, 200, {
      count: requests.length,
      requests: requests.filter((entry) => entry.id > since),
    });
    return;
  }
  if (req.method === "POST" && (url.pathname === "/v1/chat/completions" || url.pathname === "/chat/completions")) {
    const raw = await readBody(req);
    const body = parseJson(raw);
    if (!body) {
      sendJson(res, 400, { error: { message: "invalid JSON body" } });
      return;
    }
    handleChat(req, res, body, resolveMode(req, url), url);
    return;
  }
  if (req.method === "POST" && (url.pathname === "/v1/embeddings"
      || url.pathname === "/embeddings"
      || url.pathname === "/v1/tool/embedding/text"
      || url.pathname === "/tool/embedding/text")) {
    const raw = await readBody(req);
    const body = parseJson(raw);
    if (!body) {
      sendJson(res, 400, { error: { message: "invalid JSON body" } });
      return;
    }
    handleEmbeddings(req, res, body, resolveMode(req, url), url);
    return;
  }
  sendJson(res, 404, { error: { message: "not found" } });
}

const server = createServer((req, res) => {
  handle(req, res).catch((error) => {
    if (!res.headersSent) {
      sendJson(res, 500, { error: { message: String(error?.message || error) } });
    } else if (!res.writableEnded) {
      res.destroy();
    }
  });
});

server.on("connection", (socket) => {
  openSockets.add(socket);
  socket.on("close", () => openSockets.delete(socket));
});

function shutdown() {
  for (const socket of openSockets) {
    socket.destroy();
  }
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 1000).unref();
}

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);

server.listen(PORT, HOST, () => {
  const address = server.address();
  const listeningPort = address && typeof address === "object" ? address.port : PORT;
  process.stdout.write(`fake-openai listening on http://${HOST}:${listeningPort} mode=${mode}\n`);
});
