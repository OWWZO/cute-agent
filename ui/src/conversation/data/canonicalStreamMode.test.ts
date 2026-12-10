import { afterEach, describe, expect, it, vi } from "vitest";

import {
  isCanonicalStreamOnly,
  shouldOpenFollowStream,
} from "./canonicalStreamMode";

describe("canonical stream mode", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it("defaults to canonical outside tests and keeps legacy inside tests", () => {
    expect(isCanonicalStreamOnly()).toBe(false);
    expect(shouldOpenFollowStream()).toBe(true);
  });

  it("can be forced on or off explicitly", () => {
    vi.stubEnv("VITE_CANONICAL_STREAM_ONLY", "1");
    expect(isCanonicalStreamOnly()).toBe(true);
    expect(shouldOpenFollowStream()).toBe(false);

    vi.stubEnv("VITE_CANONICAL_STREAM_ONLY", "0");
    expect(isCanonicalStreamOnly()).toBe(false);
    expect(shouldOpenFollowStream()).toBe(true);
  });
});
