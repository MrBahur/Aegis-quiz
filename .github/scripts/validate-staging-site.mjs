#!/usr/bin/env node
// Validates the staging site artifact before the credentialed upload in
// deploy-website-staging.yml. The artifact is built from an untrusted ref, so
// it is treated as static data: only plain files with static-asset extensions
// and safe names. Anything Cloudflare Pages would run or treat as config
// (`_worker.js`, `_routes.json`, `_headers`, `_redirects`, dotfiles) is
// rejected, as are symlinks and special files.
//
// This script runs from the trusted workflow ref, never from the artifact.
// Usage: node .github/scripts/validate-staging-site.mjs <site-dir>
import { lstatSync, readdirSync } from "node:fs";
import { join } from "node:path";

const MAX_FILES = 20000; // Cloudflare Pages per-deployment file limit
const MAX_FILE_BYTES = 25 * 1024 * 1024; // Cloudflare Pages per-file limit
const MAX_TOTAL_BYTES = 500 * 1024 * 1024;
const MAX_DEPTH = 8;
// Starts with a letter or digit, so `_worker.js`, `_routes.json`, `_headers`,
// `_redirects`, dotfiles, `..` and empty segments all fail.
const SEGMENT = /^[A-Za-z0-9][A-Za-z0-9._@+-]{0,127}$/;
const EXTENSIONS = new Set([
  "html", "css", "js", "mjs", "json", "webmanifest", "txt", "md",
  "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico",
  "mp3", "ogg", "wav", "m4a",
  "woff", "woff2",
]);

const root = process.argv[2];
if (!root) {
  console.error("usage: validate-staging-site.mjs <site-dir>");
  process.exit(2);
}

const errors = [];
let files = 0;
let totalBytes = 0;

function walk(dir, rel, depth) {
  if (depth > MAX_DEPTH) {
    errors.push(`${rel || "."}: nested deeper than ${MAX_DEPTH} directories`);
    return;
  }
  for (const name of readdirSync(dir).sort()) {
    const path = rel ? `${rel}/${name}` : name;
    if (!SEGMENT.test(name)) {
      errors.push(`${path}: name not allowed (letters, digits and . _ @ + - only; must not start with . or _)`);
      continue;
    }
    const st = lstatSync(join(dir, name));
    if (st.isSymbolicLink()) {
      errors.push(`${path}: symlinks are not allowed`);
    } else if (st.isDirectory()) {
      walk(join(dir, name), path, depth + 1);
    } else if (st.isFile()) {
      const dot = name.lastIndexOf(".");
      const ext = dot > 0 ? name.slice(dot + 1).toLowerCase() : "";
      if (!EXTENSIONS.has(ext)) errors.push(`${path}: file type ".${ext}" is not a static asset type`);
      if (st.size > MAX_FILE_BYTES) errors.push(`${path}: ${st.size} bytes exceeds ${MAX_FILE_BYTES}`);
      files += 1;
      totalBytes += st.size;
    } else {
      errors.push(`${path}: not a regular file or directory`);
    }
  }
}

let rootStat;
try {
  rootStat = lstatSync(root);
} catch {
  console.error(`::error::${root} does not exist`);
  process.exit(1);
}
if (!rootStat.isDirectory() || rootStat.isSymbolicLink()) {
  console.error(`::error::${root} is not a directory`);
  process.exit(1);
}

walk(root, "", 0);

let hasIndex = false;
try {
  hasIndex = lstatSync(join(root, "index.html")).isFile();
} catch {}
if (!hasIndex) errors.push("index.html: missing at the site root");
if (files > MAX_FILES) errors.push(`${files} files exceeds ${MAX_FILES}`);
if (totalBytes > MAX_TOTAL_BYTES) errors.push(`${totalBytes} bytes in total exceeds ${MAX_TOTAL_BYTES}`);

if (errors.length) {
  for (const e of errors.slice(0, 50)) console.error(`::error::Staging artifact rejected: ${e}`);
  if (errors.length > 50) console.error(`::error::...and ${errors.length - 50} more`);
  process.exit(1);
}
console.log(`Staging artifact OK: ${files} static files, ${(totalBytes / 1048576).toFixed(1)} MiB.`);
