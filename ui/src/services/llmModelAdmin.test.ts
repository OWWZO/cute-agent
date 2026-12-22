import { beforeEach, describe, expect, it, vi } from "vitest";

const apiMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  delete: vi.fn(),
}));

vi.mock("./index", () => ({ default: apiMock }));

import { llmModelAdminApi } from "./llmModelAdmin";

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

    expect(apiMock.put).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-api/update-by-api-id",
      expect.objectContaining({
        apiMode: "responses",
        responsesPath: "/responses",
        completionsPath: "/v1/chat/completions",
      })
    );
    expect(apiMock.put).toHaveBeenCalledWith(
      "/api/v1/admin/ai-client-model/update-by-id",
      expect.objectContaining({ modelId: "model-7", modelName: "gpt-5", supportsImage: 1 })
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
      expect.objectContaining({ apiMode: "responses" })
    );
  });
});
