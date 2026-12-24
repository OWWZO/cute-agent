// k6 public read load test for AI热点.
//
// Usage (Windows, via Docker):
//   docker run --rm -i -e BASE_URL=http://host.docker.internal:8100 grafana/k6 run - < scripts\hotspot\load-public.js
//
// Environment:
//   BASE_URL                      Java app base URL (default http://127.0.0.1:8100)
//   RATE                          public mix arrival rate per second (default 50)
//   DURATION                      public mix duration (default 10m)
//   SEARCH_OVERLOAD_RATE          search burst arrival rate per second (default 200)
//   SEARCH_OVERLOAD_DURATION      search burst duration (default 1m)
//   FAKE_OPENAI_URL               optional fake model control URL for model-isolation check
//   STRICT_MODEL_ISOLATION        set to 1 to fail teardown if public reads trigger model calls
//
// Traffic mix: 80% cacheable reads (split between hits and misses), 15% detail, 5% search.
import http from "k6/http";
import { check, sleep } from "k6";
import { Counter, Rate, Trend } from "k6/metrics";

const BASE = (__ENV.BASE_URL || "http://127.0.0.1:8100").replace(/\/$/, "");
const RATE = Number(__ENV.RATE || 50);
const DURATION = __ENV.DURATION || "10m";
const SEARCH_BURST_RATE = Number(__ENV.SEARCH_OVERLOAD_RATE || 200);
const SEARCH_BURST_DURATION = __ENV.SEARCH_OVERLOAD_DURATION || "1m";
const FAKE_OPENAI = (__ENV.FAKE_OPENAI_URL || "").replace(/\/$/, "");
const STRICT_ISOLATION = __ENV.STRICT_MODEL_ISOLATION === "1";

const publicReadDuration = new Trend("public_read_duration", true);
const search503 = new Counter("search_503");
const searchUnexpected = new Rate("search_unexpected_rate");

export const options = {
  scenarios: {
    public_mix: {
      executor: "constant-arrival-rate",
      exec: "publicMix",
      rate: RATE,
      timeUnit: "1s",
      duration: DURATION,
      preAllocatedVUs: Math.max(50, Number(__ENV.PRE_ALLOCATED_VUS || 100)),
      maxVUs: Math.max(200, Number(__ENV.MAX_VUS || 400)),
      tags: { scenario: "public_mix" },
    },
    search_overload: {
      executor: "constant-arrival-rate",
      exec: "searchBurst",
      startTime: "10s",
      rate: SEARCH_BURST_RATE,
      timeUnit: "1s",
      duration: SEARCH_BURST_DURATION,
      preAllocatedVUs: Math.max(100, Number(__ENV.SEARCH_PRE_ALLOCATED_VUS || 150)),
      maxVUs: Math.max(400, Number(__ENV.SEARCH_MAX_VUS || 800)),
      tags: { scenario: "search_overload" },
    },
  },
  thresholds: {
    "public_read_duration{kind:cache}": ["p(95)<100"],
    "public_read_duration{kind:miss}": ["p(95)<300"],
    "public_read_duration{kind:detail}": ["p(95)<300"],
    "public_read_duration{kind:search}": ["p(95)<500"],
    "http_req_failed{scenario:public_mix}": ["rate<0.01"],
    "search_unexpected_rate": ["rate<0.01"],
    "checks": ["rate>0.99"],
  },
};

function fetchJson(url) {
  const res = http.get(url, { tags: { kind: "setup" }, timeout: "10s" });
  if (res.status !== 200) return null;
  try {
    return res.json();
  } catch {
    return null;
  }
}

function fakeCallCount() {
  if (!FAKE_OPENAI) return null;
  const res = http.get(`${FAKE_OPENAI}/__control/requests`, { tags: { kind: "control" }, timeout: "5s" });
  if (res.status !== 200) return null;
  try {
    const body = res.json();
    if (Array.isArray(body)) return body.length;
    if (Array.isArray(body.requests)) return body.requests.length;
    if (typeof body.count === "number") return body.count;
    return 0;
  } catch {
    return null;
  }
}

