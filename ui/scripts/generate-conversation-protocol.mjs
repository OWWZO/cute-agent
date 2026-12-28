/**
 * 会话流协议契约单一真相源生成器。
 *
 * 真相源是 Java DTO（帧 / 增量 / 快照 / 行 / 会话状态 / 行 payload record），
 * 本脚本只做字段级提取，生成前端常量、字段清单与 wire 类型到
 * `ui/src/conversation/protocol/generated.ts`，生成物进仓。
 *
 * 为什么不用全量 codegen 框架：协议面只有 conversation 一条流，
 * 引入 OpenAPI/JSON-Schema 工具链要先给 Java 侧加注解与构建插件，
 * 收益覆盖不了维护成本；字段级提取足够让「Java 改字段名」在
 * `--check`（CI）或生成物 diff 上当场暴露，前端手写富类型
 * （ToolDisplay 等展示解释）再用键子集断言对齐生成字段清单。
 *
 * 用法：
 *   node scripts/generate-conversation-protocol.mjs          # 重新生成
 *   node scripts/generate-conversation-protocol.mjs --check  # 校验生成物与 Java 源一致
 */
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const uiRoot = resolve(here, "..");
const repoRoot = resolve(uiRoot, "..");
const outPath = join(uiRoot, "src/conversation/protocol/generated.ts");

const CASE = "Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation";
const DOMAIN = "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation";
const SOURCES = {
  frame: `${CASE}/ConversationFrame.java`,
  delta: `${CASE}/ConversationDelta.java`,
  snapshot: `${CASE}/ConversationSnapshot.java`,
  sessionState: `${CASE}/ConversationSessionState.java`,
  framePayload: `${CASE}/ConversationFramePayload.java`,
  row: `${DOMAIN}/ConversationRow.java`,
  rowKind: `${DOMAIN}/ConversationRowKind.java`,
  rowStatus: `${DOMAIN}/ConversationRowStatus.java`,
  rowPayload: `${DOMAIN}/ConversationRowPayload.java`,
  breakdown:
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsageBreakdownItem.java",
};

function readSource(key) {
  return readFileSync(join(repoRoot, SOURCES[key]), "utf8");
}

function fail(message) {
  throw new Error(`[protocol-gen] ${message}`);
}

/** 提取 `public static final String X = "v";` 常量值（按声明序）。 */
function stringConstants(source, prefix) {
  const values = [];
  const re = new RegExp(
    `public\\s+static\\s+final\\s+String\\s+${prefix}\\w*\\s*=\\s*"([^"]+)"`,
    "g"
  );
  for (const match of source.matchAll(re)) values.push(match[1]);
  if (values.length === 0) fail(`未找到 ${prefix} 常量`);
  return values;
}

/**
 * 提取一个类体片段内的实例字段（`private Type name;`，排除 static）。
 * 只认字段声明行，方法与注释里的 private 不会误入（须以分号收尾且无括号）。
 */
function classFields(segment, label) {
  const fields = [];
  const re = /^\s*private\s+(?!static\b)([\w<>,\s.]+?)\s+(\w+)\s*(?:=[^;]*)?;/gm;
  for (const match of segment.matchAll(re)) {
    const type = match[1].trim().replace(/\s+/g, "");
    if (type.includes("(")) continue;
    fields.push({ type, name: match[2] });
  }
  if (fields.length === 0) fail(`${label} 未提取到字段，Java 结构可能已变`);
  return fields;
}

