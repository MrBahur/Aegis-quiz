// Aegis Quiz TURN proxy (Cloudflare Worker).
//
// The web edition needs a TURN relay for players whose network blocks a direct
// WebRTC path. The TURN provider's API token must never reach the browser, so
// this Worker holds it as a Worker secret and hands each browser its own
// short-lived TURN credential from Cloudflare Realtime TURN.
//
// GET /ice  →  { iceServers: [...TURN entries], expiresAt: <epoch ms> }
//
// Bindings (see wrangler.toml):
//   TURN_KEY_ID          secret  Realtime → TURN Server → key "Turn Token ID"
//   TURN_KEY_API_TOKEN   secret  that key's API token
//   RATE_LIMITER         optional rate limit binding (per client IP)
//   ALLOWED_ORIGINS      comma-separated exact origins allowed by CORS
//   ALLOW_LOCALHOST      "true" also allows http://localhost:<port> and 127.0.0.1
//   CREDENTIAL_TTL_SECONDS  lifetime of each issued credential (max 48 h)

const CF_TURN_API = "https://rtc.live.cloudflare.com/v1/turn/keys";
const DEFAULT_TTL_SECONDS = 3 * 3600;
const MAX_TTL_SECONDS = 48 * 3600;
const LOCALHOST_ORIGIN = /^http:\/\/(localhost|127\.0\.0\.1|\[::1\])(:\d{1,5})?$/;

export function isAllowedOrigin(origin, env) {
  if (!origin) return false;
  const allowed = String(env.ALLOWED_ORIGINS || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  if (allowed.includes(origin)) return true;
  return env.ALLOW_LOCALHOST === "true" && LOCALHOST_ORIGIN.test(origin);
}

function corsHeaders(origin) {
  return {
    "Access-Control-Allow-Origin": origin,
    "Access-Control-Allow-Methods": "GET, OPTIONS",
    "Access-Control-Max-Age": "86400",
    Vary: "Origin"
  };
}

function json(body, status, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...extra }
  });
}

export function ttlSeconds(env) {
  const n = Number(env.CREDENTIAL_TTL_SECONDS);
  return Number.isInteger(n) && n >= 600 && n <= MAX_TTL_SECONDS ? n : DEFAULT_TTL_SECONDS;
}

const turnUrls = (server) => [].concat(server?.urls || []).map(String);

/**
 * Keeps only TURN entries that carry a credential (the site already has STUN),
 * and drops port-53 URLs, which some browsers refuse and which only slow ICE down.
 */
export function turnServersOnly(iceServers) {
  return (Array.isArray(iceServers) ? iceServers : [])
    .filter((s) => s && s.username && s.credential)
    .map((s) => ({ ...s, urls: turnUrls(s).filter((u) => /^turns?:/i.test(u) && !/:53(\?|$)/.test(u)) }))
    .filter((s) => s.urls.length);
}

async function generateIceServers(env) {
  const ttl = ttlSeconds(env);
  const res = await fetch(`${CF_TURN_API}/${encodeURIComponent(env.TURN_KEY_ID)}/credentials/generate-ice-servers`, {
    method: "POST",
    headers: { Authorization: `Bearer ${env.TURN_KEY_API_TOKEN}`, "Content-Type": "application/json" },
    body: JSON.stringify({ ttl })
  });
  if (!res.ok) throw new Error(`Cloudflare TURN credential request failed: HTTP ${res.status}`);
  const body = await res.json();
  const iceServers = turnServersOnly(body?.iceServers);
  if (!iceServers.length) throw new Error("Cloudflare TURN returned no TURN servers");
  // Report a slightly early expiry so clients refresh before the relay drops them.
  return { iceServers, expiresAt: Date.now() + (ttl - 60) * 1000 };
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const origin = request.headers.get("Origin");

    if (url.pathname !== "/ice") return json({ error: "Not found" }, 404);
    // Browsers always send Origin on cross-origin fetches. Requests without an
    // allowed one are refused and get no CORS headers.
    if (!isAllowedOrigin(origin, env)) return json({ error: "Origin not allowed" }, 403);
    const cors = corsHeaders(origin);

    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
    if (request.method !== "GET") return json({ error: "Method not allowed" }, 405, { ...cors, Allow: "GET, OPTIONS" });

    if (env.RATE_LIMITER) {
      const ip = request.headers.get("CF-Connecting-IP") || "unknown";
      const { success } = await env.RATE_LIMITER.limit({ key: ip });
      if (!success) return json({ error: "Too many requests" }, 429, { ...cors, "Retry-After": "60" });
    }

    if (!env.TURN_KEY_ID || !env.TURN_KEY_API_TOKEN) {
      return json({ error: "TURN proxy is not configured" }, 503, cors);
    }
    try {
      return json(await generateIceServers(env), 200, cors);
    } catch (err) {
      console.error(String(err));
      return json({ error: "TURN credentials unavailable" }, 502, cors);
    }
  }
};