export function setup() {
  const items = fetchJson(`${BASE}/api/hotspot/v1/items?mode=selected&limit=10`);
  const hot = fetchJson(`${BASE}/api/hotspot/v1/hot-topics`);
  const itemIds = (items?.items || []).map((item) => item.id).filter(Boolean).slice(0, 10);
  const storyIds = (hot?.items || []).map((item) => item.storyPublicId).filter(Boolean).slice(0, 10);
  const dailies = fetchJson(`${BASE}/api/hotspot/v1/dailies?limit=3`);
  const dailyDates = (dailies?.items || []).map((item) => item.date).filter(Boolean);
  return {
    itemIds,
    storyIds,
    dailyDates,
    modelCallsBefore: fakeCallCount(),
  };
}

function pick(list, index) {
  if (!list || list.length === 0) return null;
  return list[index % list.length];
}

function record(res, kind) {
  publicReadDuration.add(res.timings.duration, { kind });
  return res;
}

export function publicMix(data) {
  const roll = Math.random();
  let res;
  let kind;
  if (roll < 0.60) {
    kind = "cache";
    const routes = [
      "/api/hotspot/site/timeline?limit=20",
      "/api/hotspot/site/hot",
      "/api/hotspot/v1/items?mode=selected&limit=20",
      "/api/hotspot/v1/hot-topics",
      "/api/hotspot/site/reports/daily/latest-page",
      "/api/hotspot/site/meta",
      "/api/hotspot/site/stories?page=1",
    ];
    const path = routes[Math.floor(Math.random() * routes.length)];
    res = record(http.get(`${BASE}${path}`, { tags: { kind: "cache" } }), "cache");
  } else if (roll < 0.80) {
    kind = "miss";
    const limit = 2 + (__ITER % 30);
    const mode = __ITER % 2 === 0 ? "selected" : "all";
    res = record(http.get(`${BASE}/api/hotspot/v1/items?mode=${mode}&limit=${limit}`, { tags: { kind: "miss" } }), "miss");
  } else if (roll < 0.95) {
    kind = "detail";
    const useItem = __ITER % 2 === 0;
    const id = useItem ? pick(data.itemIds, __ITER) : pick(data.storyIds, __ITER + 100);
    let path;
    if (useItem && id) path = `/api/hotspot/site/items/${id}`;
    else if (!useItem && id) path = `/api/hotspot/site/stories/${id}`;
    else if (data.dailyDates.length > 0) path = `/api/hotspot/site/reports/daily/${pick(data.dailyDates, __ITER)}`;
    else path = "/api/hotspot/site/topics";
    res = record(http.get(`${BASE}${path}`, { tags: { kind: "detail" } }), "detail");
  } else {
    kind = "search";
    const page = 1 + (__ITER % 5);
    const path = __ITER % 2 === 0
      ? `/api/hotspot/site/pool?q=AI&page=${page}`
      : `/api/hotspot/v1/items?mode=all&q=GPT&limit=20`;
    res = record(http.get(`${BASE}${path}`, { tags: { kind: "search" }, timeout: "10s" }), "search");
  }
  const ok = check(res, {
    "public read status is acceptable": (r) => r.status === 200 || (kind === "search" && r.status === 503),
  });
  if (kind === "search" && res.status === 503) {
    search503.add(1);
    const retryAfter = res.headers["Retry-After"] || res.headers["retry-after"];
    check(res, { "search 503 has Retry-After": () => Boolean(retryAfter) });
  }
  if (!ok) sleep(0.01);
}

export function searchBurst() {
  const page = 1 + (__ITER % 50);
  const path = __ITER % 2 === 0
    ? `/api/hotspot/site/pool?q=AI&page=${page}`
    : `/api/hotspot/v1/items?mode=all&q=AI&limit=20`;
  const res = http.get(`${BASE}${path}`, { tags: { kind: "search_burst" }, timeout: "10s" });
  if (res.status === 200) {
    searchUnexpected.add(false);
  } else if (res.status === 503) {
    search503.add(1);
    searchUnexpected.add(false);
    const retryAfter = res.headers["Retry-After"] || res.headers["retry-after"];
    check(res, { "overload 503 has Retry-After": () => Boolean(retryAfter) });
  } else {
    searchUnexpected.add(true);
    check(res, { "search burst returns 200 or 503": () => false });
  }
}

export function teardown(data) {
  const after = fakeCallCount();
  if (data.modelCallsBefore !== null && after !== null) {
    const delta = after - data.modelCallsBefore;
    console.log(`model calls during public reads: ${delta}`);
    if (STRICT_ISOLATION && delta > 0) {
      throw new Error(`public reads triggered ${delta} model calls`);
    }
  } else {
    console.log("model isolation check skipped (FAKE_OPENAI_URL not configured or unreachable)");
  }
}