/** 按 `public static class X {` 切分嵌套类，返回 { 外层类名: 片段, X: 片段 }。 */
function splitNestedClasses(source, outerName) {
  const parts = source.split(/public\s+static\s+class\s+(\w+)\s*\{/);
  const segments = { [outerName]: parts[0] };
  for (let i = 1; i < parts.length; i += 2) {
    segments[parts[i]] = parts[i + 1];
  }
  return segments;
}

/** 提取 record 组件：record Name(Type a, Type b) —— 组件内无括号，可安全切分。 */
function records(source) {
  const result = new Map();
  const re = /record\s+(\w+)\s*\(([^()]*)\)/g;
  for (const match of source.matchAll(re)) {
    const body = match[2].trim();
    const fields = body
      ? splitTopLevel(body).map((part) => {
          const tokens = part.trim().split(/\s+/);
          const name = tokens.pop();
          return { type: tokens.join("").replace(/\s+/g, ""), name };
        })
      : [];
    result.set(match[1], fields);
  }
  if (result.size === 0) fail("未提取到任何 record");
  return result;
}

function splitTopLevel(text) {
  const parts = [];
  let depth = 0;
  let current = "";
  for (const ch of text) {
    if (ch === "<") depth += 1;
    if (ch === ">") depth -= 1;
    if (ch === "," && depth === 0) {
      parts.push(current);
      current = "";
    } else {
      current += ch;
    }
  }
  if (current.trim()) parts.push(current);
  return parts;
}

const PRIMITIVES = new Set(["long", "int", "boolean", "double", "float"]);

/** Java 类型 → TS wire 类型。引用类型在 JSON 里可为 null，调用方负责加 | null。 */
function tsType(javaType, typeNames) {
  // 去掉全限定包名前缀（java.util.List<X> → List<X>）
  javaType = javaType.replace(/(?:[a-z]\w*\.)+(?=[A-Z])/g, "");
  if (javaType === "String") return "string";
  if (["long", "int", "double", "float", "Long", "Integer", "Double"].includes(javaType))
    return "number";
  if (javaType === "boolean" || javaType === "Boolean") return "boolean";
  if (javaType === "Object") return "unknown";
  if (javaType.startsWith("List<") && javaType.endsWith(">")) {
    const inner = tsType(javaType.slice(5, -1), typeNames);
    return `${inner.includes("|") ? `(${inner})` : inner}[]`;
  }
  if (javaType.startsWith("Map<")) return "Record<string, unknown>";
  if (javaType === "ConversationRowKind") return "ConversationRowKind";
  if (javaType === "ConversationRowStatus") return "ConversationRowStatus";
  if (typeNames[javaType]) return typeNames[javaType];
  fail(`未知 Java 类型 ${javaType}，请在生成器里登记映射`);
}

/**
 * 生成一个 wire 类型。Java 引用字段序列化可缺省或为 null（各 DTO 的
 * JsonInclude 不一），统一生成 `field?: T | null`；基本类型必填。
 * payload record 带 NON_NULL，同样走可选可空。
 */
function emitType(name, fields, typeNames, overrides = {}) {
  if (!fields) fail(`类型 ${name} 的字段未提取到，Java 结构可能已变`);
  const lines = fields.map(({ type, name: field }) => {
    if (overrides[field]) return `  ${field}: ${overrides[field]};`;
    const ts = tsType(type, typeNames);
    return PRIMITIVES.has(type)
      ? `  ${field}: ${ts};`
      : `  ${field}?: ${ts} | null;`;
  });
  return `export type ${name} = {\n${lines.join("\n")}\n};`;
}

function emitConstArray(name, values) {
  const items = values.map((v) => `  ${JSON.stringify(v)},`).join("\n");
  return `export const ${name} = [\n${items}\n] as const;`;
}

function fieldNames(fields) {
  return fields.map((f) => f.name);
}

function generate() {
  const frameSrc = readSource("frame");
  const deltaSrc = readSource("delta");
  const snapshotSrc = readSource("snapshot");
  const stateSrc = readSource("sessionState");
  const framePayloadSrc = readSource("framePayload");
  const rowSrc = readSource("row");
  const kindSrc = readSource("rowKind");
  const statusSrc = readSource("rowStatus");
  const payloadSrc = readSource("rowPayload");
  const breakdownSrc = readSource("breakdown");

  const versionMatch = rowSrc.match(/PROTOCOL_VERSION\s*=\s*"([^"]+)"/);
  if (!versionMatch) fail("ConversationRow.PROTOCOL_VERSION 未找到");
  const version = versionMatch[1];
  const major = Number.parseInt(version.split(".")[0], 10);
  if (!Number.isFinite(major)) fail(`协议版本 ${version} 无法解析主版本`);

  const frameTypes = stringConstants(frameSrc, "FRAME_");
  const deltaOps = stringConstants(deltaSrc, "OP_");

  const rowKinds = [...kindSrc.matchAll(/^\s*[A-Z_]+\("([^"]+)"\)/gm)].map(
    (m) => m[1]
  );
  if (rowKinds.length === 0) fail("ConversationRowKind wire 值未提取到");
  const statusBody = statusSrc.match(/enum\s+ConversationRowStatus\s*\{([^;]*);/);
  if (!statusBody) fail("ConversationRowStatus 枚举体未找到");
  const rowStatuses = statusBody[1]
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);

  const frameFields = classFields(frameSrc, "ConversationFrame");
  const deltaFields = classFields(deltaSrc, "ConversationDelta");
  const snapshotFields = classFields(snapshotSrc, "ConversationSnapshot");
  const rowFields = classFields(rowSrc, "ConversationRow");

  const stateSegments = splitNestedClasses(stateSrc, "ConversationSessionState");
  // 嵌套类动态发现：Java 新增状态子结构时生成物自动跟上，不用改生成器清单。
  const stateNested = Object.keys(stateSegments).filter(
    (name) => name !== "ConversationSessionState"
  );
  if (stateNested.length === 0) fail("ConversationSessionState 嵌套类未提取到");
  const stateFields = {};
  for (const name of ["ConversationSessionState", ...stateNested]) {
    stateFields[name] = classFields(stateSegments[name], `SessionState.${name}`);
  }
  const breakdownFields = classFields(breakdownSrc, "ContextUsageBreakdownItem");

  const framePayloadRecords = records(framePayloadSrc);
  const payloadRecords = records(payloadSrc);

  // 行 payload record → row kind 的对应关系由 ConversationRowPayloads.of 决定，
  // 这里显式登记并与 kind 枚举交叉校验，Java 新增 kind 时生成器当场报错。
  const payloadKindByRecord = {
    TurnHeader: "turnHeader",
    UserInput: "userInput",
    AssistantText: "assistantText",
    Reasoning: "reasoning",
    ToolCall: "toolCall",
    Artifact: "artifact",
    Plan: "plan",
    Hitl: "hitl",
    Subagent: "subagent",
    SystemNotice: "systemNotice",
  };
  for (const [record, kind] of Object.entries(payloadKindByRecord)) {
    if (!payloadRecords.has(record)) fail(`payload record ${record} 未找到`);
    if (!rowKinds.includes(kind)) fail(`kind ${kind} 不在 ConversationRowKind 中`);
  }
  for (const kind of rowKinds) {
    if (!Object.values(payloadKindByRecord).includes(kind)) {
      fail(`kind ${kind} 没有登记 payload record，请更新生成器映射`);
    }
  }

  const typeNames = {
    ConversationRow: "WireConversationRow",
    ConversationDelta: "WireConversationDelta",
    ConversationSnapshot: "WireConversationSnapshot",
    ConversationSessionState: "WireConversationSessionState",
    ConversationFramePayload: "unknown",
    ContextUsageBreakdownItem: "WireContextUsageBreakdownItem",
    WorkSegment: "WireTurnWorkSegmentPayload",
    OriginMeta: "WireTurnHeaderOriginMeta",
    Attachment: "WireUserInputAttachment",
    ToolOutput: "WireToolCallOutput",
    ToolError: "WireToolCallError",
  };
  for (const name of stateNested) {
    typeNames[name] = `WireConversationSession${name}`;
  }
  // Plan 与 SessionState.Plan 同名：行 payload 类型叫 WirePlanPayload，
  // 状态字段引用走 WireConversationSessionPlan，两边不能共用一张映射表覆盖。
  const payloadTypeName = (record) => `Wire${record}Payload`;
  for (const record of Object.keys(payloadKindByRecord)) {
    if (!typeNames[record]) typeNames[record] = payloadTypeName(record);
  }

  const payloadFieldMap = {};
  for (const [record, kind] of Object.entries(payloadKindByRecord)) {
    payloadFieldMap[kind] = fieldNames(payloadRecords.get(record));
  }

  const wireFields = {
    frame: fieldNames(frameFields),
    delta: fieldNames(deltaFields),
    snapshot: fieldNames(snapshotFields),
    row: fieldNames(rowFields),
    sessionState: fieldNames(stateFields.ConversationSessionState),
    ...Object.fromEntries(
      stateNested.map((name) => [`session${name}`, fieldNames(stateFields[name])])
    ),
    contextUsageBreakdownItem: fieldNames(breakdownFields),
    helloPayload: fieldNames(framePayloadRecords.get("Hello")),
    errorPayload: fieldNames(framePayloadRecords.get("Error")),
    payloads: payloadFieldMap,
  };

  const payloadTypeNames = Object.keys(payloadKindByRecord).map(payloadTypeName);

  const sections = [];
  sections.push(`/**
 * 本文件由 ui/scripts/generate-conversation-protocol.mjs 从 Java DTO 生成，
 * 请勿手改。改协议先改 Java，再跑 \`pnpm protocol:generate\`；
 * CI 的 \`pnpm protocol:check\` 会校验本文件与 Java 源一致。
 *
 * 真相源：
${Object.values(SOURCES)
  .map((p) => ` *   ${p}`)
  .join("\n")}
 */`);

  sections.push(
    `export const CONVERSATION_PROTOCOL_VERSION = ${JSON.stringify(version)};\n` +
      `export const CONVERSATION_PROTOCOL_MAJOR = ${major};`
  );
  sections.push(
    emitConstArray("CONVERSATION_FRAME_TYPES", frameTypes) +
      "\nexport type ConversationFrameType =\n  (typeof CONVERSATION_FRAME_TYPES)[number];"
  );
  sections.push(
    emitConstArray("CONVERSATION_DELTA_OPS", deltaOps) +
      "\nexport type ConversationDeltaOp =\n  (typeof CONVERSATION_DELTA_OPS)[number];"
  );
  sections.push(
    emitConstArray("CONVERSATION_ROW_KINDS", rowKinds) +
      "\nexport type ConversationRowKind =\n  (typeof CONVERSATION_ROW_KINDS)[number];"
  );
  sections.push(
    emitConstArray("CONVERSATION_ROW_STATUSES", rowStatuses) +
      "\nexport type ConversationRowStatus =\n  (typeof CONVERSATION_ROW_STATUSES)[number];"
  );

  sections.push(
    "/** 各 wire 形状的字段清单（声明序）。前端手写富类型的键必须落在清单内。 */\n" +
      `export const CONVERSATION_WIRE_FIELDS = ${JSON.stringify(wireFields, null, 2)} as const;`
  );

  // payload record 类型（含嵌套辅助 record）
  for (const record of payloadRecords.keys()) {
    const name = payloadKindByRecord[record]
      ? payloadTypeName(record)
      : (typeNames[record] ?? `Wire${record}Payload`);
    sections.push(emitType(name, payloadRecords.get(record), typeNames));
  }
  sections.push(
    `export type WireConversationRowPayload =\n  | ${payloadTypeNames.join("\n  | ")};`
  );

  sections.push(
    emitType("WireConversationRow", rowFields, typeNames, {
      payload: "WireConversationRowPayload",
    })
  );
  sections.push(
    emitType("WireContextUsageBreakdownItem", breakdownFields, typeNames)
  );
  for (const name of stateNested) {
    sections.push(
      emitType(`WireConversationSession${name}`, stateFields[name], typeNames)
    );
  }
  sections.push(
    emitType(
      "WireConversationSessionState",
      stateFields.ConversationSessionState,
      typeNames
    )
  );
  sections.push(
    emitType("WireConversationSnapshot", snapshotFields, typeNames)
  );
  sections.push(
    emitType("WireConversationDelta", deltaFields, typeNames, {
      op: "ConversationDeltaOp",
    })
  );
  sections.push(
    emitType("WireConversationHelloPayload", framePayloadRecords.get("Hello"), typeNames)
  );
  sections.push(
    emitType("WireConversationErrorPayload", framePayloadRecords.get("Error"), typeNames)
  );
  sections.push(
    emitType("WireConversationFrame", frameFields, typeNames, {
      frameType: "ConversationFrameType",
      payload: "unknown",
    })
  );

  return sections.join("\n\n") + "\n";
}

const check = process.argv.includes("--check");
const generated = generate();
if (check) {
  let current = "";
  try {
    current = readFileSync(outPath, "utf8");
  } catch {
    console.error(
      "[protocol-check] generated.ts 不存在，请跑 pnpm protocol:generate"
    );
    process.exit(1);
  }
  if (current !== generated) {
    console.error(
      "[protocol-check] generated.ts 与 Java DTO 不一致（字段改名/增删未同步）。" +
        "请跑 pnpm protocol:generate 并检查生成物 diff，再同步前端手写类型。"
    );
    process.exit(1);
  }
  console.log("[protocol-check] generated.ts 与 Java DTO 一致");
} else {
  writeFileSync(outPath, generated, "utf8");
  console.log(`[protocol-gen] 已生成 ${outPath}`);
}
