#!/usr/bin/env node
// Verifies that every quiz quote plays a hosted hero voice clip.
//
// Usage (from the repo root):
//   node website/scripts/verify-voice-audio.mjs                 # local manifest + files
//   node website/scripts/verify-voice-audio.mjs --base-url URL  # also fetch every clip from a deployed site
//
// Checks:
//   - every catalog quote has a manifest entry whose `quote` matches the catalog text exactly
//     (except heroes in SPOKEN_FALLBACK_HEROES, which the Dota 2 Wiki has no recordings for);
//   - every path is a safe relative MP3 path the Android resolver accepts;
//   - every file exists, matches its recorded SHA-256 and starts with valid MPEG audio frames;
//   - with --base-url, every clip returns HTTP 200, an audio Content-Type and the same bytes.

import { createHash } from "node:crypto";
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

// Kez and Ringmaster were released after the Fandom Dota 2 Wiki stopped hosting response audio.
const SPOKEN_FALLBACK_HEROES = new Set(["kez", "ringmaster"]);
// Must stay in sync with DotaVoiceResolver.clipPath on Android.
const CLIP_PATH = /^assets\/audio\/(?:dota-plus|hero-responses)\/[A-Za-z0-9_.%()-]+\.mp3$/;

const website = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const args = process.argv.slice(2);
const baseUrlArg = args.indexOf("--base-url");
const baseUrl = baseUrlArg >= 0 ? args[baseUrlArg + 1]?.replace(/\/?$/, "/") : null;

const errors = [];
const fail = (message) => errors.push(message);

const catalogSource = readFileSync(join(website, "heroes.js"), "utf8");
const heroes = JSON.parse(catalogSource.slice(catalogSource.indexOf("["), catalogSource.lastIndexOf("]") + 1));
const quiz = JSON.parse(readFileSync(join(website, "assets/audio/quiz-voices.json"), "utf8"));
const wheel = JSON.parse(readFileSync(join(website, "assets/audio/dota-plus/manifest.json"), "utf8")).entries;

// MPEG audio frame header: 11 sync bits, version != reserved, layer III, valid bitrate and sample rate.
const BITRATES = {
  1: [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],
  2: [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],
};
const SAMPLE_RATES = { 3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000] };

function frameLength(bytes, offset) {
  if (offset + 4 > bytes.length || bytes[offset] !== 0xff || (bytes[offset + 1] & 0xe0) !== 0xe0) return 0;
  const version = (bytes[offset + 1] >> 3) & 3; // 3 = MPEG-1, 2 = MPEG-2, 0 = MPEG-2.5
  const layer = (bytes[offset + 1] >> 1) & 3;   // 1 = Layer III
  const bitrateIndex = bytes[offset + 2] >> 4;
  const rateIndex = (bytes[offset + 2] >> 2) & 3;
  const padding = (bytes[offset + 2] >> 1) & 1;
  if (version === 1 || layer !== 1 || bitrateIndex === 0 || bitrateIndex === 15 || rateIndex === 3) return 0;
  const bitrate = BITRATES[version === 3 ? 1 : 2][bitrateIndex] * 1000;
  const sampleRate = SAMPLE_RATES[version][rateIndex];
  return Math.floor(((version === 3 ? 144 : 72) * bitrate) / sampleRate) + padding;
}

function mp3Problem(bytes) {
  if (bytes.length < 1024) return `only ${bytes.length} bytes`;
  let offset = 0;
  if (bytes[0] === 0x49 && bytes[1] === 0x44 && bytes[2] === 0x33) { // "ID3"
    offset = 10 + ((bytes[6] << 21) | (bytes[7] << 14) | (bytes[8] << 7) | bytes[9]);
  }
  while (offset < bytes.length && bytes[offset] === 0) offset++; // tolerate ID3 padding
  // Require three consecutive valid frames so a stray 0xFF byte can't pass.
  for (let frame = 0; frame < 3; frame++) {
    const length = frameLength(bytes, offset);
    if (!length) return `no valid MPEG Layer III frame at byte ${offset}`;
    offset += length;
  }
  return null;
}

