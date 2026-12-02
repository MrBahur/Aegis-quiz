import { test, beforeEach, afterEach } from "node:test";
import assert from "node:assert/strict";
import worker, { isAllowedOrigin, turnServersOnly, ttlSeconds } from "../src/index.js";

const PAGES = "https://mrbahur.github.io";
const STAGING_PATTERN = "https://*.aegis-quiz-staging.pages.dev";
const CF_RESPONSE = {
  iceServers: [
    { urls: ["stun:stun.cloudflare.com:3478", "stun:stun.cloudflare.com:53"] },
    {
      urls: [
        "turn:turn.cloudflare.com:3478?transport=udp",
        "turn:turn.cloudflare.com:53?transport=udp",
        "turns:turn.cloudflare.com:443?transport=tcp"
      ],
      username: "short-lived-user",
      credential: "short-lived-pass"
    }
  ]
};

function makeEnv(overrides = {}) {
  return {
    TURN_KEY_ID: "test-key-id",
    TURN_KEY_API_TOKEN: "test-api-token",
    ALLOWED_ORIGINS: PAGES,
    ALLOWED_ORIGIN_PATTERNS: STAGING_PATTERN,
    ALLOW_LOCALHOST: "true",
    CREDENTIAL_TTL_SECONDS: "10800",
    ...overrides
  };
}

let calls;
let upstreamStatus;
const realFetch = globalThis.fetch;
beforeEach(() => {
  calls = [];
  upstreamStatus = 201;
  globalThis.fetch = async (url, init = {}) => {
    calls.push({ url: String(url), init });
    if (upstreamStatus !== 201) return new Response("upstream error", { status: upstreamStatus });
    return Response.json(CF_RESPONSE, { status: 201 });
  };
});
afterEach(() => { globalThis.fetch = realFetch; });

const req = (origin, path = "/ice", method = "GET") =>
  new Request(`https://proxy.example${path}`, { method, headers: origin ? { Origin: origin } : {} });

test("origin allowlist", () => {
  const env = makeEnv();
  assert.equal(isAllowedOrigin(PAGES, env), true);
  assert.equal(isAllowedOrigin("http://localhost:8000", env), true);
  assert.equal(isAllowedOrigin("http://127.0.0.1:5173", env), true);
  assert.equal(isAllowedOrigin("https://evil.example", env), false);
  assert.equal(isAllowedOrigin("https://mrbahur.github.io.evil.example", env), false);
  assert.equal(isAllowedOrigin("http://localhost.evil.example", env), false);
  assert.equal(isAllowedOrigin("https://localhost:8000", env), false);
  assert.equal(isAllowedOrigin("null", env), false);
  assert.equal(isAllowedOrigin(null, env), false);
  assert.equal(isAllowedOrigin("http://localhost:8000", makeEnv({ ALLOW_LOCALHOST: "false" })), false);
});

test("staging pattern allows one-label preview subdomains only", () => {
  const env = makeEnv();
  assert.equal(isAllowedOrigin("https://feat-new-ui.aegis-quiz-staging.pages.dev", env), true);
  assert.equal(isAllowedOrigin("https://3f2a91bc.aegis-quiz-staging.pages.dev", env), true);
  // The project root is not covered by the pattern (list it in ALLOWED_ORIGINS if needed).
  assert.equal(isAllowedOrigin("https://aegis-quiz-staging.pages.dev", env), false);
  assert.equal(isAllowedOrigin("https://a.b.aegis-quiz-staging.pages.dev", env), false);
  assert.equal(isAllowedOrigin("http://feat.aegis-quiz-staging.pages.dev", env), false);
  assert.equal(isAllowedOrigin("https://feat.aegis-quiz-staging.pages.dev:8443", env), false);
  assert.equal(isAllowedOrigin("https://feat.aegis-quiz-staging.pages.dev.evil.example", env), false);
  assert.equal(isAllowedOrigin("https://feat.evil-aegis-quiz-staging.pages.dev", env), false);
  assert.equal(isAllowedOrigin("https://feat.aegis-quiz-stagingXpages.dev", env), false);
  assert.equal(isAllowedOrigin("https://-bad.aegis-quiz-staging.pages.dev", env), false);
});

