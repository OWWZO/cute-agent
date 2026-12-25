import { describe, expect, it, vi } from "vitest";
import { AxiosHeaders } from "axios";

const requestState = vi.hoisted(() => ({
  onRequest: undefined as ((config: never) => unknown) | undefined,
}));

vi.mock("axios", async (importOriginal) => {
  const actual = await importOriginal<typeof import("axios")>();
  return {
    ...actual,
    default: {
      ...actual.default,
      create: () => ({
        interceptors: {
          request: {
            use: (onRequest: (config: never) => unknown) => {
              requestState.onRequest = onRequest;
            },
          },
          response: { use: vi.fn() },
        },
      }),
    },
  };
});

vi.mock("@/lib/toastActions", () => ({ toastErrorOnce: vi.fn() }));
vi.mock("./origin", () => ({ resolveServiceBaseUrl: () => "http://localhost" }));
vi.mock("@/stores/auth", () => ({
  clearAuthSession: vi.fn(),
  getAccessToken: () => null,
}));
vi.mock("@/services/authTransport", () => ({ refreshAccessToken: vi.fn() }));
vi.mock("@/services/authSessionExpired", () => ({ emitAuthSessionExpired: vi.fn() }));

import "./request";

describe("HTTP request device header", () => {
  it("adds the shared device ID to JSON and upload requests", () => {
    const requestInterceptor = requestState.onRequest;
    expect(requestInterceptor).toBeTypeOf("function");

    const jsonConfig = requestInterceptor!({
      headers: new AxiosHeaders({ "Content-Type": "application/json" }),
      data: { query: "hello" },
      timeout: 10_000,
    } as never) as { headers: AxiosHeaders };
    expect(jsonConfig.headers.get("X-Device-Id")).toBe("device-default");

    const uploadConfig = requestInterceptor!({
      headers: new AxiosHeaders({ "Content-Type": "application/json" }),
      data: new FormData(),
      timeout: 10_000,
    } as never) as { headers: AxiosHeaders; timeout: number };
    expect(uploadConfig.headers.get("X-Device-Id")).toBe("device-default");
    expect(uploadConfig.headers.has("Content-Type")).toBe(false);
    expect(uploadConfig.timeout).toBe(60_000);
  });
});
