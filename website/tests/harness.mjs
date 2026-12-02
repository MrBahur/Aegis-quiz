// Loads the web edition's real scripts into a Node `vm` context with just enough
// browser stubs to run the room engine and the renderers. Nothing touches the
// network: PeerJS, timers, audio and fetch are inert stand-ins.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import path from "node:path";
import vm from "node:vm";

const WEBSITE = path.join(path.dirname(fileURLToPath(import.meta.url)), "..");
const SCRIPTS = ["peer-schema.js", "heroes.js", "hero-icons.js", "app.js"];

function element(id) {
  const classes = new Set();
  return {
    id,
    innerHTML: "",
    textContent: "",
    dataset: {},
    classList: {
      add: (c) => classes.add(c),
      remove: (c) => classes.delete(c),
      toggle: (c, on) => ((on ?? !classes.has(c)) ? classes.add(c) : classes.delete(c)),
      contains: (c) => classes.has(c)
    },
    addEventListener() {},
    querySelectorAll: () => [],
    querySelector: () => null,
    focus() {}
  };
}

/** A fake PeerJS DataConnection that records what the host sends to it. */
export function fakeConn() {
  return {
    open: true,
    sent: [],
    send(msg) { this.sent.push(structuredClone(msg)); },
    on() {},
    close() { this.open = false; },
    lastState() { return [...this.sent].reverse().find((m) => m.type === "state"); }
  };
}

export function loadApp() {
  const view = element("view");
  const toastEl = element("toast");
  const counters = { audio: 0 };

  class Audio {
    constructor() { counters.audio++; this.preload = ""; this.src = ""; }
    addEventListener() {}
    play() { return Promise.resolve(); }
    pause() {}
  }
  class Peer {
    constructor() { this.open = false; this.destroyed = false; }
    on() {}
    connect() { return fakeConn(); }
    destroy() { this.destroyed = true; }
    reconnect() {}
  }

  const context = {
    console: { ...console, warn() {} },
    crypto: globalThis.crypto,
    performance,
    structuredClone,
    URL,
    URLSearchParams,
    AbortController,
    // Timers never fire: the tests move the room through its phases by hand.
    setTimeout: () => 0,
    clearTimeout() {},
    setInterval: () => 0,
    clearInterval() {},
    requestAnimationFrame: () => 0,
    fetch: () => Promise.reject(new Error("offline")),
    Audio,
    Peer,
    location: { search: "", origin: "https://aegis.test", pathname: "/", host: "aegis.test" },
    history: { replaceState() {} },
    navigator: {},
    confirm: () => true,
    matchMedia: () => ({ matches: true }),
    scrollTo() {},
    addEventListener() {},
    document: {
      activeElement: null,
      body: element("body"),
      getElementById: (id) => (id === "view" ? view : id === "toast" ? toastEl : null),
      addEventListener() {},
      createElement: element
    }
  };
  context.window = context;
  vm.createContext(context);
  for (const file of SCRIPTS) {
    vm.runInContext(readFileSync(path.join(WEBSITE, file), "utf8"), context, { filename: file });
  }
  // Top-level const/class bindings are visible to later scripts in the same context.
  const app = vm.runInContext(
    "({ ui, HostSession, ClientSession, renderRoomBody, render, PeerSchema, MAX_PLAYERS })",
    context
  );
  return { app, context, view, toastEl, counters };
}
