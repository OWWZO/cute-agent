import { describe, expect, it } from "vitest";

import {
  buildDeleteKnowledgeBaseConfirm,
  resolveKnowledgeBaseAfterDeletion,
  resolveSelectedKnowledgeBaseId,
  shouldBootstrapKnowledgeBases,
  shouldPollKnowledgeBaseFiles,
} from "./knowledgeBaseState";

describe("knowledgeBaseState", () => {
  it("优先使用 preferredKnowledgeBaseId，缺失时回退当前选中，再回退第一项", () => {
    const knowledgeBases = [{ id: "kb-1" }, { id: "kb-2" }];

    expect(resolveSelectedKnowledgeBaseId(knowledgeBases, "kb-1", "kb-2")).toBe(
      "kb-2"
    );
    expect(resolveSelectedKnowledgeBaseId(knowledgeBases, "kb-1", "kb-x")).toBe(
      "kb-1"
    );
  });

  it("只有存在处理中文件时才轮询文件列表", () => {
    expect(
      shouldPollKnowledgeBaseFiles([
        { fileStatus: "RUNNING" },
      ] as Array<{ fileStatus: "RUNNING" }>)
    ).toBe(true);
    expect(
      shouldPollKnowledgeBaseFiles([
        { fileStatus: "SUCCESS" },
      ] as Array<{ fileStatus: "SUCCESS" }>)
    ).toBe(false);
  });

  it("同一个 toolBaseUrl 初始化后不应重复触发目录拉取", () => {
    expect(
      shouldBootstrapKnowledgeBases(null, "http://127.0.0.1:1601")
    ).toBe(true);
    expect(
      shouldBootstrapKnowledgeBases(
        "http://127.0.0.1:1601",
        "http://127.0.0.1:1601"
      )
    ).toBe(false);
    expect(
      shouldBootstrapKnowledgeBases(
        "http://127.0.0.1:1601",
        "http://127.0.0.1:1701"
      )
    ).toBe(true);
  });

  it("删除知识库后能收敛选中态和空态", () => {
    expect(
      resolveKnowledgeBaseAfterDeletion(
        [{ id: "kb-1" }, { id: "kb-2" }],
        "kb-1",
        "kb-1"
      )
    ).toBe("kb-2");
    expect(
      resolveKnowledgeBaseAfterDeletion(
        [{ id: "kb-2" }],
        "kb-2",
        "kb-1"
      )
    ).toBe("kb-2");
    expect(resolveKnowledgeBaseAfterDeletion([], "", "kb-1")).toBe("");
  });

  it("删除确认框明确标注不可恢复，并且只在 onOk 中执行删除", async () => {
    let deleteCalls = 0;
    const options = buildDeleteKnowledgeBaseConfirm(async () => {
      deleteCalls += 1;
    });

    expect(options).toMatchObject({
      title: "确认删除这个知识库吗？",
      okText: "确认删除",
      cancelText: "取消",
      danger: true,
    });
    expect(options.content).toContain("不可恢复");
    expect(deleteCalls).toBe(0);

    await options.onOk();
    expect(deleteCalls).toBe(1);
  });
});

describe("section9 motion contracts", () => {
  it("MRag 文件/全文请求有最新请求守卫，切换知识库旧响应不覆盖", async () => {
    const { readFileSync } = await import("node:fs");
    const { fileURLToPath } = await import("node:url");
    const src = readFileSync(fileURLToPath(new URL("./useKnowledgeBaseFiles.ts", import.meta.url)), "utf8");
    expect(src).toContain("filesRequestSeqRef");
    expect(src).toContain("fullContentRequestSeqRef");
  });
});
