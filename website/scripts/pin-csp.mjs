#!/usr/bin/env node
// Checks the Content Security Policy in website/index.html and pins it for a deploy.
//
//   node website/scripts/pin-csp.mjs                    check the policy, then narrow connect-src
//                                                       to the origin of $TURN_CREDENTIALS_URL
//                                                       (or drop the dev entries if it is unset)
//   node website/scripts/pin-csp.mjs --check            only check the committed policy
//   node website/scripts/pin-csp.mjs --base-url <url>   check the policy a deployed site serves
//   --file <index.html>                                 pin or check another copy of the page
//                                                       (the staging deploy's site artifact)
//
// index.html allows https://*.workers.dev, http://localhost:* and http://127.0.0.1:*
// in connect-src so local runs can reach any TURN proxy (see website/README.md).
// A deployed site only needs its own proxy, so the deploy workflows pin it here.
import { readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import path from "node:path";

const INDEX = path.join(path.dirname(fileURLToPath(import.meta.url)), "..", "index.html");
export const DEV_CONNECT_SOURCES = ["https://*.workers.dev", "http://localhost:*", "http://127.0.0.1:*"];
const META = /<meta\s+http-equiv="Content-Security-Policy"\s+content="([^"]*)"\s*\/?>/gi;

/** Returns the policy string from the page's single CSP meta tag. */
export function readPolicy(html) {
  const found = [...html.matchAll(META)];
  if (found.length !== 1) throw new Error(`expected exactly one Content-Security-Policy meta tag, found ${found.length}`);
  const head = html.slice(0, html.search(/<\/head>/i));
  if (head.indexOf(found[0][0]) < 0) throw new Error("the Content-Security-Policy meta tag must be inside <head>");
  if (/<script\b/i.test(head.slice(0, head.indexOf(found[0][0])))) {
    throw new Error("the Content-Security-Policy meta tag must come before every <script>");
  }
  return found[0][1];
}

export function parsePolicy(policy) {
  const directives = new Map();
  for (const part of policy.split(";")) {
    const [name, ...sources] = part.trim().split(/\s+/).filter(Boolean);
    if (name) directives.set(name.toLowerCase(), sources);
  }
  return directives;
}

/** Throws if the policy is weaker than the site needs, or blocks one of its scripts. */
export function checkPolicy(html, { deployed = false } = {}) {
  const policy = readPolicy(html);
  const d = parsePolicy(policy);
  const scripts = d.get("script-src") || d.get("default-src");
  if (!scripts) throw new Error("script-src is missing");
  for (const unsafe of ["'unsafe-inline'", "'unsafe-eval'", "*", "https:", "http:", "data:", "blob:"]) {
    if (scripts.includes(unsafe)) throw new Error(`script-src must not allow ${unsafe}`);
  }
  if (!(d.get("object-src") || []).includes("'none'")) throw new Error("object-src must be 'none'");
  if (!d.get("base-uri")) throw new Error("base-uri is missing");
  // Every external script the page loads must be listed by its exact URL.
  for (const [, src] of html.matchAll(/<script\b[^>]*\bsrc="([^"]+)"/gi)) {
    if (/^https?:/i.test(src) && !scripts.includes(src)) throw new Error(`script-src does not allow ${src}`);
  }
  if (/<script\b(?![^>]*\bsrc=)[^>]*>\s*\S/i.test(html)) throw new Error("inline <script> blocks are blocked by the policy");
  if (/\son[a-z]+\s*=/i.test(html.replace(META, ""))) throw new Error("inline event handlers are blocked by the policy");
  const connect = d.get("connect-src") || [];
  for (const needed of ["https://0.peerjs.com", "wss://0.peerjs.com"]) {
    if (!connect.includes(needed)) throw new Error(`connect-src must allow the PeerJS broker (${needed})`);
  }
  if (deployed) {
    const dev = connect.filter((s) => DEV_CONNECT_SOURCES.includes(s));
    if (dev.length) throw new Error(`a deployed policy must not allow ${dev.join(", ")} (run pin-csp.mjs before deploying)`);
  }
  return policy;
}

/** Replaces the dev connect-src entries with the TURN proxy's origin (or nothing). */
export function pinPolicy(html, turnUrl) {
  let origin = "";
  if (turnUrl) {
    const url = new URL(turnUrl);
    if (url.protocol !== "https:") throw new Error("TURN_CREDENTIALS_URL must be an https URL");
    origin = url.origin;
  }
  const policy = readPolicy(html);
  const pinned = policy
    .split(";")
    .map((part) => {
      const [name, ...sources] = part.trim().split(/\s+/).filter(Boolean);
      if (!name) return "";
      if (name.toLowerCase() !== "connect-src") return [name, ...sources].join(" ");
      const kept = sources.filter((s) => !DEV_CONNECT_SOURCES.includes(s));
      if (origin && !kept.includes(origin)) kept.push(origin);
      return [name, ...kept].join(" ");
    })
    .filter(Boolean)
    .join("; ");
  return html.replace(META, (tag) => tag.replace(policy, pinned));
}

async function main(args) {
  const baseIdx = args.indexOf("--base-url");
  if (baseIdx >= 0) {
    const base = args[baseIdx + 1];
    if (!base) throw new Error("--base-url needs a URL");
    const res = await fetch(new URL("index.html", base.endsWith("/") ? base : `${base}/`), { cache: "no-store" });
    if (!res.ok) throw new Error(`index.html: HTTP ${res.status}`);
    const policy = checkPolicy(await res.text(), { deployed: true });
    const turn = process.env.TURN_CREDENTIALS_URL;
    if (turn && !parsePolicy(policy).get("connect-src").includes(new URL(turn).origin)) {
      throw new Error(`the deployed connect-src does not allow the TURN proxy ${new URL(turn).origin}`);
    }
    console.log(`Deployed Content-Security-Policy OK: ${policy}`);
    return;
  }
  const fileIdx = args.indexOf("--file");
  if (fileIdx >= 0 && !args[fileIdx + 1]) throw new Error("--file needs a path");
  const file = fileIdx >= 0 ? path.resolve(args[fileIdx + 1]) : INDEX;
  const html = await readFile(file, "utf8");
  checkPolicy(html);
  if (args.includes("--check")) {
    console.log("Content-Security-Policy OK");
    return;
  }
  const pinned = pinPolicy(html, process.env.TURN_CREDENTIALS_URL || "");
  const policy = checkPolicy(pinned, { deployed: true });
  await writeFile(file, pinned);
  console.log(`Pinned Content-Security-Policy: ${policy}`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch((err) => {
    console.error(`::error::${err.message}`);
    process.exit(1);
  });
}
