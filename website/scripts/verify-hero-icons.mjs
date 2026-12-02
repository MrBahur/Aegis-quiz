#!/usr/bin/env node
// Verifies the locally hosted hero minimap icons written by scripts/download-hero-icons.py.
//
// Usage (from the repo root):
//   node website/scripts/verify-hero-icons.mjs                 # offline: manifest + files
//   node website/scripts/verify-hero-icons.mjs --online        # also re-check custom-icon priority on the Wiki
//   node website/scripts/verify-hero-icons.mjs --base-url URL  # also fetch every icon from a deployed site
//
// Checks:
//   - every catalog hero has an icon, except heroes in ICONLESS_HEROES (no icon on the Wiki);
//   - every path is website/assets/images/hero-minimap-icons/<hero id>.png;
//   - every file exists, matches its SHA-256 and fully decodes as a PNG (chunk CRCs, IHDR, IDAT size);
//   - website/hero-icons.js and the Android asset copies match the manifest;
//   - a hero uses a custom icon whenever it has candidates, preferring the non-"Alt" one;
//   - Liquipedia icons come from liquipedia.net and are listed in manifest.sources.liquipedia;
//   - with --online, the Wiki's custom category lists no hero that the manifest gives a standard icon,
//     and the Dota 2 Wiki still has no real icon for any hero that uses a Liquipedia one;
//   - with --base-url, every icon returns HTTP 200, an image/png Content-Type and the same bytes.

import { createHash } from "node:crypto";
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { inflateSync } from "node:zlib";

// Heroes allowed to have no icon (the UI shows initials). Currently every hero has one:
// Ringmaster's Dota 2 Wiki file redirects to a generic "Unknown icon", so its icon comes from Liquipedia.
const ICONLESS_HEROES = new Set();
const ICON_DIR = "assets/images/hero-minimap-icons";
const CUSTOM_CATEGORY = "Category:Custom_hero_minimap_icons";

const website = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const android = resolve(website, "../app/src/main/assets/hero-minimap-icons");
const args = process.argv.slice(2);
const online = args.includes("--online");
const baseUrlArg = args.indexOf("--base-url");
const baseUrl = baseUrlArg >= 0 ? args[baseUrlArg + 1]?.replace(/\/?$/, "/") : null;

const errors = [];
const fail = (message) => errors.push(message);

const catalogSource = readFileSync(join(website, "heroes.js"), "utf8");
const heroes = JSON.parse(catalogSource.slice(catalogSource.indexOf("["), catalogSource.lastIndexOf("]") + 1));
const manifest = JSON.parse(readFileSync(join(website, ICON_DIR, "manifest.json"), "utf8"));
const icons = manifest.icons;
const moduleSource = readFileSync(join(website, "hero-icons.js"), "utf8");
const webModule = JSON.parse(moduleSource.slice(moduleSource.indexOf("{"), moduleSource.lastIndexOf("}") + 1));

// ---------- PNG decoding ----------
const CRC_TABLE = Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});
function crc32(bytes) {
  let c = 0xffffffff;
  for (const byte of bytes) c = CRC_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
const CHANNELS = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 };
const ADAM7 = [[0, 0, 8, 8], [4, 0, 8, 8], [0, 4, 4, 8], [2, 0, 4, 4], [0, 2, 2, 4], [1, 0, 2, 2], [0, 1, 1, 2]];

/** Decodes the whole PNG structure; returns { width, height } or throws with the problem. */
function decodePng(bytes) {
  const signature = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
  if (bytes.length < 8 || signature.some((b, i) => bytes[i] !== b)) throw new Error("missing PNG signature");
  let offset = 8, header = null, ended = false;
  const idat = [];
  while (offset + 12 <= bytes.length && !ended) {
    const length = bytes.readUInt32BE(offset);
    const type = bytes.toString("latin1", offset + 4, offset + 8);
    const end = offset + 12 + length;
    if (end > bytes.length) throw new Error(`truncated ${type} chunk`);
    if (crc32(bytes.subarray(offset + 4, offset + 8 + length)) !== bytes.readUInt32BE(offset + 8 + length)) {
      throw new Error(`bad CRC in ${type} chunk`);
    }
    const data = bytes.subarray(offset + 8, offset + 8 + length);
    if (type === "IHDR") {
      header = { width: data.readUInt32BE(0), height: data.readUInt32BE(4), depth: data[8], color: data[9], interlace: data[12] };
    } else if (type === "IDAT") idat.push(data);
    else if (type === "IEND") ended = true;
    offset = end;
  }
  if (!header || !ended || !idat.length) throw new Error("missing IHDR, IDAT or IEND");
  const { width, height, depth, color, interlace } = header;
  if (!width || !height || !CHANNELS[color]) throw new Error(`unsupported IHDR ${JSON.stringify(header)}`);
  const rowBytes = (w) => 1 + Math.ceil((w * CHANNELS[color] * depth) / 8);
  const passes = interlace ? ADAM7 : [[0, 0, 1, 1]];
  let expected = 0;
  const rows = [];
  for (const [x0, y0, dx, dy] of passes) {
    const w = Math.ceil((width - x0) / dx), h = Math.ceil((height - y0) / dy);
    if (w > 0 && h > 0) for (let y = 0; y < h; y++) { rows.push(expected); expected += rowBytes(w); }
  }
  const pixels = inflateSync(Buffer.concat(idat));
  if (pixels.length !== expected) throw new Error(`image data is ${pixels.length} bytes, expected ${expected}`);
  if (rows.some((start) => pixels[start] > 4)) throw new Error("invalid scanline filter");
  return { width, height };
}