test("overly broad or malformed patterns are ignored", () => {
  for (const pattern of ["https://*", "https://*.dev", "*", "https://*.*.pages.dev", "http://*.x.pages.dev", "https://a*.x.pages.dev"]) {
    const env = makeEnv({ ALLOWED_ORIGIN_PATTERNS: pattern });
    assert.equal(isAllowedOrigin("https://evil.example", env), false, pattern);
    assert.equal(isAllowedOrigin("https://feat.x.pages.dev", env), false, pattern);
    assert.equal(isAllowedOrigin("https://ab.x.pages.dev", env), false, pattern);
  }
});

test("staging preview origin gets CORS headers", async () => {
  const origin = "https://feat-new-ui.aegis-quiz-staging.pages.dev";
  const res = await worker.fetch(req(origin, "/ice", "OPTIONS"), makeEnv());
  assert.equal(res.status, 204);
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), origin);
});

test("rejects disallowed or missing origins without calling Cloudflare", async () => {
  for (const origin of ["https://evil.example", null]) {
    const res = await worker.fetch(req(origin), makeEnv());
    assert.equal(res.status, 403);
    assert.equal(res.headers.get("Access-Control-Allow-Origin"), null);
  }
  assert.equal(calls.length, 0);
});

test("preflight from allowed origin", async () => {
  const res = await worker.fetch(req(PAGES, "/ice", "OPTIONS"), makeEnv());
  assert.equal(res.status, 204);
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), PAGES);
  assert.equal(calls.length, 0);
});

test("unknown path is 404 and other methods are 405", async () => {
  assert.equal((await worker.fetch(req(PAGES, "/"), makeEnv())).status, 404);
  assert.equal((await worker.fetch(req(PAGES, "/ice", "POST"), makeEnv())).status, 405);
});

test("issues a short-lived credential without leaking the API token", async () => {
  const before = Date.now();
  const res = await worker.fetch(req(PAGES), makeEnv());
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), PAGES);
  assert.equal(res.headers.get("Cache-Control"), "no-store");
  const text = await res.text();
  assert.ok(!text.includes("test-api-token") && !text.includes("test-key-id"));
  const body = JSON.parse(text);
  assert.deepEqual(body.iceServers, [{
    urls: ["turn:turn.cloudflare.com:3478?transport=udp", "turns:turn.cloudflare.com:443?transport=tcp"],
    username: "short-lived-user",
    credential: "short-lived-pass"
  }]);
  assert.ok(body.expiresAt > before + 10000 * 1000 && body.expiresAt <= Date.now() + 10800 * 1000);

  assert.equal(calls.length, 1);
  const { url, init } = calls[0];
  assert.equal(url, "https://rtc.live.cloudflare.com/v1/turn/keys/test-key-id/credentials/generate-ice-servers");
  assert.equal(init.method, "POST");
  assert.equal(init.headers.Authorization, "Bearer test-api-token");
  assert.deepEqual(JSON.parse(init.body), { ttl: 10800 });
});

test("upstream failure returns 502 with CORS so the client falls back to STUN", async () => {
  upstreamStatus = 401;
  const res = await worker.fetch(req(PAGES), makeEnv());
  assert.equal(res.status, 502);
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), PAGES);
  assert.ok(!(await res.text()).includes("upstream error"));
});

test("missing secrets return 503", async () => {
  const res = await worker.fetch(req(PAGES), makeEnv({ TURN_KEY_API_TOKEN: undefined }));
  assert.equal(res.status, 503);
  assert.equal(calls.length, 0);
});

test("rate limiter returns 429 keyed by client IP", async () => {
  let key;
  const env = makeEnv({ RATE_LIMITER: { limit: async (o) => { key = o.key; return { success: false }; } } });
  const r = new Request("https://proxy.example/ice", { headers: { Origin: PAGES, "CF-Connecting-IP": "203.0.113.7" } });
  const res = await worker.fetch(r, env);
  assert.equal(res.status, 429);
  assert.equal(key, "203.0.113.7");
  assert.equal(calls.length, 0);
});

test("ttl is clamped to Cloudflare's 48 h maximum", () => {
  assert.equal(ttlSeconds({ CREDENTIAL_TTL_SECONDS: "3600" }), 3600);
  assert.equal(ttlSeconds({ CREDENTIAL_TTL_SECONDS: "999999" }), 10800);
  assert.equal(ttlSeconds({}), 10800);
});

test("turnServersOnly drops STUN, port 53 and credential-less entries", () => {
  assert.deepEqual(turnServersOnly(null), []);
  assert.deepEqual(turnServersOnly([{ urls: "turn:x:3478" }]), []);
  assert.deepEqual(turnServersOnly([{ urls: "turn:x:53", username: "u", credential: "p" }]), []);
});
