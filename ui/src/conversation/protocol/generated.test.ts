import { describe, expect, it } from "vitest";

import fixtures from "./__fixtures__/frames.json";
import {
  CONVERSATION_DELTA_OPS,
  CONVERSATION_FRAME_TYPES,
  CONVERSATION_PROTOCOL_MAJOR,
  CONVERSATION_PROTOCOL_VERSION,
  CONVERSATION_ROW_KINDS,
  CONVERSATION_ROW_STATUSES,
  CONVERSATION_WIRE_FIELDS,
} from "./generated";

/**
 * 生成物与共享 fixture 的对齐校验：fixture 是 Java 侧 wire 形状的样本，
 * 它的键必须全部落在生成字段清单内；Java 改字段名后先跑
 * `pnpm protocol:check` 会红，重新生成后这里与 rows.ts 的键子集
 * 类型断言会继续把前端手写类型与 fixture 的漂移暴露出来。
 */
describe("conversation protocol generated contract", () => {
  it("keeps version and enums aligned with the Java source", () => {
    expect(CONVERSATION_PROTOCOL_VERSION).toBe("3.0");
    expect(CONVERSATION_PROTOCOL_MAJOR).toBe(3);
    expect(CONVERSATION_FRAME_TYPES).toEqual([
      "hello",
      "snapshot",
      "delta",
      "heartbeat",
      "notice",
      "error",
    ]);
    expect(CONVERSATION_DELTA_OPS).toEqual([
      "upsertRow",
      "appendText",
      "updateStatus",
      "removeRow",
      "updateState",
    ]);
    expect(CONVERSATION_ROW_KINDS).toContain("systemNotice");
    expect(CONVERSATION_ROW_KINDS).toHaveLength(10);
    expect(CONVERSATION_ROW_STATUSES).toEqual([
      "RUNNING",
      "WAITING_INPUT",
      "COMPLETED",
      "FAILED",
      "CANCELLED",
    ]);
  });

  it("covers every fixture frame key in the generated field list", () => {
    const frameFields = new Set<string>(CONVERSATION_WIRE_FIELDS.frame);
    for (const frame of Object.values(fixtures)) {
      for (const key of Object.keys(frame)) {
        expect(frameFields.has(key), `frame key ${key}`).toBe(true);
      }
    }
    const deltaFields = new Set<string>(CONVERSATION_WIRE_FIELDS.delta);
    for (const key of Object.keys(fixtures.delta.payload)) {
      expect(deltaFields.has(key), `delta key ${key}`).toBe(true);
    }
    const snapshotFields = new Set<string>(CONVERSATION_WIRE_FIELDS.snapshot);
    for (const key of Object.keys(fixtures.snapshot.payload)) {
      expect(snapshotFields.has(key), `snapshot key ${key}`).toBe(true);
    }
    const rowFields = new Set<string>(CONVERSATION_WIRE_FIELDS.row);
    const fixtureRows = fixtures.snapshot.payload.rows as Array<{
      kind: string;
      payload: Record<string, unknown>;
    }>;
    for (const row of fixtureRows) {
      for (const key of Object.keys(row)) {
        expect(rowFields.has(key), `row key ${key}`).toBe(true);
      }
      const payloadFields = new Set<string>(
        CONVERSATION_WIRE_FIELDS.payloads[
          row.kind as keyof typeof CONVERSATION_WIRE_FIELDS.payloads
        ]
      );
      for (const key of Object.keys(row.payload)) {
        expect(payloadFields.has(key), `${row.kind} payload key ${key}`).toBe(
          true
        );
      }
    }
  });
});
