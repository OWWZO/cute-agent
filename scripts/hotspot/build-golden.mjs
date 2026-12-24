// Deterministic generator for the AIHOT Java port golden samples.
// The generated files live in Cute-agent-app/src/test/resources/hotspot/golden/ and are
// versioned with the fixtures; rerunning this script must reproduce them byte for byte.
import { mkdirSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const OUT = path.join(ROOT, "Cute-agent-app/src/test/resources/hotspot/golden");
mkdirSync(OUT, { recursive: true });

const write = (name, text) => writeFileSync(path.join(OUT, name), text.endsWith("\n") ? text : `${text}\n`, "utf8");
const jsonl = (rows) => rows.map((row) => JSON.stringify(row)).join("\n");

// ---------------------------------------------------------------- selection
// [id, category, decision, stratum, lang, source, kind, tier, firstParty, title, body, reason]
const selectionRows = [
  ["sel-001", "ai-models", "select", "release", "zh", "OpenAI 官方博客", "rss", "T1", true, "OpenAI 发布 GPT-5.4，输入价格下调 40%", "OpenAI 发布 GPT-5.4，上下文提升到 512K，API 输入价格下调 40%，权重仍不开放。", "官方模型发布，带明确能力与价格变化。"],
  ["sel-002", "ai-models", "select", "release", "zh", "Anthropic 官方博客", "rss", "T1", true, "Anthropic 发布 Claude Opus 4.5", "Claude Opus 4.5 面向长程 Agent 任务，官方称在 SWE-bench 上达到 81.2%，并在 Bedrock 同步上线。", "官方旗舰模型发布，有基准与可用性信息。"],
  ["sel-003", "ai-models", "select", "release", "en", "Google DeepMind", "rss", "T1", true, "Google releases Gemini 3 Ultra with 2M-token context", "Gemini 3 Ultra is available through the Gemini API and Vertex AI with a 2M-token context window and native video understanding.", "First-party flagship model release."],
  ["sel-004", "ai-models", "select", "release", "zh", "DeepSeek 官方", "rss", "T1", true, "DeepSeek 开源 V4 模型权重，采用 MIT 协议", "DeepSeek 开源 V4 的 671B 权重与推理代码，训练报告同步发布在 Hugging Face。", "开放权重旗舰模型发布。"],
  ["sel-005", "ai-models", "select", "release", "zh", "通义千问", "rss", "T1", true, "阿里开源 Qwen4-235B，支持原生多模态", "Qwen4-235B 开放权重，支持图像、视频与文本统一输入，Apache 2.0 协议。", "国产开源旗舰模型发布。"],
  ["sel-006", "ai-models", "select", "release", "en", "Meta AI", "rss", "T1", true, "Meta releases Llama 5 with 1M context", "Meta released the Llama 5 family under a community license, adding a 1M-token context model and multimodal variants.", "Official major model release."],
  ["sel-007", "ai-models", "select", "release", "en", "xAI", "rss", "T1", true, "xAI launches Grok 5", "xAI launched Grok 5 with improved reasoning and real-time search integration. API access opens this week.", "First-party model launch."],
  ["sel-008", "ai-models", "select", "release", "zh", "Moonshot AI", "rss", "T1", true, "月之暗面发布 Kimi K3，主打百万字上下文", "Kimi K3 发布，官方称长上下文检索准确率提升 18%，API 同步开放。", "官方模型发布。"],
  ["sel-009", "ai-models", "select", "release", "zh", "智谱 AI", "rss", "T1", true, "智谱发布 GLM-6 开源模型", "GLM-6 采用混合专家架构，开放权重与商用许可，推理代码同步上线 GitHub。", "开源模型发布。"],
  ["sel-010", "ai-models", "select", "release", "en", "Mistral AI", "rss", "T1", true, "Mistral releases Large 3 and its weights", "Mistral Large 3 is released with open weights for research and a commercial API tier.", "Open-weight major release."],
  ["sel-011", "ai-products", "select", "launch", "en", "OpenAI", "rss", "T1", true, "ChatGPT adds long-running background agent tasks", "OpenAI launched background tasks in ChatGPT, letting paid users run multi-step agents that continue after the tab closes.", "Major user-facing product capability."],
  ["sel-012", "ai-products", "select", "launch", "zh", "Anthropic", "rss", "T1", true, "Claude Code 支持并行子代理", "Claude Code 更新后可在独立工作树中并行运行最多 8 个子代理，并汇总变更。", "主流编码 Agent 的重要功能更新。"],
  ["sel-013", "ai-products", "select", "launch", "en", "Cursor", "rss", "T1", true, "Cursor 3.0 ships local model routing", "Cursor 3.0 routes autocomplete and chat through local models when offline and adds a team usage dashboard.", "Major AI IDE release."],
  ["sel-014", "ai-products", "select", "launch", "en", "GitHub", "rss", "T1", true, "GitHub Copilot code review is generally available", "Copilot code review is now GA for all paid plans, with repository rules and automatic fixes.", "GA of a major developer product."],
  ["sel-015", "ai-products", "select", "launch", "en", "vLLM", "rss", "T1", true, "vLLM 1.0 supports DeepSeek V4 and disaggregated serving", "vLLM 1.0 adds DeepSeek V4 kernels, prefix caching and production-ready disaggregated prefill/decode serving.", "Widely used inference framework major release."],
  ["sel-016", "ai-products", "select", "launch", "en", "Google AI Studio", "rss", "T1", true, "Google AI Studio launches agent evaluation suite", "AI Studio now includes trace-based agent evals, dataset versioning and failure clustering.", "Substantial developer tooling launch."],
  ["sel-017", "ai-products", "select", "launch", "en", "Perplexity", "rss", "T1", true, "Perplexity launches Comet for Enterprise", "Comet for Enterprise adds SSO, audit logs and shared research workspaces to Perplexity's browser.", "Enterprise product launch."],
  ["sel-018", "ai-products", "select", "launch", "en", "Ollama", "rss", "T1", true, "Ollama adds distributed inference across local machines", "Ollama 0.12 can split a model across multiple local machines over Tailscale and exposes an OpenAI-compatible endpoint.", "Notable local inference capability."],
  ["sel-019", "industry", "select", "funding", "en", "Bloomberg", "rss", "T2", false, "Anthropic raises $10 billion at a $350 billion valuation", "Anthropic closed a $10 billion round led by existing investors, according to people familiar with the deal.", "Major funding event from a credible outlet."],
  ["sel-020", "industry", "select", "policy", "en", "Reuters", "rss", "T2", false, "EU AI Act high-risk rules take effect", "The European Union began enforcing obligations for high-risk AI systems, requiring risk assessments and incident reporting.", "Major regulation entering force."],
  ["sel-021", "industry", "select", "ma", "en", "The Information", "rss", "T2", false, "Nvidia acquires inference startup Fireworks AI", "Nvidia agreed to acquire Fireworks AI in a deal valued at about $4 billion, the companies confirmed.", "Material acquisition in AI infrastructure."],
  ["sel-022", "industry", "select", "deal", "en", "Reuters", "rss", "T2", false, "OpenAI signs $20 billion compute deal with Oracle", "OpenAI will lease additional Oracle cloud capacity over five years, two sources said.", "Large compute deal affecting the AI supply chain."],
  ["sel-023", "industry", "select", "people", "en", "The Verge", "rss", "T2", false, "Meta hires former OpenAI research lead to run superintelligence lab", "Meta hired a former OpenAI research leader to head its superintelligence lab, the company said.", "Senior leadership move at a major lab."],
  ["sel-024", "industry", "select", "legal", "en", "The Guardian", "rss", "T2", false, "US court rules on NYT v OpenAI fair-use claims", "A federal judge allowed core fair-use claims in The New York Times lawsuit against OpenAI to proceed, while narrowing several claims.", "Significant AI copyright ruling."],
  ["sel-025", "paper", "select", "research", "en", "Google DeepMind", "rss", "T1", true, "DeepMind paper scales test-time training to 100B parameters", "The paper reports that online test-time training improves reasoning at 100B scale and releases training code.", "Substantial research result with code."],
  ["sel-026", "paper", "select", "benchmark", "en", "SWE-bench", "rss", "T2", false, "SWE-bench 2.0 launches with contamination controls", "SWE-bench 2.0 adds new repositories and private holdout tasks to reduce benchmark contamination.", "Major benchmark release."],
  ["sel-027", "paper", "select", "research", "en", "arXiv", "rss", "T1", true, "MIT study reveals MoE routing collapse at long context", "The study analyzes routing collapse in sparse mixture-of-experts models and proposes a load-balancing fix.", "Rigorous research with practical implications."],
  ["sel-028", "tip", "select", "tutorial", "zh", "Anthropic 工程博客", "rss", "T1", true, "用 MCP 构建带工具沙箱的编码 Agent：完整实践", "文章给出工具沙箱、审批边界、失败恢复和可观测性的完整工程实践，并附示例仓库。", "可复用的高质量工程实践。"],
  ["sel-029", "opinion", "select", "opinion", "en", "Andrej Karpathy", "x_search", "T1_5", false, "Karpathy: the next bottleneck in agents is evaluation, not intelligence", "In a long post, Karpathy argues that reliable evaluation loops will matter more than raw model capability in 2027.", "Substantive opinion from a leading practitioner."],
  ["sel-030", "tip", "select", "tutorial", "en", "OpenAI Cookbook", "rss", "T1", true, "Reliable structured outputs with evals and retries", "The cookbook shows schema validation, retry policies and regression evals for production JSON outputs.", "Official practical guide."],
  ["sel-031", "industry", "select", "funding", "en", "Reuters", "rss", "T2", false, "OpenAI prepares confidential IPO filing", "OpenAI has selected banks for a confidential IPO filing that could value the company above $500 billion, sources said.", "Market-defining IPO preparation."],
  ["sel-032", "industry", "select", "deal", "en", "Bloomberg", "rss", "T2", false, "SoftBank and OpenAI form $30 billion infrastructure venture", "SoftBank and OpenAI announced a joint venture to build AI data centers, with SoftBank contributing capital and OpenAI the models.", "Large infrastructure joint venture."],
  ["sel-033", "industry", "select", "business", "en", "The Information", "rss", "T2", false, "Anthropic annualized revenue reaches $15 billion", "Anthropic's annualized revenue reached $15 billion in November, up from $7 billion in June, according to two people briefed.", "Material business milestone."],
  ["sel-034", "ai-products", "select", "release", "zh", "DeepSeek GitHub", "rss", "T1", true, "DeepSeek 开源自研推理引擎 FlashInfer-DeepSeek", "新推理引擎支持 FP8 KV Cache 与动态批处理，官方称吞吐提升 2.3 倍。", "官方开源关键基础设施。"],
  ["sel-035", "ai-models", "select", "release", "en", "Google", "rss", "T1", true, "Google releases Gemma 4 open models", "Gemma 4 comes in 4B, 12B and 27B sizes with a permissive license and improved tool use.", "Open-weight model release."],
  ["sel-036", "ai-models", "select", "release", "en", "Microsoft Research", "rss", "T1", true, "Microsoft open-sources Phi-5", "Phi-5 is a 14B model trained on curated textbook data and released under MIT.", "Open-weight model release."],
  ["sel-037", "industry", "select", "platform", "en", "Hugging Face", "rss", "T1", true, "Hugging Face launches independent model eval leaderboard", "Hugging Face launched a reproducible evaluation leaderboard with hidden test sets and per-task breakdowns.", "Major evaluation platform launch."],
  ["sel-038", "ai-products", "select", "launch", "en", "Cloudflare", "rss", "T1", true, "Cloudflare launches pay-per-crawl for AI bots", "Cloudflare introduced a paid crawler program letting publishers charge AI companies per request.", "Industry-shaping web infrastructure change."],
  ["sel-039", "ai-products", "select", "release", "en", "Meta AI", "rss", "T1", true, "Meta open-sources Llama Guard 4", "Llama Guard 4 adds multimodal safety classification and an Apache 2.0 license.", "Open safety model release."],
  ["sel-040", "industry", "select", "infrastructure", "en", "OpenAI", "rss", "T1", true, "OpenAI expands Stargate with 5 GW of new capacity", "OpenAI and partners announced five additional gigawatts of data center capacity across three US states.", "Major infrastructure expansion."],
  ["sel-041", "ai-products", "select", "launch", "en", "Anthropic", "rss", "T1", true, "Anthropic launches Claude for Financial Services", "The product adds audited workflows, market data connectors and compliance controls for financial firms.", "Major vertical enterprise launch."],
  ["sel-042", "paper", "select", "research", "en", "Google DeepMind", "rss", "T1", true, "DeepMind open-sources AlphaEvolve for chip design", "DeepMind released a production version of AlphaEvolve that improves TPU floorplanning.", "Research system released with real impact."],
  ["sel-043", "ai-products", "select", "release", "en", "NVIDIA", "rss", "T1", true, "NVIDIA unveils Blackwell Ultra inference platform", "Blackwell Ultra promises 2.5x inference throughput per rack and is shipping to cloud partners now.", "Major hardware platform launch."],
  ["sel-044", "ai-products", "select", "release", "en", "Apple", "rss", "T1", true, "Apple opens on-device foundation model API to developers", "Apple released Foundation Models framework APIs that run a 3B model locally on iPhone and Mac.", "First-party developer platform change."],
  ["sel-045", "ai-models", "select", "release", "zh", "字节跳动 Seed", "rss", "T1", true, "字节发布豆包 3.0 大模型", "豆包 3.0 支持 256K 上下文与原生工具调用，火山引擎同步开放 API。", "官方旗舰模型发布。"],
  ["sel-046", "ai-models", "select", "release", "zh", "腾讯混元", "rss", "T1", true, "腾讯混元开源 3D 生成模型 Hunyuan3D-3.0", "新模型可从单张图片生成带纹理的 3D 网格，权重与推理代码同步开放。", "开源 3D 生成模型发布。"],
  ["sel-047", "ai-models", "select", "release", "zh", "百度", "rss", "T1", true, "百度开源文心 ERNIE 6 权重", "ERNIE 6 采用 300B MoE 架构，开放商用许可与评测脚本。", "开源旗舰模型发布。"],
  ["sel-048", "ai-products", "select", "launch", "en", "Hugging Face", "rss", "T1", true, "Hugging Face launches zero-config inference endpoints", "Hugging Face added one-click inference endpoints with autoscaling and per-token billing for open models.", "Major developer platform launch."],
  ["sel-049", "ai-products", "select", "price", "zh", "阿里云", "rss", "T1", true, "阿里云宣布 Qwen API 降价 50%", "Qwen4 系列 API 输入与输出价格均下调 50%，并新增批量推理折扣。", "直接影响开发成本的价格调整。"],
  ["sel-050", "industry", "select", "legal", "zh", "财新", "rss", "T2", false, "北京法院受理首例 AI 训练数据版权集体诉讼", "法院已受理 12 位作者针对某大模型公司的训练数据版权诉讼。", "标志性法律事件。"],
  ["sel-051", "ai-products", "select", "launch", "zh", "月之暗面", "rss", "T1", true, "Kimi 上线长任务 Agent 模式", "Kimi Agent 可连续执行数小时的检索、表格整理和文件生成任务。", "重要产品能力上线。"],
  ["sel-052", "industry", "select", "people", "en", "TechCrunch", "rss", "T2", false, "Mira Murati's Thinking Machines raises $5B", "Thinking Machines Lab raised $5 billion to build multimodal foundation models and a research platform.", "Large funding round for a major AI lab."],
  ["sel-053", "paper", "select", "research", "en", "arXiv", "rss", "T1", true, "Paper: Sparse attention matches full attention at 1M tokens", "The authors present a sparse attention kernel that matches full attention on long-context benchmarks with 4x lower memory.", "Strong research result with benchmark evidence."],
  ["sel-054", "industry", "select", "business", "en", "Financial Times", "rss", "T2", false, "Nvidia sales forecast beats estimates on data center demand", "Nvidia guided to $78 billion in quarterly revenue, citing continued Blackwell demand from cloud providers.", "Major earnings guidance."],
  ["sel-055", "tip", "select", "tutorial", "zh", "阮一峰网络日志", "rss", "T1_5", false, "从零实现一个可恢复的 Agent 工作流", "文章用 200 行代码演示断点续跑、幂等重试与状态持久化，并讨论常见陷阱。", "具体可复用的工程教程。"],
  ["sel-056", "opps-remove", "reject", "noise", "en", "Some Blog", "rss", "T2", false, "10 ways AI will change your morning routine", "AI is everywhere. Here are ten ways it might change how you start your day, from smart alarms to AI-planned breakfasts.", "Listicle filler with no news."],
  ["sel-057", "reject-noise", "reject", "noise", "en", "Investing Daily", "rss", "T2", false, "This AI stock could 10x by 2027", "One small company supplies cooling parts to AI data centers and could be the next Nvidia, our analyst argues.", "Investment promotion, not AI news."],
  ["sel-058", "reject-noise", "reject", "noise", "en", "Tech Basics", "rss", "T2", false, "NVIDIA GPU prices explained for beginners", "A beginner explainer on why graphics cards cost so much and what the model numbers mean.", "Evergreen explainer, not new event."],
  ["sel-059", "reject-noise", "reject", "noise", "en", "BestTools", "rss", "T2", false, "Sponsored: Best AI writing tools of 2026", "Our sponsored guide compares twelve AI writing apps, with discount codes for readers.", "Sponsored listicle."],
  ["sel-060", "reject-noise", "reject", "noise", "en", "Hustle Weekly", "rss", "T2", false, "How to make $5,000 a month with ChatGPT", "A step-by-step affiliate guide to selling AI-written ebooks and templates.", "Get-rich-quick affiliate content."],
  ["sel-061", "reject-noise", "reject", "noise", "en", "Gadget Tips", "rss", "T2", false, "New iPhone battery tips after the latest update", "Here is how to improve battery life after the latest iOS update.", "Not AI."],
  ["sel-062", "reject-noise", "reject", "noise", "en", "DevOps Notes", "rss", "T2", false, "Kubernetes 1.35 release notes", "The release adds sidecar containers, in-place pod resizing and new scheduling profiles.", "Adjacent infrastructure, not AI."],
  ["sel-063", "reject-noise", "reject", "noise", "en", "Future Digest", "rss", "T2", false, "AI is transforming everything — here's what experts say", "A collection of quotes from executives about the future of artificial intelligence.", "Generic thought leadership."],
  ["sel-064", "reject-noise", "reject", "noise", "en", "CoinBuzz", "rss", "T2", false, "New AI meme coin raises $2M in presale", "The token promises to fund decentralized AI agents and is now available for presale.", "Crypto promotion."],
  ["sel-065", "reject-noise", "reject", "rumor", "en", "Tech Rumor", "rss", "T2", false, "Anonymous source says OpenAI will release GPT-6 next week", "A person claiming to know the roadmap says GPT-6 is coming next week.", "Unsourced rumor."],
  ["sel-066", "reject-noise", "reject", "noise", "en", "Virality", "rss", "T2", false, "You won't believe what this AI did", "A chatbot gave a funny answer to a user's question, and the internet loved it.", "Viral anecdote without significance."],
  ["sel-067", "reject-noise", "reject", "noise", "en", "AI Academy", "rss", "T2", false, "Buy our AI course and master prompt engineering", "Our 12-week course covers ChatGPT, Midjourney and automation. Use code AI20 for 20% off.", "Advertorial."],
  ["sel-068", "reject-noise", "reject", "noise", "en", "Productivity Hub", "rss", "T2", false, "Top 50 AI tools for productivity", "A list of fifty AI tools for writing, notes, meetings and scheduling.", "Generic listicle."],
  ["sel-069", "reject-noise", "reject", "noise", "en", "Culture Weekly", "rss", "T2", false, "AI companions: the future of companionship?", "A trend piece about people forming relationships with chatbots.", "Culture feature, not industry news."],
  ["sel-070", "reject-noise", "reject", "noise", "en", "Life Hacks", "rss", "T2", false, "I asked ChatGPT to plan my wedding", "One writer let a chatbot choose the venue, menu and playlist.", "Personal experiment, no news value."],
  ["sel-071", "reject-noise", "reject", "opinion", "en", "Contrarian", "rss", "T2", false, "Prompt engineering is dead", "The author predicts prompt engineering is obsolete without offering evidence.", "Shallow hot take."],
  ["sel-072", "reject-noise", "reject", "opinion", "en", "Futurist Blog", "rss", "T2", false, "AI will replace all programmers by 2027", "The author argues that all software jobs will disappear within a year.", "Unsourced sensational prediction."],
  ["sel-073", "reject-noise", "reject", "stale", "en", "Archive Feed", "rss", "T2", false, "OpenAI launched GPT-4 in 2023", "GPT-4 was released in March 2023 with multimodal capabilities.", "Stale repost."],
  ["sel-074", "reject-noise", "reject", "roundup", "en", "Newsletter", "rss", "T2", false, "Weekly AI news: everything you missed", "A summary of stories from other outlets this week.", "Roundup with no original reporting."],
  ["sel-075", "reject-noise", "reject", "noise", "en", "Startup Watch", "rss", "T2", false, "5 AI startups to watch in 2026", "Five early-stage startups building AI tools for vertical markets.", "Promotional listicle."],
  ["sel-076", "reject-minor", "reject", "minor", "en", "OpenAI Status", "rss", "T1", true, "ChatGPT fixes typo in settings page", "A settings page label was corrected in today's deployment.", "Trivial fix."],
  ["sel-077", "reject-minor", "reject", "minor", "en", "Anthropic Changelog", "rss", "T1", true, "Claude adds new emoji picker", "The message composer now includes an emoji picker.", "Minor UI change."],
  ["sel-078", "reject-minor", "reject", "minor", "en", "Google Workspace Updates", "rss", "T1", true, "Gemini updates loading spinner", "The loading indicator now uses a smoother animation.", "Trivial UI update."],
  ["sel-079", "reject-minor", "reject", "minor", "en", "Cursor Releases", "rss", "T1", true, "Cursor fixes Linux scrollbar bug", "A scrollbar width regression on Linux is fixed.", "Minor bug fix."],
  ["sel-080", "reject-minor", "reject", "minor", "en", "Perplexity Changelog", "rss", "T1", true, "Perplexity changes default font", "The default interface font has changed to Inter.", "Cosmetic change."],
  ["sel-081", "reject-minor", "reject", "minor", "en", "TechCrunch", "rss", "T2", false, "OpenAI announces new office in Tokyo", "OpenAI opened a small sales office in Tokyo.", "Routine office news."],
  ["sel-082", "reject-minor", "reject", "minor", "en", "PR Newswire", "rss", "T2", false, "Anthropic employees volunteer at local food bank", "Employees spent a day packing meals for families.", "Corporate fluff."],
  ["sel-083", "reject-minor", "reject", "minor", "en", "TechCrunch", "rss", "T2", false, "Meta sponsors annual AI conference", "Meta is a platinum sponsor of this year's conference.", "Sponsorship announcement."],
  ["sel-084", "reject-minor", "reject", "minor", "en", "Microsoft Blog", "rss", "T1", true, "Microsoft renews Azure AI certification program", "The certification exam has been updated with new modules.", "Routine training update."],
  ["sel-085", "reject-minor", "reject", "minor", "en", "Hugging Face", "rss", "T1", true, "Hugging Face surpasses 2 million public models", "The platform crossed another model-count milestone.", "Milestone without substantive impact."],
  ["sel-086", "reject-minor", "reject", "noise", "en", "Content Farm", "rss", "T2", false, "AI-generated article about AI", "An article generated by an AI about the future of AI-generated articles.", "Content-farm filler."],
  ["sel-087", "reject-minor", "reject", "minor", "zh", "OpenAI 招聘", "rss", "T2", false, "OpenAI 发布招聘岗位，暗示新硬件", "招聘页面出现一个新的硬件设计岗位，外界猜测来自即将发布的设备。", "纯猜测的招聘解读。"],
  ["sel-088", "reject-minor", "reject", "rumor", "zh", "职场爆料", "rss", "T2", false, "某公司裁员，因为员工都在用 AI", "一位匿名用户称公司因 AI 提高效率而裁员，未提供任何证据。", "无来源传言。"],
  ["sel-089", "reject-minor", "reject", "rumor", "zh", "科技八卦", "rss", "T2", false, "GPT-5.4 被曝存在隐藏能力", "有网友称在特定提示词下发现模型有未公开能力。", "未经验证的爆料。"],
  ["sel-090", "reject-minor", "reject", "noise", "zh", "自媒体", "rss", "T2", false, "AI 生成的小红书爆款模板", "十个可以直接套用的小红书文案模板。", "低价值模板合集。"],
  ["sel-091", "reject-minor", "reject", "noise", "zh", "效率工具", "rss", "T2", false, "推荐 20 个免费 AI 工具", "二十个免费 AI 工具清单，附注册链接。", "推荐清单，无新闻。"],
  ["sel-092", "reject-minor", "reject", "noise", "zh", "体育频道", "rss", "T2", false, "AI 预测世界杯冠军", "用某聊天机器人预测下一届世界杯冠军归属。", "娱乐内容。"],
  ["sel-093", "reject-minor", "reject", "noise", "zh", "职场号", "rss", "T2", false, "如何用 AI 写周报", "三步让 AI 帮你整理本周工作内容。", "常识性技巧，无新信息。"],
  ["sel-094", "reject-minor", "reject", "noise", "zh", "绘画社", "rss", "T2", false, "AI 绘画入门：十种风格", "介绍十种常见 AI 绘画风格和提示词写法。", "入门教程，非行业动态。"],
  ["sel-095", "reject-minor", "reject", "minor", "zh", "某初创官网", "rss", "T2", false, "AI 提示词交易市场上线", "一个提示词交易平台正式上线，支持买卖提示词。", "小规模产品上线，影响有限。"],
  ["sel-096", "reject-minor", "reject", "noise", "zh", "文创频道", "rss", "T2", false, "AI 艺术比赛公布获奖名单", "某商场举办的 AI 绘画比赛公布了十件获奖作品。", "本地活动，无行业影响。"],
  ["sel-097", "reject-minor", "reject", "minor", "en", "Web3 Blog", "rss", "T2", false, "AI chatbot startup launches a website", "The pre-seed startup published a landing page and waitlist.", "Trivial launch."],
  ["sel-098", "reject-minor", "reject", "noise", "en", "HR Weekly", "rss", "T2", false, "AI in HR: five trends to watch", "Five predictions about AI adoption in human resources.", "Generic trend list."],
  ["sel-099", "reject-minor", "reject", "noise", "en", "PromptHub", "rss", "T2", false, "Prompt marketplace adds paid collections", "The site now lets creators sell prompt packs.", "Small marketplace update."],
  ["sel-100", "reject-minor", "reject", "minor", "en", "Startup Wire", "rss", "T2", false, "Small AI meeting-notes startup raises $1.5M", "A five-person meeting-notes startup raised a small pre-seed round.", "Below significance threshold."],
  ["sel-101", "reject-minor", "reject", "noise", "en", "Gaming Daily", "rss", "T2", false, "We tried the new AI toaster", "A hands-on with a toaster that uses AI to detect doneness.", "Novelty gadget."],
  ["sel-102", "reject-minor", "reject", "noise", "en", "Audio Blog", "rss", "T2", false, "Podcast interview with an AI researcher", "A 45-minute interview about the researcher's career path.", "Promotional interview, no news."],
  ["sel-103", "reject-minor", "reject", "noise", "zh", "产品笔记", "rss", "T2", false, "AI 浏览器插件新增深色模式", "某小众浏览器插件新增深色主题。", "微小更新。"],
  ["sel-104", "reject-minor", "reject", "minor", "en", "Peripheral News", "rss", "T2", false, "AI mousepad with built-in assistant ships", "A desk accessory integrates a tiny voice assistant.", "Novelty hardware."],
  ["sel-105", "reject-minor", "reject", "noise", "en", "Marketing Daily", "rss", "T2", false, "AI copywriting tools for small business", "A comparison of low-end copywriting apps.", "Generic comparison."],
  ["sel-106", "ai-products", "either", "minor-product", "en", "Anthropic", "rss", "T1", true, "Claude adds project pinning and search", "Projects can now be pinned to the sidebar and searched by name.", "Minor product update; selection depends on threshold."],
  ["sel-107", "ai-products", "either", "limit", "en", "OpenAI", "rss", "T1", true, "OpenAI raises API rate limits for Tier 3", "Tier 3 developers now get 50% higher rate limits at no extra cost.", "Developer-relevant but not a headline."],
  ["sel-108", "ai-products", "either", "platform", "en", "Cursor", "rss", "T1", true, "Cursor adds Windows ARM support", "Cursor now runs natively on Windows ARM devices.", "Platform availability change."],
  ["sel-109", "paper", "either", "research", "en", "arXiv", "rss", "T1", true, "Paper: small improvement in 4-bit quantization", "The paper proposes a new activation scaling method that improves 4-bit quantization by 1.2 points.", "Incremental research result."],
  ["sel-110", "opinion", "either", "opinion", "en", "Sequoia Blog", "rss", "T1_5", false, "The AI capex cycle in three charts", "A venture investor argues that data center spending still has room to grow.", "Notable investor essay."],
  ["sel-111", "paper", "either", "benchmark", "en", "Eval News", "rss", "T2", false, "MMLU-Pro refresh adds 500 new questions", "The benchmark received an update with 500 new questions.", "Benchmark maintenance update."],
  ["sel-112", "industry", "either", "funding", "en", "TechCrunch", "rss", "T2", false, "AI coding startup raises $20M seed", "A young AI coding startup raised a $20 million seed round.", "Early-stage funding."],
  ["sel-113", "ai-products", "either", "pricing", "en", "Cloud News", "rss", "T2", false, "Cloud provider cuts GPU prices by 5%", "A regional cloud provider lowered H100 prices by 5%.", "Small price change."],
  ["sel-114", "ai-products", "either", "release", "en", "GitHub", "rss", "T1", true, "Open-source RAG library releases version 2.0", "The library adds hybrid search and pluggable rerankers.", "Open-source update with moderate reach."],
  ["sel-115", "industry", "either", "partnership", "en", "University News", "rss", "T1", true, "OpenAI partners with university on AI safety research", "The partnership funds two research positions in AI safety.", "Small academic partnership."],
  ["sel-116", "paper", "either", "release", "en", "Meta AI", "rss", "T1", true, "Meta releases new safety evaluation dataset", "Meta published a dataset of 20,000 safety prompts for evaluation.", "Useful dataset release."],
  ["sel-117", "ai-products", "either", "platform", "en", "Google", "rss", "T1", true, "Google adds Python SDK to Gemini API", "The Gemini API now has an official Python client library.", "Developer convenience update."],
  ["sel-118", "industry", "either", "report", "en", "Dev Survey", "rss", "T2", false, "Survey: 40% of developers use AI agents at work", "An industry survey of 3,000 developers found 40% use AI agents weekly.", "Industry survey."],
  ["sel-119", "industry", "either", "report", "en", "Jobs Board", "rss", "T2", false, "AI job postings grow 20% quarter over quarter", "A job board reports a 20% increase in AI-related postings.", "Labor-market data."],
  ["sel-120", "ai-products", "either", "minor", "zh", "Kimi 更新日志", "rss", "T1", true, "Kimi 单文件上传上限提升到 200MB", "Kimi 将单文件上传上限从 100MB 提升到 200MB。", "小幅产品调整。"],
];

const selection = selectionRows.map((row, index) => {
  const [caseId, category, decision, stratum, lang, source, kind, tier, firstParty, title, body, reason] = row;
  const day = 10 + (index % 20);
  const hour = 8 + (index % 10);
  let material;
  if (lang === "zh") {
    material = {
      title,
      originalTitle: null,
      publishedAt: `2026-11-${String(day).padStart(2, "0")}T${String(hour).padStart(2, "0")}:15:00+08:00`,
      sourceName: source,
      bodyZh: body,
      bodyOriginal: null,
    };
  } else {
    material = {
      title,
      originalTitle: title,
      publishedAt: `2026-11-${String(day).padStart(2, "0")}T${String(hour).padStart(2, "0")}:15:00+08:00`,
      sourceName: source,
      bodyZh: null,
      bodyOriginal: body,
    };
  }
  return {
    caseId,
    material,
    sourceFacts: {
      sourceKind: kind,
      sourceTier: tier,
      firstParty,
      language: lang === "zh" ? "zh" : "en",
    },
    samplingContext: { benchmarkSplit: "development", samplingStratum: stratum },
    gold: {
      decision,
      category: decision === "reject" ? null : category,
      reason,
    },
  };
});

// ---------------------------------------------------------------- relations
// [id, goldRelation, stratum, a(title/source/firstParty/at/summary), b(...), reason]
const rel = (title, source, firstParty, at, summary) => ({ title, source, firstParty, publishedAt: at, summary, frame: null });
const relations = [];
let relSeq = 0;
const addRel = (relation, stratum, a, b, reason) => {
  relSeq += 1;
  relations.push({
    caseId: `rel-${String(relSeq).padStart(3, "0")}`,
    a,
    b,
    samplingContext: { benchmarkSplit: "development", samplingStratum: stratum },
    gold: { relation, reason },
  });
};

const occurrenceEvents = [
  ["OpenAI 发布 GPT-5.4，API 降价 40%", "OpenAI 官方博客", "GPT-5.4 发布，上下文 512K，输入价格下调 40%。", "GPT-5.4 正式发布：上下文 512K，API 降价四成", "TechDaily", ["2026-12-01T09:00:00+08:00", "2026-12-01T10:20:00+08:00", "2026-12-01T11:05:00+08:00"]],
  ["Anthropic 发布 Claude Opus 4.5", "Anthropic", "Claude Opus 4.5 面向长程 Agent，SWE-bench 81.2%。", "Claude Opus 4.5 上线 Bedrock，主打长程编码任务", "Cloud Weekly", ["2026-12-02T08:30:00+08:00", "2026-12-02T09:10:00+08:00", "2026-12-02T12:00:00+08:00"]],
  ["Google 发布 Gemini 3 Ultra", "Google DeepMind", "Gemini 3 Ultra 支持 200 万 token 上下文与原生视频理解。", "谷歌 Gemini 3 Ultra 登陆 Vertex AI", "AI Frontier", ["2026-12-03T09:00:00+08:00", "2026-12-03T09:40:00+08:00", "2026-12-03T13:00:00+08:00"]],
  ["DeepSeek 开源 V4 权重", "DeepSeek", "DeepSeek V4 权重与推理代码以 MIT 协议开放。", "DeepSeek V4 开源：671B MoE 权重登陆 Hugging Face", "OpenSource Daily", ["2026-12-04T10:00:00+08:00", "2026-12-04T10:50:00+08:00", "2026-12-04T14:30:00+08:00"]],
  ["阿里开源 Qwen4-235B", "通义千问", "Qwen4-235B 开放权重，原生多模态，Apache 2.0。", "Qwen4-235B 发布：支持图文视频统一输入", "中文 AI 观察", ["2026-12-05T09:00:00+08:00", "2026-12-05T09:45:00+08:00", "2026-12-05T11:30:00+08:00"]],
  ["Anthropic 完成 100 亿美元融资", "Bloomberg", "Anthropic 完成 100 亿美元融资，估值 3500 亿美元。", "Anthropic 新融资落地：估值升至 3500 亿美元", "Reuters", ["2026-12-06T18:00:00+08:00", "2026-12-06T19:15:00+08:00", "2026-12-07T08:00:00+08:00"]],
  ["NVIDIA 发布 Blackwell Ultra", "NVIDIA", "Blackwell Ultra 单机架推理吞吐提升 2.5 倍。", "英伟达发布 Blackwell Ultra，云厂商已开始部署", "Hardware Today", ["2026-12-07T08:00:00+08:00", "2026-12-07T09:30:00+08:00", "2026-12-07T12:10:00+08:00"]],
  ["EU AI Act 高风险条款生效", "Reuters", "欧盟高风险 AI 系统义务正式生效。", "欧盟 AI 法案高风险规则开始执行", "The Guardian", ["2026-12-08T07:00:00+08:00", "2026-12-08T08:10:00+08:00", "2026-12-08T16:00:00+08:00"]],
  ["OpenAI 与 Oracle 签 200 亿美元算力协议", "Reuters", "OpenAI 将在五年内向 Oracle 租用额外云算力。", "OpenAI 扩大 Oracle 算力采购，金额达 200 亿美元", "The Information", ["2026-12-09T21:00:00+08:00", "2026-12-09T21:40:00+08:00", "2026-12-10T09:00:00+08:00"]],
  ["苹果开放端侧基础模型 API", "Apple", "Foundation Models 框架开放 3B 本地模型 API。", "Apple 向开发者开放端侧模型接口", "Developer Weekly", ["2026-12-10T10:00:00+08:00", "2026-12-10T11:20:00+08:00", "2026-12-10T15:00:00+08:00"]],
  ["Meta 开源 Llama Guard 4", "Meta AI", "Llama Guard 4 支持多模态安全分类。", "Meta 发布多模态安全模型 Llama Guard 4", "Safety News", ["2026-12-11T09:00:00+08:00", "2026-12-11T10:00:00+08:00", "2026-12-11T13:30:00+08:00"]],
  ["SWE-bench 2.0 发布", "SWE-bench", "SWE-bench 2.0 新增私有保留集和防污染机制。", "新版 SWE-bench 上线：增加隐藏测试集", "Eval Weekly", ["2026-12-12T08:00:00+08:00", "2026-12-12T09:00:00+08:00", "2026-12-12T12:00:00+08:00"]],
  ["Cloudflare 推出按次抓取付费", "Cloudflare", "Cloudflare 允许内容方对 AI 爬虫按次收费。", "Cloudflare 发布 AI 爬虫付费方案", "Web Infra News", ["2026-12-13T08:30:00+08:00", "2026-12-13T09:30:00+08:00", "2026-12-13T11:00:00+08:00"]],
  ["字节发布豆包 3.0", "字节跳动 Seed", "豆包 3.0 支持 256K 上下文与原生工具调用。", "豆包 3.0 上线火山引擎：上下文升至 256K", "TechChina", ["2026-12-14T10:00:00+08:00", "2026-12-14T11:00:00+08:00", "2026-12-14T14:00:00+08:00"]],
  ["OpenAI 扩大 Stargate 5GW 算力", "OpenAI", "OpenAI 宣布在美国三州新增 5GW 数据中心容量。", "OpenAI Stargate 再扩容：新增 5GW", "Bloomberg", ["2026-12-15T08:00:00+08:00", "2026-12-15T09:20:00+08:00", "2026-12-15T12:30:00+08:00"]],
];
for (const [titleA, sourceA, summaryA, titleB, sourceB, times] of occurrenceEvents) {
  addRel("SAME_OCCURRENCE", "same-release",
    rel(titleA, sourceA, true, times[0], summaryA),
    rel(titleB, sourceB, false, times[1], summaryA), "同一发布/事件的两篇报道。");
  addRel("SAME_OCCURRENCE", "media-copy",
    rel(titleB, sourceB, false, times[1], summaryA),
    rel(`${titleA}：更多细节公布`, "AI Daily", false, times[2], summaryA), "同一事件在数小时内的后续报道，无新增事实。");
}

const storyEvents = [
  ["OpenAI 发布 GPT-5.4", "OpenAI", "GPT-5.4 发布。", "AWS Bedrock 上架 GPT-5.4", "AWS", ["2026-12-01T09:00:00+08:00", "2026-12-04T10:00:00+08:00", "GPT-5.4 在发布三天后登陆 Bedrock。"]],
  ["Anthropic 发布 Claude Opus 4.5", "Anthropic", "Claude Opus 4.5 发布。", "Claude Opus 4.5 价格下调 25%", "Anthropic", ["2026-12-02T08:30:00+08:00", "2026-12-09T08:30:00+08:00", "同一模型发布一周后宣布降价。"]],
  ["DeepSeek 开源 V4", "DeepSeek", "DeepSeek V4 开源。", "DeepSeek V4 安全补丁修复提示注入漏洞", "DeepSeek", ["2026-12-04T10:00:00+08:00", "2026-12-08T10:00:00+08:00", "同一开源项目的后续安全更新。"]],
  ["Anthropic 完成 100 亿美元融资", "Bloomberg", "Anthropic 完成 100 亿美元融资。", "欧盟就 Anthropic 新融资展开反垄断问询", "Reuters", ["2026-12-06T18:00:00+08:00", "2026-12-12T18:00:00+08:00", "融资后的监管进展。"]],
  ["NVIDIA 发布 Blackwell Ultra", "NVIDIA", "Blackwell Ultra 发布。", "Blackwell Ultra 出货延期至明年一季度", "The Information", ["2026-12-07T08:00:00+08:00", "2026-12-14T08:00:00+08:00", "同一硬件产品的后续供应消息。"]],
  ["EU AI Act 高风险条款生效", "Reuters", "欧盟高风险 AI 规则生效。", "欧盟发布 AI Act 高风险系统合规指南", "European Commission", ["2026-12-08T07:00:00+08:00", "2026-12-15T09:00:00+08:00", "同一法规的配套指南。"]],
  ["OpenAI 与 Oracle 签 200 亿美元算力协议", "Reuters", "OpenAI 与 Oracle 签算力协议。", "Oracle 追加 50 亿美元 AI 资本开支", "Oracle", ["2026-12-09T21:00:00+08:00", "2026-12-16T21:00:00+08:00", "同一合作协议带来的后续投资。"]],
  ["苹果开放端侧基础模型 API", "Apple", "Apple 开放端侧模型 API。", "iOS 18.4 测试版上线第三方端侧模型接入", "Apple", ["2026-12-10T10:00:00+08:00", "2026-12-17T10:00:00+08:00", "同一能力的开发者测试版落地。"]],
  ["Meta 开源 Llama Guard 4", "Meta AI", "Llama Guard 4 开源。", "Hugging Face 为 Llama Guard 4 增加推理端点", "Hugging Face", ["2026-12-11T09:00:00+08:00", "2026-12-14T09:00:00+08:00", "同一模型的生态跟进。"]],
  ["SWE-bench 2.0 发布", "SWE-bench", "SWE-bench 2.0 发布。", "SWE-bench 2.0 榜首模型刷新纪录", "Eval Weekly", ["2026-12-12T08:00:00+08:00", "2026-12-18T08:00:00+08:00", "同一榜单的后续成绩。"]],
  ["Cloudflare 推出按次抓取付费", "Cloudflare", "Cloudflare 发布按次付费抓取。", "Cloudflare 公布首批接入按次付费的出版商", "Cloudflare", ["2026-12-13T08:30:00+08:00", "2026-12-18T08:30:00+08:00", "同一项目的后续名单。"]],
  ["字节发布豆包 3.0", "字节跳动 Seed", "豆包 3.0 发布。", "豆包 3.0 开源 7B 蒸馏版本", "字节跳动 Seed", ["2026-12-14T10:00:00+08:00", "2026-12-19T10:00:00+08:00", "同一模型的后续开源版本。"]],
  ["OpenAI 扩大 Stargate 5GW 算力", "OpenAI", "OpenAI 新增 5GW 数据中心容量。", "得州批准 Stargate 新园区供电方案", "Reuters", ["2026-12-15T08:00:00+08:00", "2026-12-21T08:00:00+08:00", "同一项目的审批进展。"]],
  ["NVIDIA 营收指引超预期", "Financial Times", "NVIDIA 指引 780 亿美元季度营收。", "NVIDIA 宣布 1 拆 10 拆股", "NVIDIA", ["2026-12-16T08:00:00+08:00", "2026-12-20T08:00:00+08:00", "同一财报周期后的资本动作。"]],
  ["OpenAI 发布 GPT-5.4", "OpenAI", "GPT-5.4 发布。", "GPT-5.4 在 LMSYS 榜单登顶", "LMSYS", ["2026-12-01T09:00:00+08:00", "2026-12-03T09:00:00+08:00", "同一模型发布后的第三方评测。"]],
];
for (const [titleA, sourceA, summaryA, titleB, sourceB, times, reason] of storyEvents) {
  const followUpReason = times[2];
  const later = new Date(new Date(times[1]).getTime() + 24 * 3600_000).toISOString();
  addRel("SAME_STORY", "follow-up",
    rel(titleA, sourceA, true, times[0], summaryA),
    rel(titleB, sourceB, false, times[1], summaryA), followUpReason);
  addRel("SAME_STORY", "follow-up-long",
    rel(titleA, sourceA, true, times[0], summaryA),
    rel(`${titleB}：官方补充说明`, sourceB, false, later, summaryA), followUpReason);
}

const unrelated = [
  ["OpenAI 发布 GPT-5.4", "OpenAI", "GPT-5.4 发布。", "OpenAI 任命新任首席财务官", "Reuters", "同一公司但不同事件：模型发布与人事任命。"],
  ["Anthropic 发布 Claude Opus 4.5", "Anthropic", "Claude Opus 4.5 发布。", "Anthropic 在东京开设新办公室", "TechCrunch", "同一公司但不同事件。"],
  ["Google 发布 Gemini 3 Ultra", "Google DeepMind", "Gemini 3 Ultra 发布。", "美国司法部公布 Google 搜索反垄断整改方案", "The Verge", "同一公司但不同业务事件。"],
  ["DeepSeek 开源 V4", "DeepSeek", "DeepSeek V4 开源。", "DeepSeek 招聘多模态研究员", "招聘信息", "同一公司但不同事件。"],
  ["阿里开源 Qwen4-235B", "通义千问", "Qwen4-235B 开源。", "阿里云在印尼新建数据中心", "阿里云", "同一公司但不同业务。"],
  ["NVIDIA 发布 Blackwell Ultra", "NVIDIA", "Blackwell Ultra 发布。", "NVIDIA 发布开源安全模型", "NVIDIA", "同一公司的硬件与安全模型，无关。"],
  ["Meta 开源 Llama Guard 4", "Meta AI", "Llama Guard 4 开源。", "Meta 发布季度财报", "Bloomberg", "不同事件。"],
  ["苹果开放端侧基础模型 API", "Apple", "Apple 开放端侧模型 API。", "Apple 发布新款 iPad", "Apple", "不同产品线。"],
  ["字节发布豆包 3.0", "字节跳动 Seed", "豆包 3.0 发布。", "字节跳动收购一家游戏工作室", "TechChina", "不同业务。"],
  ["腾讯混元开源 3D 模型", "腾讯混元", "Hunyuan3D-3.0 开源。", "腾讯发布三季度财报", "财新", "不同事件。"],
  ["百度开源 ERNIE 6", "百度", "ERNIE 6 开源。", "百度自动驾驶出租车进入新城市", "百度", "不同业务。"],
  ["OpenAI 与 Oracle 签算力协议", "Reuters", "OpenAI 与 Oracle 签 200 亿美元协议。", "Oracle 发布新数据库版本", "Oracle", "不同事件。"],
  ["Anthropic 完成 100 亿美元融资", "Bloomberg", "Anthropic 完成 100 亿美元融资。", "Mistral 完成 20 亿欧元融资", "TechCrunch", "不同公司的各自融资。"],
  ["EU AI Act 高风险条款生效", "Reuters", "欧盟高风险 AI 规则生效。", "加州通过 AI 透明度法案", "CalMatters", "不同司法辖区的不同法规。"],
  ["OpenAI 扩大 Stargate 5GW 算力", "OpenAI", "OpenAI 新增 5GW 数据中心容量。", "OpenAI Stargate 阿联酋园区开工", "Reuters", "不同项目，不同地区。"],
  ["SWE-bench 2.0 发布", "SWE-bench", "SWE-bench 2.0 发布。", "新论文提出代码检索新方法", "arXiv", "不同研究主题。"],
  ["Google DeepMind 论文：测试时训练", "arXiv", "测试时训练扩展到 100B。", "MIT 论文：MoE 路由崩溃", "arXiv", "不同研究主题。"],
  ["OpenAI 发布 GPT-5.4", "OpenAI", "GPT-5.4 发布。", "Claude Opus 4.5 发布", "Anthropic", "不同公司的不同发布。"],
  ["Gemini 3 Ultra 发布", "Google", "Gemini 3 Ultra 发布。", "Llama 5 发布", "Meta AI", "不同公司的不同发布。"],
  ["DeepSeek V4 开源", "DeepSeek", "DeepSeek V4 开源。", "Qwen4 开源", "通义千问", "不同公司的不同发布。"],
  ["Kimi K3 发布", "Moonshot AI", "Kimi K3 发布。", "GLM-6 开源", "智谱 AI", "不同公司的不同发布。"],
  ["Cursor 3.0 发布", "Cursor", "Cursor 3.0 发布。", "GitHub Copilot 代码审查 GA", "GitHub", "不同产品。"],
  ["vLLM 1.0 发布", "vLLM", "vLLM 1.0 支持 DeepSeek V4。", "Ollama 支持分布式推理", "Ollama", "不同工具。"],
  ["Anthropic 发布 Claude for Financial Services", "Anthropic", "Claude 金融服务版发布。", "OpenAI 发布教育版", "OpenAI", "不同公司的不同产品。"],
  ["Cloudflare 推出按次抓取付费", "Cloudflare", "Cloudflare 发布按次付费抓取。", "Hugging Face 发布评测榜单", "Hugging Face", "不同平台的不同发布。"],
  ["AI 安全峰会公布议程", "Policy Daily", "峰会公布议程。", "AI 安全研究员发布新基准", "arXiv", "不同事件。"],
  ["某 AI 芯片公司 IPO", "Bloomberg", "芯片公司提交 IPO 申请。", "某 AI 应用公司裁员", "TechCrunch", "不同公司的不同事件。"],
  ["SWE-bench 2.0 榜首刷新", "Eval Weekly", "新模型登顶 SWE-bench 2.0。", "MMLU-Pro 新增题目", "Eval News", "不同榜单。"],
  ["得州批准 AI 数据中心供电", "Reuters", "得州批准供电方案。", "爱尔兰数据中心暂停并网", "Irish Times", "不同地区的不同审批。"],
  ["NVIDIA 发布 Blackwell Ultra", "NVIDIA", "Blackwell Ultra 发布。", "AMD 发布新一代 AI 加速卡", "AMD", "不同公司的硬件发布。"],
];
for (const [titleA, sourceA, summaryA, titleB, sourceB, reason] of unrelated) {
  addRel("UNRELATED", "different-topic",
    rel(titleA, sourceA, true, "2026-12-05T09:00:00+08:00", summaryA),
    rel(titleB, sourceB, false, "2026-12-06T09:00:00+08:00", summaryA), reason);
}

const roundups = [
  ["本周 AI 大事件：OpenAI 发布 GPT-5.4、Anthropic 融资", "AI 周报", ["OpenAI 发布 GPT-5.4，API 降价 40%", "OpenAI", "GPT-5.4 发布。"]],
  ["本周 AI 大事件：OpenAI 发布 GPT-5.4、Anthropic 融资", "AI 周报", ["Anthropic 完成 100 亿美元融资", "Bloomberg", "Anthropic 完成 100 亿美元融资。"]],
  ["本周 AI 大事件：OpenAI 发布 GPT-5.4、Anthropic 融资", "AI 周报", ["NVIDIA 发布 Blackwell Ultra", "NVIDIA", "Blackwell Ultra 发布。"]],
  ["Weekly AI roundup: five launches you missed", "AI Weekly", ["Google 发布 Gemini 3 Ultra", "Google DeepMind", "Gemini 3 Ultra 发布。"]],
  ["Weekly AI roundup: five launches you missed", "AI Weekly", ["DeepSeek 开源 V4 权重", "DeepSeek", "DeepSeek V4 开源。"]],
  ["Weekly AI roundup: five launches you missed", "AI Weekly", ["Meta 开源 Llama Guard 4", "Meta AI", "Llama Guard 4 开源。"]],
  ["Everything announced at OpenAI DevDay", "The Verge", ["ChatGPT adds long-running background agent tasks", "OpenAI", "ChatGPT 推出后台长任务。"], "en"],
  ["Everything announced at OpenAI DevDay", "The Verge", ["OpenAI raises API rate limits for Tier 3", "OpenAI", "Tier 3 限额提升。"], "en"],
  ["Everything announced at OpenAI DevDay", "The Verge", ["Reliable structured outputs with evals and retries", "OpenAI Cookbook", "结构化输出实践指南。"], "en"],
  ["Top 10 AI model releases of November 2026", "Model Watch", ["OpenAI 发布 GPT-5.4，API 降价 40%", "OpenAI", "GPT-5.4 发布。"]],
  ["Top 10 AI model releases of November 2026", "Model Watch", ["阿里开源 Qwen4-235B", "通义千问", "Qwen4-235B 开源。"]],
  ["Top 10 AI model releases of November 2026", "Model Watch", ["Mistral releases Large 3 and its weights", "Mistral AI", "Mistral Large 3 发布。"], "en"],
  ["AI funding roundup: 12 deals this week", "Deal Flow", ["Anthropic 完成 100 亿美元融资", "Bloomberg", "Anthropic 完成 100 亿美元融资。"]],
  ["AI funding roundup: 12 deals this week", "Deal Flow", ["Mira Murati's Thinking Machines raises $5B", "TechCrunch", "Thinking Machines 融资 50 亿美元。"], "en"],
  ["AI funding roundup: 12 deals this week", "Deal Flow", ["AI coding startup raises $20M seed", "TechCrunch", "AI 编码初创种子轮融资。"], "en"],
  ["This week in open-source AI", "OpenSource Daily", ["DeepSeek 开源 V4 权重", "DeepSeek", "DeepSeek V4 开源。"]],
  ["This week in open-source AI", "OpenSource Daily", ["智谱发布 GLM-6 开源模型", "智谱 AI", "GLM-6 开源。"]],
  ["This week in open-source AI", "OpenSource Daily", ["Open-source RAG library releases version 2.0", "GitHub", "RAG 库 2.0 发布。"], "en"],
  ["周末阅读：本周最值得关注的 8 个 AI 事件", "少数派", ["字节发布豆包 3.0", "字节跳动 Seed", "豆包 3.0 发布。"]],
  ["周末阅读：本周最值得关注的 8 个 AI 事件", "少数派", ["百度开源文心 ERNIE 6 权重", "百度", "ERNIE 6 开源。"]],
  ["周末阅读：本周最值得关注的 8 个 AI 事件", "少数派", ["阿里云宣布 Qwen API 降价 50%", "阿里云", "Qwen API 降价。"]],
  ["State of AI 2026: what changed this year", "Research Digest", ["OpenAI 发布 GPT-5.4，API 降价 40%", "OpenAI", "GPT-5.4 发布。"], "en"],
  ["State of AI 2026: what changed this year", "Research Digest", ["SWE-bench 2.0 launches with contamination controls", "SWE-bench", "SWE-bench 2.0 发布。"], "en"],
  ["State of AI 2026: what changed this year", "Research Digest", ["Cloudflare launches pay-per-crawl for AI bots", "Cloudflare", "Cloudflare 按次付费抓取。"], "en"],
  ["The biggest AI stories of the week", "Daily Brief", ["Apple opens on-device foundation model API to developers", "Apple", "Apple 开放端侧模型 API。"], "en"],
  ["The biggest AI stories of the week", "Daily Brief", ["GitHub Copilot code review is generally available", "GitHub", "Copilot 代码审查 GA。"], "en"],
  ["The biggest AI stories of the week", "Daily Brief", ["Cloudflare launches pay-per-crawl for AI bots", "Cloudflare", "Cloudflare 按次付费抓取。"], "en"],
  ["国产大模型月度观察：11 月盘点", "中文 AI 观察", ["阿里开源 Qwen4-235B", "通义千问", "Qwen4-235B 开源。"]],
  ["国产大模型月度观察：11 月盘点", "中文 AI 观察", ["月之暗面发布 Kimi K3，主打百万字上下文", "Moonshot AI", "Kimi K3 发布。"]],
  ["国产大模型月度观察：11 月盘点", "中文 AI 观察", ["腾讯混元开源 3D 生成模型 Hunyuan3D-3.0", "腾讯混元", "Hunyuan3D-3.0 开源。"]],
];
for (const [titleA, sourceA, [titleB, sourceB, summaryB], lang] of roundups) {
  const a = lang === "en"
    ? rel(titleA, sourceA, false, "2026-12-18T10:00:00+08:00", "A roundup covering several stories from the week.")
    : rel(titleA, sourceA, false, "2026-12-18T10:00:00+08:00", "汇总本周多个 AI 事件的周报文章。");
  addRel("ROUNDUP", "roundup",
    a,
    rel(titleB, sourceB, false, "2026-12-16T09:00:00+08:00", summaryB),
    "A 为汇总稿，B 为其中收录的单一事件。");
}

// ---------------------------------------------------------------- heat top 20
const at = new Date("2026-12-20T12:00:00+08:00");
const heatSpecs = [
  ["OpenAI 发布 GPT-5.4，API 降价 40%", 11, 1, 20],
  ["Anthropic 发布 Claude Opus 4.5", 9, 2, 16],
  ["DeepSeek 开源 V4 权重", 10, 3, 24],
  ["Google 发布 Gemini 3 Ultra", 8, 1.5, 10],
  ["阿里开源 Qwen4-235B", 7, 4, 18],
  ["NVIDIA 发布 Blackwell Ultra", 8, 2, 12],
  ["OpenAI 扩大 Stargate 5GW 算力", 6, 3, 14],
  ["Anthropic 完成 100 亿美元融资", 7, 5, 26],
  ["字节发布豆包 3.0", 6, 4, 22],
  ["Meta 开源 Llama Guard 4", 5, 7, 20],
  ["苹果开放端侧基础模型 API", 4, 9, 18],
  ["SWE-bench 2.0 发布", 5, 10, 24],
  ["Cloudflare 推出按次抓取付费", 4, 14, 20],
  ["百度开源文心 ERNIE 6 权重", 4, 12, 16],
  ["腾讯混元开源 3D 生成模型 Hunyuan3D-3.0", 3, 16, 18],
  ["月之暗面发布 Kimi K3", 3, 18, 14],
  ["xAI launches Grok 5", 3, 22, 20],
  ["Mistral releases Large 3 and its weights", 3, 26, 16],
  ["智谱发布 GLM-6 开源模型", 2, 20, 18],
  ["OpenAI 与 Oracle 签 200 亿美元算力协议", 2, 34, 12],
];
const heatStories = heatSpecs.map(([title, participantCount, newestHoursAgo, spanHours], index) => {
  const evidence = [];
  for (let i = 0; i < participantCount; i += 1) {
    const hoursAgo = newestHoursAgo + (spanHours * i) / Math.max(1, participantCount - 1);
    const observedAt = new Date(at.getTime() - hoursAgo * 3600_000).toISOString();
    evidence.push({
      sourceId: `golden-src-${String(i + 1).padStart(2, "0")}`,
      sourceName: i === 0 ? "OpenAI 官方博客" : `Golden Source ${String(i + 1).padStart(2, "0")}`,
      participantKey: `participant:${index + 1}:${i + 1}`,
      kind: i === 0 || i === 1 ? "editorial" : "signal",
      tier: i === 0 ? "T1" : i === 1 ? "T1_5" : "T2",
      observedAt,
    });
  }
  return {
    storyId: index + 1,
    publicId: `story-${String(index + 1).padStart(3, "0")}`,
    title,
    evidence,
  };
});
const heatIndex = (heat) => Math.round(heat * 100) / 10;
const computed = heatStories.map((story) => {
  const windowStart = at.getTime() - 48 * 3600_000;
  const prev = at.getTime() - 6 * 3600_000;
  const prevStart = prev - 48 * 3600_000;
  const byParticipant = new Map();
  for (const ev of story.evidence) {
    const t = new Date(ev.observedAt).getTime();
    if (t <= at.getTime() && t > windowStart) {
      const current = byParticipant.get(ev.participantKey) || { lastAt: 0, firstAt: Infinity, editorial: false, sourceId: ev.sourceId };
      current.lastAt = Math.max(current.lastAt, t);
      current.firstAt = Math.min(current.firstAt, t);
      current.editorial = current.editorial || ev.kind === "editorial";
      byParticipant.set(ev.participantKey, current);
    }
  }
  let heat = 0;
  let prevHeat = 0;
  let recent6h = 0;
  for (const p of byParticipant.values()) {
    heat += Math.pow(0.5, (at.getTime() - p.lastAt) / 3600_000 / 24);
    if (p.lastAt <= prev) {
      prevHeat += Math.pow(0.5, (prev - p.lastAt) / 3600_000 / 24);
    }
    if (p.firstAt > prev) recent6h += 1;
  }
  const sourceCount = new Set(story.evidence.filter((e) => new Date(e.observedAt).getTime() > windowStart).map((e) => e.sourceId)).size;
  return {
    ...story,
    expected: {
      heat: heatIndex(heat),
      participantCount: byParticipant.size,
      sourceCount,
      recent6h,
      trendPct: prevHeat > 0 ? Math.round(((heat - prevHeat) / prevHeat) * 1000) / 1000 : null,
    },
  };
});
computed.sort((a, b) => b.expected.heat - a.expected.heat || b.expected.participantCount - a.expected.participantCount || a.storyId - b.storyId);
const heatTop20 = {
  ruleVersion: "heat-v1-48h-halflife24h",
  computedAt: "2026-12-20T12:00:00+08:00",
  windowHours: 48,
  halfLifeHours: 24,
  trendLookbackHours: 6,
  minParticipants: 2,
  notes: "每个独立参与者在一个 48 小时窗口内只计一次，按来源时间指数衰减，半衰期 24 小时；heat 为读者侧 10 分制一位小数。",
  entries: computed.map((Story, index) => ({
    rank: index + 1,
    storyId: Story.storyId,
    publicId: Story.publicId,
    title: Story.title,
    expected: Story.expected,
    evidence: Story.evidence,
  })),
};

// ---------------------------------------------------------------- daily reports
const dailyReports = {
  ruleVersion: "rule-v1",
  notes: "日报窗口为北京时间前一日 08:00 到当日 08:00；同一事件只占一条；7 天内已报事实不重复，只有新事实才跟进；每个信源最多 2 条主文。",
  issues: [
    {
      date: "2026-12-16",
      windowStart: "2026-12-15T08:00:00+08:00",
      windowEnd: "2026-12-16T08:00:00+08:00",
      candidates: [
        { id: "r-1201", storyId: 101, title: "OpenAI 发布 GPT-5.4，API 降价 40%", summary: "GPT-5.4 发布并降价。", sourceId: "openai", sourceName: "OpenAI", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["模型发布"], score: 94, selected: true, publishedAt: "2026-12-15T09:00:00+08:00", factKey: "gpt54-release", newFact: true },
        { id: "r-1202", storyId: 101, title: "GPT-5.4 正式上线，上下文提升至 512K", summary: "媒体报道同一发布。", sourceId: "techdaily", sourceName: "TechDaily", sourceTier: "T2", firstParty: false, category: "ai-models", tags: ["模型发布"], score: 88, selected: true, publishedAt: "2026-12-15T10:30:00+08:00", factKey: "gpt54-release", newFact: true },
        { id: "r-1203", storyId: 102, title: "Anthropic 发布 Claude Opus 4.5", summary: "Claude Opus 4.5 面向长程 Agent。", sourceId: "anthropic", sourceName: "Anthropic", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["模型发布"], score: 91, selected: true, publishedAt: "2026-12-15T11:00:00+08:00", factKey: "opus45-release", newFact: true },
        { id: "r-1204", storyId: 103, title: "DeepSeek 开源 V4 权重", summary: "DeepSeek V4 以 MIT 协议开放。", sourceId: "deepseek", sourceName: "DeepSeek", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["开源/仓库"], score: 90, selected: true, publishedAt: "2026-12-15T12:00:00+08:00", factKey: "deepseek-v4", newFact: true },
        { id: "r-1205", storyId: 104, title: "EU AI Act 高风险条款生效", summary: "高风险 AI 义务正式生效。", sourceId: "reuters", sourceName: "Reuters", sourceTier: "T2", firstParty: false, category: "industry", tags: ["政策/监管"], score: 85, selected: true, publishedAt: "2026-12-15T14:00:00+08:00", factKey: "eu-ai-act", newFact: true },
        { id: "r-1206", storyId: 105, title: "OpenAI 发布 GPT-5.4 发布会实录", summary: "发布会实录。", sourceId: "openai", sourceName: "OpenAI", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["模型发布"], score: 70, selected: true, publishedAt: "2026-12-15T16:00:00+08:00", factKey: "gpt54-release", newFact: false },
        { id: "r-1207", storyId: 106, title: "ChatGPT 修复设置页错别字", summary: "小型修复。", sourceId: "openai", sourceName: "OpenAI", sourceTier: "T1", firstParty: true, category: "ai-products", tags: ["产品更新"], score: 20, selected: false, publishedAt: "2026-12-15T17:00:00+08:00", factKey: "typo", newFact: true },
      ],
      expected: {
        leadItemId: "r-1201",
        mainEntryIds: ["r-1201", "r-1203", "r-1204", "r-1205"],
        flashEntryIds: [],
        highlights: ["r-1203", "r-1204", "r-1205"],
        sectionKeys: ["ai-models", "industry"],
        followUpStoryIds: [],
        repeatsSuppressed: 2,
      },
    },
    {
      date: "2026-12-17",
      windowStart: "2026-12-16T08:00:00+08:00",
      windowEnd: "2026-12-17T08:00:00+08:00",
      candidates: [
        { id: "r-1208", storyId: 107, title: "NVIDIA 发布 Blackwell Ultra", summary: "Blackwell Ultra 发布。", sourceId: "nvidia", sourceName: "NVIDIA", sourceTier: "T1", firstParty: true, category: "ai-products", tags: ["产品更新"], score: 92, selected: true, publishedAt: "2026-12-16T09:00:00+08:00", factKey: "blackwell-ultra", newFact: true },
        { id: "r-1209", storyId: 108, title: "NVIDIA Blackwell Ultra 规格披露", summary: "同一发布规格。", sourceId: "hardware", sourceName: "Hardware Today", sourceTier: "T2", firstParty: false, category: "ai-products", tags: ["产品更新"], score: 82, selected: true, publishedAt: "2026-12-16T10:00:00+08:00", factKey: "blackwell-ultra", newFact: true },
        { id: "r-1210", storyId: 109, title: "Apple 开放端侧基础模型 API", summary: "Apple 开放端侧模型 API。", sourceId: "apple", sourceName: "Apple", sourceTier: "T1", firstParty: true, category: "ai-products", tags: ["产品更新"], score: 89, selected: true, publishedAt: "2026-12-16T11:00:00+08:00", factKey: "apple-fm", newFact: true },
        { id: "r-1211", storyId: 110, title: "Meta 开源 Llama Guard 4", summary: "Llama Guard 4 开源。", sourceId: "meta", sourceName: "Meta AI", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["模型发布"], score: 87, selected: true, publishedAt: "2026-12-16T12:00:00+08:00", factKey: "guard4", newFact: true },
        { id: "r-1212", storyId: 111, title: "Cloudflare 推出按次抓取付费", summary: "Cloudflare 允许对 AI 爬虫按次收费。", sourceId: "cloudflare", sourceName: "Cloudflare", sourceTier: "T1", firstParty: true, category: "ai-products", tags: ["产品更新"], score: 86, selected: true, publishedAt: "2026-12-16T13:00:00+08:00", factKey: "paycrawl", newFact: true },
        { id: "r-1213", storyId: 112, title: "SWE-bench 2.0 发布", summary: "SWE-bench 2.0 增加隐藏测试集。", sourceId: "swebench", sourceName: "SWE-bench", sourceTier: "T2", firstParty: false, category: "paper", tags: ["评测/基准"], score: 84, selected: true, publishedAt: "2026-12-16T14:00:00+08:00", factKey: "swebench2", newFact: true },
        { id: "r-1214", storyId: 113, title: "Cloudflare 推出按次抓取付费（转载）", summary: "转载同一消息。", sourceId: "cloudflare", sourceName: "Cloudflare", sourceTier: "T1", firstParty: true, category: "ai-products", tags: ["产品更新"], score: 60, selected: true, publishedAt: "2026-12-16T15:00:00+08:00", factKey: "paycrawl", newFact: true },
      ],
      expected: {
        leadItemId: "r-1208",
        mainEntryIds: ["r-1208", "r-1210", "r-1211", "r-1212", "r-1213", "r-1209"],
        flashEntryIds: [],
        highlights: ["r-1210", "r-1211", "r-1212"],
        sectionKeys: ["ai-models", "ai-products", "paper"],
        followUpStoryIds: [],
        repeatsSuppressed: 2,
      },
    },
    {
      date: "2026-12-18",
      windowStart: "2026-12-17T08:00:00+08:00",
      windowEnd: "2026-12-18T08:00:00+08:00",
      candidates: [
        { id: "r-1215", storyId: 107, title: "NVIDIA Blackwell Ultra 出货延期", summary: "Blackwell Ultra 出货延至明年一季度。", sourceId: "theinformation", sourceName: "The Information", sourceTier: "T2", firstParty: false, category: "industry", tags: ["行业动态"], score: 88, selected: true, publishedAt: "2026-12-17T09:00:00+08:00", factKey: "blackwell-delay", newFact: true, followUpOf: "r-1208" },
        { id: "r-1216", storyId: 114, title: "字节发布豆包 3.0", summary: "豆包 3.0 支持 256K 上下文。", sourceId: "bytedance", sourceName: "字节跳动 Seed", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["模型发布"], score: 93, selected: true, publishedAt: "2026-12-17T10:00:00+08:00", factKey: "doubao3", newFact: true },
        { id: "r-1217", storyId: 115, title: "OpenAI 扩大 Stargate 5GW 算力", summary: "OpenAI 新增 5GW 数据中心容量。", sourceId: "openai", sourceName: "OpenAI", sourceTier: "T1", firstParty: true, category: "industry", tags: ["行业动态"], score: 90, selected: true, publishedAt: "2026-12-17T11:00:00+08:00", factKey: "stargate-5gw", newFact: true },
        { id: "r-1218", storyId: 116, title: "OpenAI 发布 GPT-5.4（重复报道）", summary: "重复 12-16 已报事实。", sourceId: "techdaily", sourceName: "TechDaily", sourceTier: "T2", firstParty: false, category: "ai-models", tags: ["模型发布"], score: 80, selected: true, publishedAt: "2026-12-17T12:00:00+08:00", factKey: "gpt54-release", newFact: false },
        { id: "r-1219", storyId: 117, title: "阿里开源 Qwen4-235B", summary: "Qwen4-235B 开源。", sourceId: "qwen", sourceName: "通义千问", sourceTier: "T1", firstParty: true, category: "ai-models", tags: ["模型发布"], score: 88, selected: true, publishedAt: "2026-12-17T13:00:00+08:00", factKey: "qwen4", newFact: true },
        { id: "r-1220", storyId: 118, title: "OpenAI 任命新任首席财务官", summary: "OpenAI 宣布新任 CFO。", sourceId: "reuters", sourceName: "Reuters", sourceTier: "T2", firstParty: false, category: "industry", tags: ["行业动态"], score: 82, selected: true, publishedAt: "2026-12-17T14:00:00+08:00", factKey: "openai-cfo", newFact: true },
      ],
      expected: {
        leadItemId: "r-1216",
        mainEntryIds: ["r-1216", "r-1217", "r-1215", "r-1219", "r-1220"],
        flashEntryIds: [],
        highlights: ["r-1217", "r-1215", "r-1219"],
        sectionKeys: ["ai-models", "industry"],
        followUpStoryIds: [107],
        repeatsSuppressed: 1,
      },
    },
    {
      date: "2026-12-19",
      windowStart: "2026-12-18T08:00:00+08:00",
      windowEnd: "2026-12-19T08:00:00+08:00",
      candidates: [],
      expected: {
        emptyDay: true,
        leadTitle: "今日安静，无大事发生",
        mainEntryIds: [],
        flashEntryIds: [],
        highlights: [],
        sectionKeys: [],
        followUpStoryIds: [],
        repeatsSuppressed: 0,
      },
    },
  ],
};

// ---------------------------------------------------------------- public outlets
const publicOutlets = {
  notes: "每个主要公开路由至少一条样本；pathAIHOT 与 pathJava 是同一语义路由在两套系统中的路径。",
  fixtures: [
    { id: "outlet-01", name: "v1 items selected", method: "GET", pathAIHOT: "/api/v1/items?mode=selected&limit=20", pathJava: "/api/hotspot/v1/items?mode=selected&limit=20", expect: { status: 200, contentType: "application/json", bodyKeys: ["items"], sort: "timeline desc", pagination: "cursor", cacheControl: true, etag: true, notModifiedOnIfNoneMatch: true } },
    { id: "outlet-02", name: "v1 items all", method: "GET", pathAIHOT: "/api/v1/items?mode=all&window=24h&by=published&limit=30", pathJava: "/api/hotspot/v1/items?mode=all&window=24h&by=published&limit=30", expect: { status: 200, contentType: "application/json", bodyKeys: ["items"], sort: "published desc", pagination: "cursor", cacheControl: true, etag: true } },
    { id: "outlet-03", name: "v1 hot topics", method: "GET", pathAIHOT: "/api/v1/hot-topics", pathJava: "/api/hotspot/v1/hot-topics", expect: { status: 200, contentType: "application/json", bodyKeys: ["schemaVersion", "items"], cacheControl: true, etag: true } },
    { id: "outlet-04", name: "v1 story detail", method: "GET", pathAIHOT: "/api/v1/stories/story-001", pathJava: "/api/hotspot/v1/stories/story-001", expect: { status: 200, contentType: "application/json", bodyKeys: ["schemaVersion", "story"], cacheControl: true, etag: true } },
    { id: "outlet-05", name: "v1 story alias redirect", method: "GET", pathAIHOT: "/api/v1/stories/story-alias-001", pathJava: "/api/hotspot/v1/stories/story-alias-001", expect: { status: 308, locationHeader: true } },
    { id: "outlet-06", name: "v1 daily latest", method: "GET", pathAIHOT: "/api/v1/dailies/latest", pathJava: "/api/hotspot/v1/dailies/latest", expect: { status: 200, contentType: "application/json", bodyKeys: ["schemaVersion", "report"], cacheControl: true, etag: true } },
    { id: "outlet-07", name: "v1 daily by date", method: "GET", pathAIHOT: "/api/v1/dailies/2026-12-18", pathJava: "/api/hotspot/v1/dailies/2026-12-18", expect: { status: 200, contentType: "application/json", bodyKeys: ["schemaVersion", "report"], cacheControl: true, etag: true } },
    { id: "outlet-08", name: "v1 weekly latest", method: "GET", pathAIHOT: "/api/v1/weeklies/latest", pathJava: "/api/hotspot/v1/weeklies/latest", expect: { status: 200, contentType: "application/json", bodyKeys: ["schemaVersion", "report"], cacheControl: true, etag: true } },
    { id: "outlet-09", name: "v1 monthly latest", method: "GET", pathAIHOT: "/api/v1/monthlies/latest", pathJava: "/api/hotspot/v1/monthlies/latest", expect: { status: 200, contentType: "application/json", bodyKeys: ["schemaVersion", "report"], cacheControl: true, etag: true } },
    { id: "outlet-10", name: "site meta", method: "GET", pathAIHOT: "/api/site/meta", pathJava: "/api/hotspot/site/meta", expect: { status: 200, contentType: "application/json", bodyKeys: ["siteName", "categories"], cacheControl: true } },
    { id: "outlet-11", name: "site item detail", method: "GET", pathAIHOT: "/api/site/items/item-001", pathJava: "/api/hotspot/site/items/item-001", expect: { status: 200, contentType: "application/json", bodyKeys: ["item", "bodyMode"], cacheControl: true } },
    { id: "outlet-12", name: "site availability", method: "GET", pathAIHOT: "/api/site/items/availability?ids=item-001,item-withdrawn", pathJava: "/api/hotspot/site/items/availability?ids=item-001,item-withdrawn", expect: { status: 200, contentType: "application/json", bodyKeys: ["items"], withdrawnVisibility: "hidden" } },
    { id: "outlet-13", name: "site withdrawn item", method: "GET", pathAIHOT: "/api/site/items/item-withdrawn", pathJava: "/api/hotspot/site/items/item-withdrawn", expect: { status: 404, withdrawnConsistent: true } },
    { id: "outlet-14", name: "rss selected feed", method: "GET", pathAIHOT: "/feed.xml", pathJava: "/api/hotspot/feed.xml", expect: { status: 200, contentType: "application/rss+xml", bodyContains: ["<rss", "<item", "<guid"], cacheControl: true } },
    { id: "outlet-15", name: "rss full feed", method: "GET", pathAIHOT: "/feed/full.xml", pathJava: "/api/hotspot/feed/full.xml", expect: { status: 200, contentType: "application/rss+xml", bodyContains: ["<rss", "<item"], cacheControl: true } },
    { id: "outlet-16", name: "rss daily feed", method: "GET", pathAIHOT: "/feed/daily.xml", pathJava: "/api/hotspot/feed/daily.xml", expect: { status: 200, contentType: "application/rss+xml", bodyContains: ["<rss", "<item"], cacheControl: true } },
    { id: "outlet-17", name: "agent guide markdown", method: "GET", pathAIHOT: "/api/v1/agent", pathJava: "/api/hotspot/v1/agent", expect: { status: 200, contentType: "text/markdown", bodyContains: ["#"], cacheControl: true } },
    { id: "outlet-18", name: "agent hot markdown", method: "GET", pathAIHOT: "/api/v1/agent/hot?limit=10", pathJava: "/api/hotspot/v1/agent/hot?limit=10", expect: { status: 200, contentType: "text/markdown", bodyContains: ["#"], cacheControl: true, etag: true } },
    { id: "outlet-19", name: "agent search markdown", method: "GET", pathAIHOT: "/api/v1/agent/search?q=GPT-5.4", pathJava: "/api/hotspot/v1/agent/search?q=GPT-5.4", expect: { status: 200, contentType: "text/markdown", bodyContains: ["GPT-5.4"], cacheControl: true } },
    { id: "outlet-20", name: "mcp initialize and tools/list", method: "POST", pathAIHOT: "/api/mcp", pathJava: "/api/hotspot/mcp", requestBody: { jsonrpc: "2.0", id: 1, method: "tools/list" }, expect: { status: 200, contentType: "application/json", bodyKeys: ["result.tools"], allowedHostCheck: true, originCheck: true, cacheControl: "no-store" } },
    { id: "outlet-21", name: "sitemap", method: "GET", pathAIHOT: "/sitemap.xml", pathJava: "/api/hotspot/sitemap.xml", expect: { status: 200, contentType: "application/xml", bodyContains: ["<urlset", "<loc>"] } },
    { id: "outlet-22", name: "llms.txt", method: "GET", pathAIHOT: "/llms.txt", pathJava: "/api/hotspot/llms.txt", expect: { status: 200, contentType: "text/plain", bodyContains: ["http"] } },
    { id: "outlet-23", name: "openapi-v1.json", method: "GET", pathAIHOT: "/openapi-v1.json", pathJava: "/api/hotspot/openapi-v1.json", expect: { status: 200, contentType: "application/json", bodyKeys: ["openapi", "paths"] } },
    { id: "outlet-24", name: "public read model isolation", method: "GET", pathAIHOT: "/api/v1/items?mode=selected&limit=5", pathJava: "/api/hotspot/v1/items?mode=selected&limit=5", expect: { status: 200, zeroModelCalls: true, cacheControl: true } },
  ],
};

// ---------------------------------------------------------------- manifest + write
const selectionCounts = selection.reduce((acc, row) => {
  acc[row.gold.decision] = (acc[row.gold.decision] || 0) + 1;
  return acc;
}, {});
const relationCounts = relations.reduce((acc, row) => {
  acc[row.gold.relation] = (acc[row.gold.relation] || 0) + 1;
  return acc;
}, {});
const manifest = {
  version: "golden-v1",
  generatedAt: "2026-12-23T12:00:00+08:00",
  siteName: "AI热点",
  industry: "ai",
  sourceReference: "AIHOT-main (open-source repository at D:\\aihot\\AIHOT-main)",
  labelReviewStatus: "ai-drafted-pending-user-spot-check",
  counts: {
    selection: selection.length,
    selectionByDecision: selectionCounts,
    relations: relations.length,
    relationsByClass: relationCounts,
    heatTop20: heatTop20.entries.length,
    dailyReportIssues: dailyReports.issues.length,
    publicOutlets: publicOutlets.fixtures.length,
  },
  thresholdsAtCapture: {
    selection: { T1: 60, T1_5: 65, T2: 76, ecosystem: 70, leaderboard: 76, understandFloor: 50, browseFloor: 40 },
    grouping: { factAutoCos: 0.878, factGrayCos: 0.790, storyGrayCos: 0.754 },
    heat: { windowHours: 48, halfLifeHours: 24, minParticipants: 2 },
  },
  files: {
    selection: "selection.jsonl",
    relations: "relations.jsonl",
    heat: "heat-top20.json",
    dailyReports: "daily-reports.json",
    publicOutlets: "public-outlets.json",
  },
};

// sanity checks so regeneration cannot silently produce an invalid sample set
if (selection.length < 100 || selection.length > 200) throw new Error(`selection size ${selection.length}`);
if (relations.length < 100 || relations.length > 200) throw new Error(`relations size ${relations.length}`);
if (new Set(selection.map((row) => row.caseId)).size !== selection.length) throw new Error("duplicate selection caseId");
if (new Set(relations.map((row) => row.caseId)).size !== relations.length) throw new Error("duplicate relation caseId");
for (const relation of ["SAME_OCCURRENCE", "SAME_STORY", "UNRELATED", "ROUNDUP"]) {
  if (!relationCounts[relation]) throw new Error(`missing relation class ${relation}`);
}
if (heatTop20.entries.length !== 20) throw new Error("heat top20 must contain 20 entries");
for (let i = 1; i < heatTop20.entries.length; i += 1) {
  if (heatTop20.entries[i - 1].expected.heat < heatTop20.entries[i].expected.heat) {
    throw new Error("heat top20 is not sorted descending");
  }
}

write("manifest.json", JSON.stringify(manifest, null, 2));
write("selection.jsonl", jsonl(selection));
write("relations.jsonl", jsonl(relations));
write("heat-top20.json", JSON.stringify(heatTop20, null, 2));
write("daily-reports.json", JSON.stringify(dailyReports, null, 2));
write("public-outlets.json", JSON.stringify(publicOutlets, null, 2));

console.log(JSON.stringify(manifest.counts, null, 2));