// ---------- 1. Coverage and priority ----------
const heroIds = new Set(heroes.map((h) => h.id));
for (const hero of heroes) {
  const entry = icons[hero.id];
  if (ICONLESS_HEROES.has(hero.id)) {
    if (entry) fail(`${hero.id} now has an icon; remove it from ICONLESS_HEROES`);
    if (!manifest.missing.includes(hero.id)) fail(`${hero.id} should be listed in manifest.missing`);
    continue;
  }
  if (!entry) { fail(`${hero.id} (${hero.name}) has no minimap icon`); continue; }
  if (entry.hero !== hero.name) fail(`${hero.id}: manifest hero ${entry.hero} != catalog ${hero.name}`);
  const candidates = entry.customCandidates || [];
  if (candidates.length) {
    // "<Item> Alt <Hero> minimap icon.png" is an alternate style of the same cosmetic.
    const isAlt = (name) => name.endsWith(` Alt ${hero.name} minimap icon.png`);
    if (entry.kind !== "custom") fail(`${hero.id} has custom icons ${JSON.stringify(candidates)} but uses ${entry.kind}`);
    if (entry.wikiFile !== candidates[0]) fail(`${hero.id} uses ${entry.wikiFile}, not the preferred custom icon ${candidates[0]}`);
    if (isAlt(candidates[0]) && candidates.some((name) => !isAlt(name))) fail(`${hero.id} prefers an Alt icon over a main custom icon`);
  } else if (entry.kind === "custom") fail(`${hero.id} is marked custom without candidates`);
  else if (entry.kind === "liquipedia") {
    const page = manifest.sources.liquipedia?.[hero.id];
    if (!page || page !== `https://liquipedia.net/commons/File:${entry.wikiFile.replaceAll(" ", "_")}`) {
      fail(`${hero.id}: Liquipedia file ${entry.wikiFile} is not listed in manifest.sources.liquipedia`);
    }
    if (!/^https:\/\/liquipedia\.net\/commons\/images\/[0-9a-f]\/[0-9a-f]{2}\/[^/?]+\.png$/.test(entry.source)) {
      fail(`${hero.id}: unexpected Liquipedia source ${entry.source}`);
    }
  } else if (entry.wikiFile !== `${hero.name} minimap icon.png`) fail(`${hero.id}: unexpected standard file ${entry.wikiFile}`);
}
for (const id of Object.keys(icons)) if (!heroIds.has(id)) fail(`${id} is in the icon manifest but not in the catalog`);

// ---------- 2. Files ----------
let decoded = 0;
for (const [id, entry] of Object.entries(icons)) {
  const expectedPath = `${ICON_DIR}/${id}.png`;
  if (!/^[a-z0-9_]+$/.test(id) || entry.path !== expectedPath) { fail(`${id}: unsafe or unexpected path ${entry.path}`); continue; }
  if (webModule[id] !== entry.path) fail(`${id}: hero-icons.js has ${webModule[id]}, manifest has ${entry.path}`);
  const file = join(website, entry.path);
  if (!existsSync(file)) { fail(`${entry.path}: file missing`); continue; }
  const bytes = readFileSync(file);
  if (!bytes.length) { fail(`${entry.path}: empty file`); continue; }
  const digest = createHash("sha256").update(bytes).digest("hex");
  if (digest !== entry.sha256) fail(`${entry.path}: SHA-256 ${digest} != manifest ${entry.sha256}`);
  try {
    const { width, height } = decodePng(bytes);
    if (width !== entry.width || height !== entry.height) fail(`${entry.path}: ${width}x${height} != manifest ${entry.width}x${entry.height}`);
    decoded++;
  } catch (error) {
    fail(`${entry.path}: invalid PNG (${error.message})`);
  }
  const copy = join(android, `${id}.png`);
  if (!existsSync(copy)) fail(`app/src/main/assets/hero-minimap-icons/${id}.png: Android copy missing`);
  else if (!readFileSync(copy).equals(bytes)) fail(`app/src/main/assets/hero-minimap-icons/${id}.png: differs from the website copy`);
}
for (const id of Object.keys(webModule)) if (!icons[id]) fail(`${id} is in hero-icons.js but not in the manifest`);
for (const [dir, label] of [[join(website, ICON_DIR), ICON_DIR], [android, "app/src/main/assets/hero-minimap-icons"]]) {
  for (const name of readdirSync(dir)) {
    if (name === "manifest.json" && dir !== android) continue;
    if (!name.endsWith(".png") || !icons[name.slice(0, -4)]) fail(`${label}/${name}: not referenced by the manifest`);
  }
}

