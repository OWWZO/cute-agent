import { beforeEach, describe, expect, it, vi } from "vitest";

const { getAccessTokenMock, refreshAccessTokenMock } = vi.hoisted(() => ({
  getAccessTokenMock: vi.fn<() => string | null>(() => "access-token-1"),
  refreshAccessTokenMock: vi.fn(),
}));

vi.mock("@/lib/deviceId", () => ({ DEVICE_ID: "device-1" }));

vi.mock("@/utils/origin", () => ({
  resolveServiceBaseUrl: (url: string) => url || "http://localhost",
}));

vi.mock("@/stores/auth", () => ({
  getAccessToken: getAccessTokenMock,
  clearAuthSession: vi.fn(),
}));

vi.mock("@/services/authTransport", () => ({
  refreshAccessToken: refreshAccessTokenMock,
}));

vi.mock("@/services/authSessionExpired", () => ({
  emitAuthSessionExpired: vi.fn(),
}));

const { postMock } = vi.hoisted(() => ({
  postMock: vi.fn(),
}));

vi.mock("./index", () => ({
  default: {
    post: postMock,
  },
}));

import {
  AGENT_QUERY_SUBMIT_URL,
  AGENT_INGRESS_VERSION_HEADER,
  AgentQuerySubmitError,
  agentRunApi,
  buildAgentSessionStreamUrl,
  submitAcceptedCommand,
  submitAgentQuery,
} from "./agentRun";

