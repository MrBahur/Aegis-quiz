// Loads the real APK-served browser page (app/src/main/assets/web/index.html) into a Node `vm`
// context with a scripted fetch, fake timers and in-memory storage. Nothing touches the network.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import path from "node:path";
import vm from "node:vm";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const PAGE = path.join(HERE, "..", "..", "main", "assets", "web", "index.html");
export const RANK_FIXTURE = JSON.parse(
  readFileSync(path.join(HERE, "..", "resources", "fixtures", "rank-ties.json"), "utf8")
);

function pageScript() {
  const html = readFileSync(PAGE, "utf8");
  const match = html.match(/<script>([\s\S]*?)<\/script>/);
  if (!match) throw new Error("no inline script in index.html");
  return match[1];
}

function memoryStorage(seed = {}) {
  const map = new Map(Object.entries(seed));
  return {
    map,
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(k, String(v)),
    removeItem: (k) => map.delete(k)
  };
}

export const flush = async (rounds = 8) => {
  for (let i = 0; i < rounds; i++) await new Promise((r) => setImmediate(r));
};

/**
 * @param {object} opts
 * @param {(req) => ({status, body} | {status, raw} | Promise | never)} opts.handler answers each fetch
 * @param {string} [opts.search] location.search
 * @param {object} [opts.session] sessionStorage seed
 * @param {object} [opts.local] localStorage seed
 * @param {string[]} [opts.played] when given, a fake Audio that records every src it plays
 */
export function loadPage({ handler, search = "", session = {}, local = {}, host = "192.168.1.20:8080", played } = {}) {
  let now = 1000;
  let timerSeq = 0;
  const timers = new Map();
  const requests = [];
  const listeners = {};
  const docListeners = {};
  const probeBanner = { innerHTML: "" };
  const app = {
    innerHTML: "",
    addEventListener(type, fn) { (listeners[type] ||= []).push(fn); }
  };
  const ctx = {
    __AEGIS_LAN_TEST__: true,
    console,
    URLSearchParams,
    AbortController,
    JSON,
    location: { search, host },
    localStorage: memoryStorage(local),
    sessionStorage: memoryStorage(session),
    performance: { now: () => now },
    HTMLInputElement: class {},
    HTMLTextAreaElement: class {},
    setTimeout(fn, ms = 0) {
      const id = ++timerSeq;
      timers.set(id, { fn, at: now + ms });
      return id;
    },
    clearTimeout(id) { timers.delete(id); },
    setInterval() { return 0; },
    document: {
      getElementById(id) {
        if (id === "app") return app;
        if (id === "probeBanner" && app.innerHTML.includes('id="probeBanner"')) return probeBanner;
        return null;
      },
      addEventListener(type, fn) { (docListeners[type] ||= []).push(fn); }
    },
    async fetch(url, init = {}) {
      const req = {
        url,
        method: init.method || "GET",
        headers: { ...(init.headers || {}) },
        body: init.body ? JSON.parse(init.body) : undefined,
        signal: init.signal
      };
      requests.push(req);
      if (init.signal && init.signal.aborted) throw new Error("aborted");
      const res = await handler(req);
      if (init.signal && init.signal.aborted) throw new Error("aborted");
      const text = res.raw !== undefined ? res.raw : JSON.stringify(res.body);
      return { status: res.status ?? 200, text: async () => text };
    }
  };
  if (played) {
    ctx.Audio = class {
      constructor() { this.src = ""; this.preload = ""; }
      play() { played.push(this.src); return Promise.resolve(); }
      pause() {}
    };
  }
  ctx.window = ctx;
  vm.createContext(ctx);
  vm.runInContext(pageScript(), ctx, { filename: "index.html" });
  const api = ctx.__aegisLan;

  return {
    api,
    state: api.state,
    ctx,
    app,
    probeBanner,
    requests,
    /** Moves the fake clock and runs every timer that falls due, in order. */
    async advance(ms) {
      const until = now + ms;
      for (;;) {
        const due = [...timers.entries()].filter(([, t]) => t.at <= until).sort((a, b) => a[1].at - b[1].at)[0];
        if (!due) break;
        timers.delete(due[0]);
        now = Math.max(now, due[1].at);
        due[1].fn();
        await flush();
      }
      now = until;
    },
    input(id, value) {
      (listeners.input || []).forEach((fn) => fn({ target: { id, value } }));
    },
    click(selectorId, dataset) {
      const target = {
        dataset: dataset || {},
        closest(sel) {
          if (sel === `#${selectorId}`) return this;
          if (dataset && sel === "[data-answer]" && "answer" in dataset) return this;
          if (dataset && sel === "[data-crest]" && "crest" in dataset) return this;
          return null;
        }
      };
      (listeners.click || []).forEach((fn) => fn({ target }));
    }
  };
}

export const CODE = "ABC123";
export const TOKEN = "tok_abcdefghijklmnop";
export const ME = "web_me";

export function probeOk(extra = {}) {
  return { status: 200, body: { ok: true, code: CODE, status: "LOBBY", playerCount: 1, maxPlayers: 40, hostName: "Host", ...extra } };
}

export function joinOk(extra = {}) {
  return { status: 200, body: { ok: true, playerId: ME, token: TOKEN, roomCode: CODE, matchGeneration: 1, protocol: 2, ...extra } };
}

export function player(uid, extra = {}) {
  return { uid, displayName: uid, avatar: "STRENGTH", clientType: "WEB", score: 0, streak: 0, bestStreak: 0, correctCount: 0, answered: false, connected: true, ...extra };
}

export function snapshot(extra = {}) {
  return {
    ok: true,
    code: CODE,
    hostName: "Host",
    status: "LOBBY",
    roundCount: 5,
    timeLimitSec: 20,
    currentQuestionIndex: 0,
    matchGeneration: 1,
    remainingMs: 0,
    phaseMs: 0,
    players: [player(ME, { displayName: "Me" }), player("other", { displayName: "Other", clientType: "APP" })],
    ...extra
  };
}

export const QUESTION = {
  quote: "Magic is an abomination.",
  choices: ["Anti-Mage", "Axe", "Bane", "Lina"],
  choiceIds: ["antimage", "axe", "bane", "lina"]
};