// ---------- 3. Wiki custom-icon priority ----------
let customChecked = 0;
let liquipediaChecked = 0;
if (online) {
  const params = new URLSearchParams({
    action: "query", list: "categorymembers", cmtitle: CUSTOM_CATEGORY, cmtype: "file",
    cmlimit: "500", format: "json", formatversion: "2"
  });
  const response = await fetch(`https://dota2.fandom.com/api.php?${params}`, {
    headers: { "User-Agent": "AegisQuizAssetVerifier/1.0" }
  });
  const members = (await response.json()).query.categorymembers.map((m) => m.title.replace(/^File:/, ""));
  const byLength = [...heroes].sort((a, b) => b.name.length - a.name.length);
  for (const name of members) {
    const stem = name.replace(/ minimap icon\.png$/, "");
    const hero = byLength.find((h) => stem.endsWith(` ${h.name}`));
    if (!hero) continue; // a cosmetic for a hero that isn't in the quiz catalog
    customChecked++;
    const entry = icons[hero.id];
    if (!entry || entry.kind !== "custom") fail(`${hero.id}: Wiki has custom icon ${name} but the manifest uses ${entry?.kind ?? "none"}`);
    else if (!entry.customCandidates.includes(name)) fail(`${hero.id}: custom icon ${name} is missing from customCandidates; re-run the importer`);
  }
  // Liquipedia is only a fallback: fail once the Dota 2 Wiki has a real icon for that hero.
  for (const hero of heroes.filter((h) => icons[h.id]?.kind === "liquipedia")) {
    const title = `File:${hero.name} minimap icon.png`;
    const query = new URLSearchParams({ action: "query", titles: title, prop: "imageinfo", iiprop: "url", format: "json", formatversion: "2" });
    const data = await (await fetch(`https://dota2.fandom.com/api.php?${query}`, { headers: { "User-Agent": "AegisQuizAssetVerifier/1.0" } })).json();
    const url = data.query.pages[0].imageinfo?.[0]?.url || "";
    const stored = decodeURIComponent(new URL(url || "https://x/").pathname).split("/").reverse().find((s) => s.endsWith(".png"));
    if (stored === `${hero.name} minimap icon.png`.replaceAll(" ", "_")) {
      fail(`${hero.id}: the Dota 2 Wiki now has ${title}; re-run the importer to prefer it over Liquipedia`);
    }
    liquipediaChecked++;
  }
}

// ---------- 4. Deployed site ----------
let fetched = 0;
if (baseUrl) {
  const check = async ([id, entry]) => {
    const url = new URL(entry.path, baseUrl);
    for (let attempt = 1; ; attempt++) {
      try {
        const response = await fetch(url);
        const type = response.headers.get("content-type") || "";
        const bytes = Buffer.from(await response.arrayBuffer());
        if (response.status !== 200) throw new Error(`HTTP ${response.status}`);
        if (!/^image\/png\b/.test(type)) throw new Error(`Content-Type ${type}`);
        if (!bytes.equals(readFileSync(join(website, entry.path)))) throw new Error(`served bytes differ for ${id}`);
        fetched++;
        return;
      } catch (error) {
        if (attempt === 5) { fail(`${url}: ${error.message}`); return; }
        await new Promise((r) => setTimeout(r, 2000 * attempt));
      }
    }
  };
  const entries = Object.entries(icons);
  for (let i = 0; i < entries.length; i += 16) await Promise.all(entries.slice(i, i + 16).map(check));
}

const kinds = Object.values(icons).reduce((acc, e) => ({ ...acc, [e.kind]: (acc[e.kind] || 0) + 1 }), {});
console.log(`Catalog: ${heroes.length} heroes, ${Object.keys(icons).length} with icons (${Object.entries(kinds).map(([k, n]) => `${n} ${k}`).join(", ")}), ${ICONLESS_HEROES.size} on the initials fallback${ICONLESS_HEROES.size ? ` (${[...ICONLESS_HEROES].join(", ")})` : ""}.`);
console.log(`Files: ${decoded} icons exist, are non-empty, match their SHA-256, decode as PNGs and match the Android copies.`);
if (online) {
  console.log(`Wiki: all ${customChecked} custom minimap icons for catalog heroes are recorded, and those heroes use a custom icon.`);
  console.log(`Wiki: ${liquipediaChecked} hero(es) using a Liquipedia icon still have no Dota 2 Wiki icon.`);
}
if (baseUrl) console.log(`Deployed: ${fetched}/${Object.keys(icons).length} icons returned HTTP 200 with image/png and matching bytes from ${baseUrl}`);
if (errors.length) {
  console.error(`\n${errors.length} problem(s):\n- ${errors.slice(0, 50).join("\n- ")}`);
  process.exit(1);
}
console.log("OK");