describe("agentRun submit/observe", () => {
  beforeEach(() => {
    vi.stubGlobal("SERVICE_BASE_URL", "http://localhost");
    getAccessTokenMock.mockReturnValue("access-token-1");
    refreshAccessTokenMock.mockReset();
    postMock.mockReset();
  });

  it("session stream URL 只带 sessionId 和 lastEventSeq", () => {
    expect(
      buildAgentSessionStreamUrl({ sessionId: "sess-1", lastEventSeq: 9 })
    ).toContain("/api/agent/session/sess-1/stream?lastEventSeq=9");
  });

  it("常驻控制流 URL 带 keepAlive", () => {
    const url = buildAgentSessionStreamUrl({
      sessionId: "sess-1",
      lastEventSeq: 9,
      keepAlive: true,
    });

    expect(url).toContain("lastEventSeq=9");
    expect(url).toContain("keepAlive=true");
  });

  it("submit 409 不当成 SSE 断连", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        status: 409,
        ok: false,
        json: async () => ({
          code: "0001",
          info: "已有任务在进行中，请等待完成或先停止后再试",
          data: { accepted: false },
        }),
      })
    );

    await expect(submitAgentQuery({ requestId: "r1" })).rejects.toMatchObject({
      name: "AgentQuerySubmitError",
      status: 409,
      concurrent: true,
    } satisfies Partial<AgentQuerySubmitError>);
  });

  it("提交 Agent 指令时携带 access token", async () => {
    const fetchMock = vi.fn().mockResolvedValue({
      status: 200,
      ok: true,
      json: async () => ({
        code: "0000",
        data: {
          accepted: true,
          sessionId: "s1",
          requestId: "r1"
        },
      }),
    });
    vi.stubGlobal("fetch", fetchMock);

    await submitAgentQuery({ requestId: "r1" });

    expect(fetchMock).toHaveBeenCalledWith(
      expect.any(String),
      expect.objectContaining({
        headers: expect.objectContaining({
          Authorization: "Bearer access-token-1",
          "X-Device-Id": "device-1",
          [AGENT_INGRESS_VERSION_HEADER]: "1",
        }),
      })
    );
  });

  it("拒绝向非受信源提交 Cookie 与 Bearer token", async () => {
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(
      submitAcceptedCommand("https://evil.example/steal", { requestId: "r1" })
    ).rejects.toThrow("拒绝向非受信地址提交 Agent 请求");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("提交返回 401 时刷新 token 后只重试一次", async () => {
    getAccessTokenMock.mockReturnValue(null);
    refreshAccessTokenMock.mockResolvedValue("access-token-2");
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({
        status: 401,
        ok: false
      })
      .mockResolvedValueOnce({
        status: 200,
        ok: true,
        json: async () => ({
          code: "0000",
          data: {
            accepted: true,
            sessionId: "s1",
            requestId: "r1"
          },
        }),
      });
    vi.stubGlobal("fetch", fetchMock);

    await submitAgentQuery({ requestId: "r1" });

    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock.mock.calls[1][1]).toEqual(
      expect.objectContaining({
        headers: expect.objectContaining({
          Authorization: "Bearer access-token-2",
        }),
      })
    );
  });

  it("HITL resume 409 不当成 SSE 断连", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        status: 409,
        ok: false,
        json: async () => ({
          info: "续跑已在进行中",
          data: { accepted: false },
        }),
      })
    );

    await expect(
      // submitAcceptedCommand 会拒绝非受信 origin；这里用模块自身的服务地址拼路径，
      // 保证守卫放行，测试只验证 409 的映射语义。
      submitAcceptedCommand(
        new URL("/api/agent/ask-user/resume", AGENT_QUERY_SUBMIT_URL).toString(),
        { resumeRequestId: "r-resume" }
      )
    ).rejects.toMatchObject({
      name: "AgentQuerySubmitError",
      status: 409,
      concurrent: true,
    } satisfies Partial<AgentQuerySubmitError>);
  });

  it("inject_failed 503 保留 activeRequestId 与 retryable", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        status: 503,
        ok: false,
        json: async () => ({
          info: "消息队列暂不可用",
          data: {
            accepted: false,
            mode: "inject_failed",
            activeRequestId: "active-1",
            retryable: true,
          },
        }),
      })
    );

    await expect(submitAgentQuery({ requestId: "r1" })).rejects.toMatchObject({
      name: "AgentQuerySubmitError",
      status: 503,
      activeRequestId: "active-1",
      mode: "inject_failed",
      retryable: true,
    } satisfies Partial<AgentQuerySubmitError>);
  });

  it("submit 409 带 rejected 与 concurrent_run 语义", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        status: 409,
        ok: false,
        json: async () => ({
          info: "busy",
          data: {
            accepted: false,
            status: "rejected",
            reasonCode: "concurrent_run",
            activeRequestId: "active-1",
          },
        }),
      })
    );

    await expect(submitAgentQuery({ requestId: "r1" })).rejects.toMatchObject({
      status: 409,
      concurrent: true,
      ackStatus: "rejected",
      reasonCode: "concurrent_run",
      activeRequestId: "active-1",
    } satisfies Partial<AgentQuerySubmitError>);
  });

  it("noop/stale 的 settled ACK 不抛错不当失败重试", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        status: 200,
        ok: true,
        json: async () => ({
          code: "0000",
          data: {
            accepted: false,
            status: "noop",
            reasonCode: "already_resolved",
            sessionId: "s1",
            requestId: "r1",
          },
        }),
      })
    );

    const result = await submitAgentQuery({ requestId: "r1" });
    expect(result.status).toBe("noop");
    expect(result.reasonCode).toBe("already_resolved");
  });

  it("stop 携带期望前台编号防迟到误杀", async () => {
    postMock.mockResolvedValueOnce({
      stopped: false,
      status: "stale",
      reasonCode: "foreground_changed",
      activeRequestId: "req-new",
    });

    const result = await agentRunApi.stop({
      sessionId: "sess-1",
      requestId: "req-old",
      expectedForegroundRequestId: "req-old",
    });

    expect(postMock).toHaveBeenCalledWith("/api/agent/run/stop", {
      sessionId: "sess-1",
      requestId: "req-old",
      expectedForegroundRequestId: "req-old",
    });
    expect(result.status).toBe("stale");
    expect(result.activeRequestId).toBe("req-new");
  });

  it("中途指导 inject 也携带入口协议头", async () => {
    postMock.mockResolvedValueOnce({
      accepted: true,
      mode: "injected",
    });

    await agentRunApi.inject({
      sessionId: "sess-1",
      requestId: "active-1",
      text: "补充一点",
      clientMessageId: "req-1",
    });

    expect(postMock).toHaveBeenCalledWith(
      "/api/agent/run/inject",
      {
        sessionId: "sess-1",
        requestId: "active-1",
        text: "补充一点",
        clientMessageId: "req-1",
      },
      {
        headers: {
          [AGENT_INGRESS_VERSION_HEADER]: "1",
        },
      }
    );
  });
});
