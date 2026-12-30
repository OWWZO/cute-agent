import { beforeEach, describe, expect, it, vi } from "vitest";

const apiMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  delete: vi.fn(),
}));

vi.mock("./index", () => ({ default: apiMock }));

import { llmModelAdminApi, withTimeout } from "./llmModelAdmin";

describe("withTimeout", () => {
  it("请求挂住时超时抛错，页面能退出测试中态", async () => {
    await expect(withTimeout(new Promise(() => {}), 10, "测试连接")).rejects.toThrow("测试连接超时");
    await expect(withTimeout(Promise.resolve(1), 1000, "测试连接")).resolves.toBe(1);
  });
});

describe("llmModelAdminApi", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiMock.post.mockResolvedValue(true);
    apiMock.put.mockResolvedValue(true);
  });

  it("writes optional protocol and responses path without dropping legacy defaults", async () => {
    await llmModelAdminApi.upsertBinding(
      {
        id: 7,
        modelId: "model-7",
        modelName: "gpt-5",
        baseUrl: "https://api.example.com",
        apiKey: "sk-existing",
        apiMode: "responses",
        responsesPath: "/responses",
        completionsPath: "/v1/chat/completions",
        supportsImage: 1,
      },
      { isNew: false }
    );

    // silent 关拦截器全局 toast：页面 catch 已 toast 一次，不能双弹。
    expect(apiMock.put).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-api/update-by-api-id",
      expect.objectContaining({
        apiMode: "responses",
        responsesPath: "/responses",
        completionsPath: "/v1/chat/completions",
      }),
      { silent: true }
    );
    expect(apiMock.put).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-model/update-by-id",
      expect.objectContaining({ modelId: "model-7", modelName: "gpt-5", supportsImage: 1 }),
      { silent: true }
    );
  });

  it("uses responses as the default for old payloads", async () => {
    await llmModelAdminApi.upsertBinding(
      {
        id: 8,
        modelId: "model-8",
        modelName: "gpt-4o",
        baseUrl: "https://api.example.com",
        apiKey: "sk-existing",
      },
      { isNew: false }
    );

    expect(apiMock.put).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-api/update-by-api-id",
      expect.objectContaining({ apiMode: "responses" }),
      { silent: true }
    );
  });

  it("update 报记录不存在时才 fallback create", async () => {
    apiMock.put.mockRejectedValueOnce(
      new Error("未找到对应的AI客户端API配置，无法更新")
    );
    apiMock.put.mockRejectedValueOnce(
      new Error("未找到对应的AI客户端模型配置，无法更新")
    );

    await llmModelAdminApi.upsertBinding(
      {
        id: 9,
        modelId: "model-9",
        modelName: "gpt-5",
        baseUrl: "https://api.example.com",
        apiKey: "test-key",
      },
      { isNew: false }
    );

    expect(apiMock.post).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-api/create",
      expect.objectContaining({ apiId: "api-model-9" }),
      { silent: true }
    );
    expect(apiMock.post).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-model/create",
      expect.objectContaining({ modelId: "model-9" }),
      { silent: true }
    );
  });

  it("update 非 not-found 失败原样抛出，不吞掉去 create", async () => {
    apiMock.put.mockRejectedValueOnce(
      new Error("更新 API 配置失败：数据库结构与当前版本不一致（缺少表或字段），请先执行最新数据库迁移后再重试")
    );

    await expect(
      llmModelAdminApi.upsertBinding(
        {
          id: 10,
          modelId: "model-10",
          modelName: "gpt-5",
          baseUrl: "https://api.example.com",
          apiKey: "test-key",
        },
        { isNew: false }
      )
    ).rejects.toThrow("数据库结构与当前版本不一致");
    expect(apiMock.post).not.toHaveBeenCalled();
  });
});
