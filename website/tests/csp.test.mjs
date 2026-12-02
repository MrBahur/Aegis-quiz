// Tests for the Content Security Policy in website/index.html and the deploy-time
// pinning in website/scripts/pin-csp.mjs.
// Run: node --test "website/tests/*.test.mjs"
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { checkPolicy, parsePolicy, pinPolicy, readPolicy } from "../scripts/pin-csp.mjs";

const html = readFileSync(new URL("../index.html", import.meta.url), "utf8");

test("the committed policy allows the site's scripts and nothing inline", () => {
  const d = parsePolicy(checkPolicy(html));
  assert.deepEqual(d.get("script-src"), ["'self'", "https://cdn.jsdelivr.net/npm/peerjs@1.5.4/dist/peerjs.min.js"]);
  assert.deepEqual(d.get("object-src"), ["'none'"]);
  for (const src of ["peer-schema.js", "config.js", "heroes.js", "hero-icons.js", "assets/qr/qr-encoder.js", "app.js"]) {
    assert.ok(html.includes(`<script src="${src}"></script>`), src);
  }
  // peer-schema.js must load before app.js, which reads window.AegisPeerSchema.
  assert.ok(html.indexOf('src="peer-schema.js"') < html.indexOf('src="app.js"'));
});

test("pinning narrows connect-src to the TURN proxy origin", () => {
  const pinned = pinPolicy(html, "https://aegis-quiz-turn-proxy.example.workers.dev/ice");
  const connect = parsePolicy(checkPolicy(pinned, { deployed: true })).get("connect-src");
  assert.deepEqual(connect, ["'self'", "https://0.peerjs.com", "wss://0.peerjs.com", "https://aegis-quiz-turn-proxy.example.workers.dev"]);
  // Everything else is unchanged.
  const before = parsePolicy(readPolicy(html));
  const after = parsePolicy(readPolicy(pinned));
  for (const [name, sources] of before) if (name !== "connect-src") assert.deepEqual(after.get(name), sources, name);
});

test("pinning with no TURN proxy drops the dev entries", () => {
  const connect = parsePolicy(checkPolicy(pinPolicy(html, ""), { deployed: true })).get("connect-src");
  assert.deepEqual(connect, ["'self'", "https://0.peerjs.com", "wss://0.peerjs.com"]);
});

test("a deploy check refuses an unpinned or weakened policy", () => {
  assert.throws(() => checkPolicy(html, { deployed: true }), /must not allow/);
  assert.throws(() => pinPolicy(html, "http://insecure.example/ice"), /https/);
  const inline = html.replace("script-src 'self'", "script-src 'self' 'unsafe-inline'");
  assert.throws(() => checkPolicy(inline), /unsafe-inline/);
  const otherCdn = html.replace('<script src="config.js">', '<script src="https://cdn.example/x.js"></script>\n  <script src="config.js">');
  assert.throws(() => checkPolicy(otherCdn), /does not allow https:\/\/cdn\.example/);
  const inlineScript = html.replace("</body>", "<script>alert(1)</script></body>");
  assert.throws(() => checkPolicy(inlineScript), /inline <script>/);
  const noMeta = html.replace(/<meta http-equiv="Content-Security-Policy"[^>]*>/, "");
  assert.throws(() => checkPolicy(noMeta), /exactly one/);
});
