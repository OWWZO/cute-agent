import { describe, expect, it, vi } from "vitest";

const getMock = vi.hoisted(() => vi.fn());
const putMock = vi.hoisted(() => vi.fn());

vi.mock("./index", () => ({ default: { get: getMock, put: putMock } }));

import { widgetsApi } from "./widgets";

describe("widgetsApi", () => {
  it("lists widgets by session with encoded id", async () => {
    getMock.mockResolvedValueOnce([]);

    await widgetsApi.list("session/1");

    expect(getMock).toHaveBeenCalledWith(
      "/api/agent/conversation/sessions/session%2F1/widgets"
    );
  });

  it("upserts with CAS expectedVersion in body", async () => {
    putMock.mockResolvedValueOnce({ widgetId: "w1", stateVersion: 1 });

    await widgetsApi.upsert("s1", "w1", {
      kind: "chart",
      dataJson: "{}",
      stateJson: "{\"open\":true}",
      expectedVersion: 0,
    });

    expect(putMock).toHaveBeenCalledWith(
      "/api/agent/conversation/sessions/s1/widgets/w1",
      {
        kind: "chart",
        dataJson: "{}",
        stateJson: "{\"open\":true}",
        expectedVersion: 0,
      }
    );
  });
});