// 1. Catalog coverage.
let fallbackQuotes = 0;
for (const hero of heroes) {
  hero.lines.forEach((quote, index) => {
    const id = `${hero.id}_${index + 1}`;
    const entry = quiz[id];
    if (SPOKEN_FALLBACK_HEROES.has(hero.id)) {
      fallbackQuotes++;
      if (entry) fail(`${id} now has a clip; remove ${hero.id} from SPOKEN_FALLBACK_HEROES`);
    } else if (!entry) {
      fail(`${id} has no voice clip: ${JSON.stringify(quote)}`);
    } else if (entry.quote !== quote) {
      fail(`${id} manifest quote ${JSON.stringify(entry.quote)} != catalog ${JSON.stringify(quote)}`);
    }
  });
}
const catalogIds = new Set(heroes.flatMap((h) => h.lines.map((_, i) => `${h.id}_${i + 1}`)));
for (const id of Object.keys(quiz)) if (!catalogIds.has(id)) fail(`${id} is in quiz-voices.json but not in the catalog`);

// 2. Files.
const clips = new Map(); // path -> sha256
for (const [label, entry] of [...Object.entries(quiz), ...wheel.map((e, i) => [`chat wheel #${i}`, e])]) {
  if (!CLIP_PATH.test(entry.path)) { fail(`${label}: unsafe or unsupported path ${entry.path}`); continue; }
  if (clips.has(entry.path) && clips.get(entry.path) !== entry.sha256) fail(`${entry.path}: conflicting hashes`);
  clips.set(entry.path, entry.sha256);
}
const quizPaths = new Set(Object.values(quiz).map((e) => e.path));
for (const [path, sha256] of clips) {
  const file = join(website, decodeURIComponent(path));
  if (!existsSync(file)) { fail(`${path}: file missing`); continue; }
  const bytes = readFileSync(file);
  const digest = createHash("sha256").update(bytes).digest("hex");
  if (digest !== sha256) fail(`${path}: SHA-256 ${digest} != manifest ${sha256}`);
  const problem = mp3Problem(bytes);
  if (problem) fail(`${path}: invalid MP3 (${problem})`);
}
for (const directory of ["dota-plus", "hero-responses"]) {
  for (const name of readdirSync(join(website, "assets/audio", directory))) {
    if (!name.endsWith(".mp3")) continue;
    const path = `assets/audio/${directory}/${encodeURIComponent(name).replace(/[!'()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`)}`;
    if (!clips.has(path)) fail(`${path}: not referenced by any manifest`);
  }
}

// 3. Deployed site.
let fetched = 0;
if (baseUrl) {
  const paths = [...quizPaths];
  const check = async (path) => {
    const url = new URL(path, baseUrl);
    for (let attempt = 1; ; attempt++) {
      try {
        const response = await fetch(url);
        const type = response.headers.get("content-type") || "";
        const bytes = Buffer.from(await response.arrayBuffer());
        if (response.status !== 200) throw new Error(`HTTP ${response.status}`);
        if (!/^audio\/(mpeg|mp3)\b/.test(type)) throw new Error(`Content-Type ${type}`);
        const local = readFileSync(join(website, decodeURIComponent(path)));
        if (!bytes.equals(local)) throw new Error(`served ${bytes.length} bytes that differ from the local file`);
        fetched++;
        return;
      } catch (error) {
        if (attempt === 5) { fail(`${url}: ${error.message}`); return; }
        await new Promise((r) => setTimeout(r, 2000 * attempt));
      }
    }
  };
  for (let i = 0; i < paths.length; i += 16) await Promise.all(paths.slice(i, i + 16).map(check));
}

const quotes = heroes.reduce((n, h) => n + h.lines.length, 0);
console.log(`Catalog: ${quotes} quotes, ${Object.keys(quiz).length} with hosted clips, ${fallbackQuotes} on the spoken fallback (${[...SPOKEN_FALLBACK_HEROES].join(", ")}).`);
console.log(`Files: ${clips.size} manifest clips exist, match their SHA-256 and contain valid MPEG Layer III frames.`);
if (baseUrl) console.log(`Deployed: ${fetched}/${quizPaths.size} quiz clips returned HTTP 200 with an MP3 content type and matching bytes from ${baseUrl}`);
if (errors.length) {
  console.error(`\n${errors.length} problem(s):\n- ${errors.slice(0, 50).join("\n- ")}`);
  process.exit(1);
}
console.log("OK");
