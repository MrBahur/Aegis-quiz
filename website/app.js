/*
 * Aegis Quiz — web edition.
 *
 * A static, server-less port of the Android app. The Host's browser tab is the
 * authoritative game engine (same role as LiveRoomViewModel in host mode), and
 * players connect to it peer-to-peer over WebRTC data channels via PeerJS.
 * The only third-party services are the free public PeerJS broker (used just to
 * introduce browsers to each other) and the STUN/TURN servers in ICE_SERVERS.
 */
"use strict";

// ---------------------------------------------------------------------------
// Constants & helpers
// ---------------------------------------------------------------------------

const HEROES = window.AEGIS_HEROES || [];
const PEER_PREFIX = "aegisquiz-v1-";

// WebRTC ICE servers. STUN lets two devices find a direct path to each other,
// which works on most home Wi-Fi networks. A TURN relay is the only way through
// when no direct path exists: a phone on mobile data, guest or office Wi-Fi with
// client isolation, or strict/carrier-grade NAT. The TURN relays PeerJS used to
// bundle (*.turn.peerjs.com) have been shut down. Add a static TURN entry here
// ({ urls: "turn:host:3478", username: "...", credential: "..." }), or set
// TURN_CREDENTIALS_URL below.
const ICE_SERVERS = [
  { urls: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] },
  { urls: "stun:stun.cloudflare.com:3478" }
];
// Optional endpoint that returns TURN servers, appended to ICE_SERVERS. It is
// the URL of the turn-proxy Cloudflare Worker (../turn-proxy), which keeps the
// TURN provider key server-side and returns a short-lived credential as
// { iceServers: [...], expiresAt: <ms> }. A plain JSON array also works. The
// deploy workflow writes it into config.js from the TURN_CREDENTIALS_URL
// repository variable. Locally it is empty (STUN only) unless you edit config.js.
const TURN_CREDENTIALS_URL = String(window.AEGIS_CONFIG?.turnCredentialsUrl || "");
const JOIN_TIMEOUT_MS = 15000;
const ICE_TIMEOUT_MS = 30000;
const ICE_REFRESH_MARGIN_MS = 30 * 60 * 1000;
const ICE_RETRY_MS = 5 * 60 * 1000;

const isTurn = (server) => [].concat(server?.urls || []).some((u) => /^turns?:/i.test(String(u)));
let iceServersPromise = null;
let hasTurn = ICE_SERVERS.some(isTurn);
// One shared RTCConfiguration. PeerJS keeps this object and reads it for every
// new connection, so refreshing iceServers here also updates a long-running host.
const rtcConfig = { iceServers: ICE_SERVERS };
let iceRefreshTimer = null;

async function fetchTurnServers() {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 5000);
  try {
    const res = await fetch(TURN_CREDENTIALS_URL, { signal: ctrl.signal, cache: "no-store" });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const body = await res.json();
    const list = Array.isArray(body) ? body : body?.iceServers;
    const extra = Array.isArray(list) ? list.filter((s) => s && s.urls) : [];
    if (!extra.length) throw new Error("No ICE servers returned");
    const expiresAt = Number(body?.expiresAt) || 0;
    return { servers: [...ICE_SERVERS, ...extra], expiresAt };
  } finally {
    clearTimeout(timer);
  }
}

/** Refetches short-lived TURN credentials before they expire. */
function scheduleIceRefresh(delayMs) {
  clearTimeout(iceRefreshTimer);
  iceRefreshTimer = setTimeout(async () => {
    try {
      const { servers, expiresAt } = await fetchTurnServers();
      rtcConfig.iceServers = servers;
      hasTurn = servers.some(isTurn);
      if (expiresAt) scheduleIceRefresh(expiresAt - Date.now() - ICE_REFRESH_MARGIN_MS);
    } catch (_) {
      scheduleIceRefresh(ICE_RETRY_MS);
    }
  }, Math.min(Math.max(delayMs, ICE_RETRY_MS), 2 ** 31 - 1));
}

/** Resolves the ICE server list once per page load. Never rejects. */
function loadIceServers() {
  if (iceServersPromise) return iceServersPromise;
  iceServersPromise = (async () => {
    if (!TURN_CREDENTIALS_URL) return ICE_SERVERS;
    try {
      const { servers, expiresAt } = await fetchTurnServers();
      rtcConfig.iceServers = servers;
      hasTurn = servers.some(isTurn);
      if (expiresAt) scheduleIceRefresh(expiresAt - Date.now() - ICE_REFRESH_MARGIN_MS);
      return servers;
    } catch (_) {
      iceServersPromise = null; // try again on the next connection attempt
      return ICE_SERVERS; // STUN-only fallback when the proxy is unreachable
    }
  })();
  return iceServersPromise;
}

async function peerOptions() {
  await loadIceServers();
  return { debug: 0, config: rtcConfig };
}
const GET_READY_MS = 3000;
const FAST_REVEAL_MS = 650;
const MAX_PLAYERS = 40;
const STALE_PLAYER_MS = 12000;
const ATTRS = ["STRENGTH", "AGILITY", "INTELLIGENCE", "UNIVERSAL"];
const ATTR_SHORT = { STRENGTH: "STR", AGILITY: "AGI", INTELLIGENCE: "INT", UNIVERSAL: "UNI" };
const ATTR_LABEL = { STRENGTH: "Strength", AGILITY: "Agility", INTELLIGENCE: "Intelligence", UNIVERSAL: "Universal" };
const POOL_LABEL = { ALL: "All Heroes", ...ATTR_LABEL };
const SHAPES = ["▲", "◆", "●", "■"];
const TILE_COLORS = ["#D92D20", "#1570EF", "#D97706", "#0E9F6E"];
const SILENT_WAV = "data:audio/wav;base64,UklGRiQAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQAAAAA=";

function escapeHtml(text) {
  return String(text ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function randomInt(max) {
  const buf = new Uint32Array(1);
  crypto.getRandomValues(buf);
  return buf[0] % max;
}

function shuffle(list) {
  const arr = list.slice();
  for (let i = arr.length - 1; i > 0; i--) {
    const j = randomInt(i + 1);
    [arr[i], arr[j]] = [arr[j], arr[i]];
  }
  return arr;
}

function randomId(len) {
  const alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
  let out = "";
  for (let i = 0; i < len; i++) out += alphabet[randomInt(alphabet.length)];
  return out;
}

function generateRoomCode() {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  let out = "";
  for (let i = 0; i < 6; i++) out += alphabet[randomInt(alphabet.length)];
  return out;
}

function cleanName(raw, fallback) {
  const name = String(raw ?? "").replace(/\s+/g, " ").trim().slice(0, 24);
  return name || fallback;
}

const store = {
  get(key, fallback = null) {
    try {
      const v = localStorage.getItem(key);
      return v == null ? fallback : JSON.parse(v);
    } catch (_) { return fallback; }
  },
  set(key, value) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (_) { /* storage unavailable */ }
  },
  sessionGet(key) {
    try { return sessionStorage.getItem(key); } catch (_) { return null; }
  },
  sessionSet(key, value) {
    try { sessionStorage.setItem(key, value); } catch (_) { /* storage unavailable */ }
  },
  sessionRemove(key) {
    try { sessionStorage.removeItem(key); } catch (_) { /* storage unavailable */ }
  }
};

// ---------------------------------------------------------------------------
// Quiz engine (port of DotaQuizEngine + KahootScoring)
// ---------------------------------------------------------------------------

function buildQuestion(hero, roundIndex) {
  const lineIdx = randomInt(hero.lines.length);
  const same = shuffle(HEROES.filter((h) => h.id !== hero.id && h.attribute === hero.attribute)).slice(0, 2);
  const other = shuffle(HEROES.filter((h) => h.id !== hero.id && h.attribute !== hero.attribute)).slice(0, 3 - same.length);
  const choices = shuffle([hero, ...same, ...other]);
  return {
    roundIndex,
    quoteId: `${hero.id}_${lineIdx + 1}`,
    quote: hero.lines[lineIdx],
    hero,
    choices,
    correctIndex: choices.indexOf(hero)
  };
}

function sampleQuestions(roundCount, pool) {
  const eligible = pool === "ALL" ? HEROES : HEROES.filter((h) => h.attribute === pool);
  return shuffle(eligible)
    .slice(0, Math.max(1, Math.min(20, roundCount)))
    .map((hero, idx) => buildQuestion(hero, idx));
}

const Scoring = {
  computeRoundPoints(isCorrect, remainingMs, totalMs, newStreak) {
    if (!isCorrect) return 0;
    const ratio = totalMs > 0 ? Math.max(0, Math.min(totalMs, remainingMs)) / totalMs : 0;
    const speedBonus = Math.round(500 * ratio);
    const streakBonus = newStreak >= 2 ? Math.min((newStreak - 1) * 100, 500) : 0;
    return 500 + speedBonus + streakBonus;
  },
  killstreakLabel(streak) {
    if (streak >= 10) return "BEYOND GODLIKE!";
    return ({
      9: "GODLIKE!", 8: "MONSTER KILL!", 7: "WICKED SICK!", 6: "UNSTOPPABLE!",
      5: "MEGA KILL!", 4: "DOMINATING!", 3: "KILLING SPREE!", 2: "DOUBLE KILL!"
    })[streak] || null;
  }
};

// ---------------------------------------------------------------------------
// Hosted voice clips
// ---------------------------------------------------------------------------

// These heroes have no recorded lines in the quiz voice catalog.
const SPOKEN_FALLBACK_HEROES = new Set(["kez", "ringmaster"]);
let voiceManifest;

function loadVoiceManifest() {
  if (!voiceManifest) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 4500);
    voiceManifest = fetch("assets/audio/quiz-voices.json", { signal: controller.signal })
      .then((response) => {
        if (!response.ok) throw new Error(`Voice manifest HTTP ${response.status}`);
        return response.json();
      })
      .catch((error) => {
        voiceManifest = undefined;
        throw error;
      })
      .finally(() => clearTimeout(timeout));
  }
  return voiceManifest;
}

async function resolveQuoteAudio(q) {
  const entry = (await loadVoiceManifest())[q.quoteId];
  return entry?.quote === q.quote ? entry.path : null;
}

// Host-only audio. Players' devices never play voices, so a room doesn't echo.
class VoicePlayer {
  constructor(onChange) {
    this.onChange = onChange;
    this.audio = new Audio();
    this.audio.preload = "auto";
    this.status = "IDLE";
    this.muted = false;
    this.current = null;
    this.token = 0;
    this.audioActive = false;
    this.audio.addEventListener("ended", () => {
      if (this.audioActive) { this.audioActive = false; this.set("READY"); }
    });
    this.audio.addEventListener("error", () => {
      if (!this.audioActive) return;
      this.audioActive = false;
      this.speak(this.current, this.token);
    });
  }

  set(status) {
    if (this.status === status) return;
    this.status = status;
    this.onChange();
  }

  /** Must be called from a user gesture so later automatic playback is allowed. */
  unlock() {
    try {
      this.audio.src = SILENT_WAV;
      this.audio.play().catch(() => {});
    } catch (_) { /* ignore */ }
    try { window.speechSynthesis?.getVoices(); } catch (_) { /* ignore */ }
  }

  prefetch(q) {
    if (q) resolveQuoteAudio(q).catch(() => {});
  }

  async play(q) {
    this.current = q;
    const token = ++this.token;
    this.stopOutput();
    if (!q) return;
    if (this.muted) { this.set("MUTED"); return; }
    this.set("LOADING");
    let url = null;
    try { url = await resolveQuoteAudio(q); } catch (_) { url = null; }
    if (token !== this.token) return;
    if (!url) { this.speak(q, token); return; }
    this.audioActive = true;
    this.audio.src = url;
    try {
      await this.audio.play();
      if (token === this.token && this.audioActive) this.set("PLAYING");
    } catch (err) {
      if (token !== this.token || !this.audioActive) return;
      this.audioActive = false;
      if (err && err.name === "NotAllowedError") this.set("BLOCKED");
      else this.speak(q, token);
    }
  }

  speak(q, token) {
    const synth = window.speechSynthesis;
    if (!q || !SPOKEN_FALLBACK_HEROES.has(q.hero.id) || !synth || q.quote.trim().startsWith("*")) {
      this.set("NO_CLIP");
      return;
    }
    try {
      synth.cancel();
      const utter = new SpeechSynthesisUtterance(q.quote);
      utter.lang = "en-US";
      utter.rate = 0.95;
      utter.onend = () => { if (token === this.token) this.set("READY"); };
      synth.speak(utter);
      this.set("SPOKEN");
    } catch (_) {
      this.set("NO_CLIP");
    }
  }

  stopOutput() {
    this.audioActive = false;
    try { this.audio.pause(); } catch (_) { /* ignore */ }
    try { window.speechSynthesis?.cancel(); } catch (_) { /* ignore */ }
  }

  stop() {
    this.token++;
    this.stopOutput();
    this.set(this.muted ? "MUTED" : "IDLE");
  }

  replay() {
    if (this.muted) this.muted = false;
    this.play(this.current);
  }

  toggleMute() {
    this.muted = !this.muted;
    if (this.muted) {
      this.token++;
      this.stopOutput();
      this.set("MUTED");
    } else {
      this.set("READY");
    }
  }
}

// ---------------------------------------------------------------------------
// Host session — authoritative room engine (port of LiveRoomViewModel host mode)
// ---------------------------------------------------------------------------

function newPlayer(uid, displayName, avatar, clientType) {
  return {
    uid, displayName, avatar, clientType,
    score: 0, streak: 0, bestStreak: 0, correctCount: 0,
    lastRoundIndex: -1, lastAnswerIndex: -1, lastAnswerCorrect: false, lastRoundPoints: 0,
    pending: null, connected: true, lastSeen: Date.now()
  };
}

class HostSession {
  constructor(config, { solo }) {
    this.isHost = true;
    this.solo = solo;
    this.myId = "host";
    this.onChange = null;
    this.closed = false;
    this.fatal = null;
    this.netStatus = solo ? "offline" : "connecting";
    this.conns = new Map();   // uid -> DataConnection
    this.tokens = new Map();  // rejoin token -> uid
    this.phaseEndsAt = 0;
    this.timer = null;
    this.fastTimer = null;
    this.config = config;

    const hostPlays = solo || config.hostPlays;
    this.room = {
      code: solo ? "SOLO" : generateRoomCode(),
      hostName: config.name,
      status: "LOBBY",
      timeLimitSec: config.timeLimitSec,
      attributeFilter: config.pool,
      hostParticipating: hostPlays,
      questions: sampleQuestions(config.roundCount, config.pool),
      currentQuestionIndex: 0,
      appliedRound: -1
    };
    this.players = hostPlays ? [newPlayer(this.myId, config.name, config.avatar, "HOST")] : [];
    this.voice = new VoicePlayer(() => this.emit());
    this.heartbeat = setInterval(() => this.onHeartbeat(), 1000);

    if (!solo) this.openPeer(0);
  }

  emit() { if (this.onChange) this.onChange(); }

  get isPlayer() { return this.room.hostParticipating; }

  async openPeer(attempt) {
    if (typeof Peer === "undefined") {
      this.fatal = "Couldn't load the multiplayer library. Check your connection or disable content blockers, then try again. Solo Practice still works offline.";
      this.emit();
      return;
    }
    const options = await peerOptions();
    if (this.closed) return;
    const peer = new Peer(PEER_PREFIX + this.room.code, options);
    this.peer = peer;
    peer.on("open", () => { this.netStatus = "online"; this.emit(); });
    peer.on("connection", (conn) => this.attach(conn));
    peer.on("disconnected", () => {
      if (this.closed || peer.destroyed) return;
      this.netStatus = "reconnecting";
      this.emit();
      setTimeout(() => { if (!this.closed && !peer.destroyed && peer.disconnected) peer.reconnect(); }, 1500);
    });
    peer.on("error", (err) => {
      if (this.closed) return;
      if (err.type === "unavailable-id" && attempt < 5) {
        peer.destroy();
        this.room.code = generateRoomCode();
        this.openPeer(attempt + 1);
        this.emit();
        return;
      }
      if (err.type === "browser-incompatible") {
        this.fatal = "This browser doesn't support WebRTC, which is needed to host a room. Try a recent Chrome, Edge, Firefox or Safari.";
        this.emit();
        return;
      }
      if (["network", "server-error", "socket-error", "socket-closed"].includes(err.type)) {
        this.netStatus = "reconnecting";
        this.emit();
        setTimeout(() => { if (!this.closed && !peer.destroyed && peer.disconnected) peer.reconnect(); }, 3000);
      }
    });
  }

  attach(conn) {
    conn.on("data", (msg) => this.onMessage(conn, msg));
    // The broker reached us, but the two devices couldn't open a network path.
    conn.on("iceStateChanged", (state) => {
      if (state === "failed" && !conn.__uid && !this.closed) {
        toast("A player found this room but couldn't connect to this device. Their network blocks direct links. Try the same Wi-Fi.");
      }
    });
    const drop = () => this.onDrop(conn);
    conn.on("close", drop);
    conn.on("error", drop);
  }

  send(conn, msg) {
    try { if (conn && conn.open) conn.send(msg); } catch (_) { /* channel closing */ }
  }

  onMessage(conn, msg) {
    if (!msg || typeof msg !== "object" || this.closed) return;
    const uid = conn.__uid;
    const player = uid ? this.players.find((p) => p.uid === uid) : null;
    if (player) {
      player.lastSeen = Date.now();
      if (!player.connected) { player.connected = true; this.changed(); }
    }
    switch (msg.type) {
      case "join":
        this.handleJoin(conn, msg);
        break;
      case "answer": {
        if (!uid) return;
        const res = this.submitAnswer(uid, Number(msg.roundIndex), Number(msg.answerIndex));
        if (!res.ok) this.send(conn, { type: "answerError", error: res.error });
        break;
      }
      case "leave":
        this.onDrop(conn, true);
        break;
      default:
        break; // "ping" and unknown messages only refresh lastSeen
    }
  }

  handleJoin(conn, msg) {
    const reject = (error) => {
      this.send(conn, { type: "error", error });
      setTimeout(() => { try { conn.close(); } catch (_) { /* ignore */ } }, 400);
    };
    const token = String(msg.token || "").slice(0, 64);
    const name = cleanName(msg.name, "Arena Hero");
    const avatar = ATTRS.includes(msg.avatar) ? msg.avatar : "STRENGTH";

    let uid = token ? this.tokens.get(token) : null;
    let player = uid ? this.players.find((p) => p.uid === uid) : null;
    if (!player) {
      if (this.room.status !== "LOBBY") return reject("This match has already started. Ask the host to start a new match, then join again.");
      if (this.players.length >= MAX_PLAYERS) return reject("This room is full.");
      uid = "p_" + randomId(10);
      player = newPlayer(uid, name, avatar, "WEB");
      this.players.push(player);
      if (token) this.tokens.set(token, uid);
    } else {
      player.displayName = name;
      player.avatar = avatar;
    }
    const previous = this.conns.get(uid);
    if (previous && previous !== conn) {
      previous.__uid = null;
      try { previous.close(); } catch (_) { /* ignore */ }
    }
    conn.__uid = uid;
    this.conns.set(uid, conn);
    player.connected = true;
    player.lastSeen = Date.now();
    this.send(conn, { type: "joined", playerId: uid, roomCode: this.room.code });
    this.changed();
  }

  onDrop(conn, explicitLeave = false) {
    const uid = conn.__uid;
    if (!uid || this.conns.get(uid) !== conn) return;
    this.conns.delete(uid);
    conn.__uid = null;
    if (this.room.status === "LOBBY" || explicitLeave) {
      if (this.room.status === "LOBBY") {
        this.players = this.players.filter((p) => p.uid !== uid);
      } else {
        const p = this.players.find((x) => x.uid === uid);
        if (p) p.connected = false;
      }
      if (explicitLeave) { try { conn.close(); } catch (_) { /* ignore */ } }
    } else {
      const p = this.players.find((x) => x.uid === uid);
      if (p) p.connected = false;
    }
    this.checkAllAnswered();
    this.changed();
  }

  onHeartbeat() {
    if (this.closed) return;
    const now = Date.now();
    let dirty = false;
    for (const p of this.players) {
      if (p.uid === this.myId || !p.connected) continue;
      if (now - p.lastSeen > STALE_PLAYER_MS) { p.connected = false; dirty = true; }
    }
    if (dirty) this.checkAllAnswered();
    // Periodic broadcast keeps everyone's countdown in sync even if a message was missed.
    if (dirty || this.room.status === "GET_READY" || this.room.status === "QUESTION") this.broadcast();
    if (dirty) this.emit();
  }

  currentQuestion() {
    return this.room.questions[this.room.currentQuestionIndex] || null;
  }

  remainingMs() {
    return this.phaseEndsAt ? Math.max(0, this.phaseEndsAt - Date.now()) : 0;
  }

  setPhase(status, questionIndex) {
    clearTimeout(this.timer);
    clearTimeout(this.fastTimer);
    this.room.status = status;
    if (questionIndex != null) this.room.currentQuestionIndex = questionIndex;
    const q = this.currentQuestion();

    if (status === "GET_READY") {
      this.phaseEndsAt = Date.now() + GET_READY_MS;
      this.voice.prefetch(q);
      this.timer = setTimeout(() => this.setPhase("QUESTION"), GET_READY_MS);
    } else if (status === "QUESTION") {
      const totalMs = this.room.timeLimitSec * 1000;
      this.phaseEndsAt = Date.now() + totalMs;
      this.voice.play(q);
      this.timer = setTimeout(() => this.setPhase("REVEAL"), totalMs);
    } else if (status === "REVEAL") {
      this.phaseEndsAt = 0;
      this.applyRoundResults();
    } else {
      this.phaseEndsAt = 0;
      this.voice.stop();
    }
    this.changed();
  }

  // Points are applied at REVEAL so nothing broadcast during QUESTION hints at the answer.
  applyRoundResults() {
    const cur = this.room.currentQuestionIndex;
    if (this.room.appliedRound === cur) return;
    this.room.appliedRound = cur;
    for (const p of this.players) {
      const r = p.pending;
      if (r && r.round === cur) {
        p.score += r.points;
        p.streak = r.newStreak;
        p.bestStreak = Math.max(p.bestStreak, r.newStreak);
        p.correctCount += r.correct ? 1 : 0;
        p.lastAnswerCorrect = r.correct;
        p.lastRoundPoints = r.points;
      } else {
        p.streak = 0;
        p.lastAnswerCorrect = false;
        p.lastRoundPoints = 0;
        p.lastAnswerIndex = -1;
      }
      p.pending = null;
    }
  }

  submitAnswer(uid, roundIndex, answerIndex) {
    const room = this.room;
    if (room.status !== "QUESTION") return { ok: false, error: "Question phase is already closed." };
    if (roundIndex !== room.currentQuestionIndex) return { ok: false, error: "Round already advanced." };
    const p = this.players.find((x) => x.uid === uid);
    if (!p) return { ok: false, error: "You are not in this room." };
    if (p.lastRoundIndex >= roundIndex) return { ok: true };
    if (!(answerIndex >= 0 && answerIndex <= 3)) return { ok: false, error: "Invalid answer." };

    const q = this.currentQuestion();
    const correct = answerIndex === q.correctIndex;
    const newStreak = correct ? p.streak + 1 : 0;
    const points = Scoring.computeRoundPoints(correct, this.remainingMs(), room.timeLimitSec * 1000, newStreak);
    p.pending = { round: roundIndex, correct, points, newStreak };
    p.lastRoundIndex = roundIndex;
    p.lastAnswerIndex = answerIndex;
    this.checkAllAnswered();
    this.changed();
    return { ok: true };
  }

  checkAllAnswered() {
    const room = this.room;
    if (room.status !== "QUESTION") return;
    const cur = room.currentQuestionIndex;
    const active = this.players.filter((p) => p.connected);
    if (!active.length || !active.every((p) => p.lastRoundIndex >= cur)) return;
    clearTimeout(this.timer);
    clearTimeout(this.fastTimer);
    this.fastTimer = setTimeout(() => {
      if (room.status === "QUESTION" && room.currentQuestionIndex === cur) this.setPhase("REVEAL");
    }, FAST_REVEAL_MS);
  }

  // ---- Host controls (all called from click handlers) ----
  start() {
    if (this.room.status !== "LOBBY" || !this.players.length) return;
    this.voice.unlock();
    this.setPhase("GET_READY", 0);
  }

  reveal() {
    if (this.room.status === "QUESTION") this.setPhase("REVEAL");
  }

  advance() {
    if (this.room.status !== "REVEAL") return;
    const isLast = this.room.currentQuestionIndex + 1 >= this.room.questions.length;
    this.setPhase(isLast ? "FINISHED" : "LEADERBOARD");
  }

  next() {
    if (this.room.status !== "LEADERBOARD") return;
    this.voice.unlock();
    this.setPhase("GET_READY", this.room.currentQuestionIndex + 1);
  }

  playAgain() {
    if (this.room.status !== "FINISHED") return;
    this.voice.unlock();
    this.room.questions = sampleQuestions(this.config.roundCount, this.config.pool);
    this.room.currentQuestionIndex = 0;
    this.room.appliedRound = -1;
    this.players = this.players
      .filter((p) => p.connected)
      .map((p) => Object.assign(newPlayer(p.uid, p.displayName, p.avatar, p.clientType), { lastSeen: p.lastSeen }));
    if (this.solo) this.setPhase("GET_READY", 0);
    else this.setPhase("LOBBY", 0);
  }

  buildSnapshot(forUid) {
    const room = this.room;
    const cur = room.currentQuestionIndex;
    const q = this.currentQuestion();
    const showAnswer = room.status === "REVEAL" || room.status === "LEADERBOARD" || room.status === "FINISHED";
    const inQuestion = room.status === "QUESTION";

    const players = this.players
      .slice()
      .sort((a, b) => b.score - a.score)
      .map((p) => {
        const answered = p.lastRoundIndex === cur;
        let lastAnswerIndex = answered ? p.lastAnswerIndex : -1;
        if (inQuestion && p.uid !== forUid) lastAnswerIndex = -1;
        return {
          uid: p.uid,
          displayName: p.displayName,
          avatarKey: p.avatar,
          clientType: p.clientType,
          score: p.score,
          streak: p.streak,
          bestStreak: p.bestStreak,
          correctCount: p.correctCount,
          answered,
          lastAnswerIndex,
          lastAnswerCorrect: p.lastAnswerCorrect,
          lastRoundPoints: p.lastRoundPoints,
          connected: p.connected
        };
      });

    const voteCounts = [0, 0, 0, 0];
    if (showAnswer) {
      for (const p of this.players) {
        if (p.lastRoundIndex === cur && p.lastAnswerIndex >= 0 && p.lastAnswerIndex <= 3) voteCounts[p.lastAnswerIndex]++;
      }
    }

    let question = null;
    if (q && (inQuestion || showAnswer)) {
      question = { quote: q.quote, choices: q.choices.map((h) => h.name) };
      if (showAnswer) {
        Object.assign(question, {
          correctIndex: q.correctIndex,
          correctHeroName: q.hero.name,
          correctHeroTitle: q.hero.title,
          correctHeroAttribute: ATTR_LABEL[q.hero.attribute]
        });
      }
    }

    return {
      code: room.code,
      hostName: room.hostName,
      status: room.status,
      roundCount: room.questions.length,
      timeLimitSec: room.timeLimitSec,
      attributeFilter: room.attributeFilter,
      hostParticipating: room.hostParticipating,
      currentQuestionIndex: cur,
      remainingMs: this.remainingMs(),
      answeredCount: this.players.filter((p) => p.lastRoundIndex === cur).length,
      activeCount: this.players.filter((p) => p.connected).length,
      players,
      voteCounts,
      question
    };
  }

  broadcast() {
    for (const [uid, conn] of this.conns) {
      this.send(conn, { type: "state", state: this.buildSnapshot(uid) });
    }
  }

  changed() {
    this.broadcast();
    this.emit();
  }

  snapshot() { return this.buildSnapshot(this.myId); }

  close() {
    if (this.closed) return;
    for (const conn of this.conns.values()) this.send(conn, { type: "closed" });
    this.closed = true;
    clearTimeout(this.timer);
    clearTimeout(this.fastTimer);
    clearInterval(this.heartbeat);
    this.voice.stop();
    const peer = this.peer;
    if (peer) setTimeout(() => { try { peer.destroy(); } catch (_) { /* ignore */ } }, 300);
  }
}

// ---------------------------------------------------------------------------
// Client session — joins a host over WebRTC (port of LiveRoomViewModel client mode)
// ---------------------------------------------------------------------------

class ClientSession {
  constructor({ code, name, avatar }) {
    this.isHost = false;
    this.solo = false;
    this.code = code;
    this.name = name;
    this.avatar = avatar;
    this.myId = null;
    this.state = null;
    this.fatal = null;
    this.connStatus = "connecting";
    this.pending = null;
    this.localEndsAt = 0;
    this.retries = 0;
    this.attempt = 0;
    this.closed = false;
    this.onChange = null;

    const tokenKey = `aegis-token-${code}`;
    this.token = store.sessionGet(tokenKey) || randomId(24);
    store.sessionSet(tokenKey, this.token);

    this.pingTimer = setInterval(() => this.sendMsg({ type: "ping" }), 2500);
    this.connect();
  }

  emit() { if (this.onChange) this.onChange(); }

  get isPlayer() { return true; }

  sendMsg(msg) {
    try { if (this.conn && this.conn.open) this.conn.send(msg); } catch (_) { /* ignore */ }
  }

  teardownPeer() {
    const peer = this.peer;
    this.peer = null;
    this.conn = null;
    if (peer) { try { peer.destroy(); } catch (_) { /* ignore */ } }
  }

  async connect() {
    if (this.closed) return;
    if (typeof Peer === "undefined") {
      this.setFatal("Couldn't load the multiplayer library. Check your connection or disable content blockers, then reload.");
      return;
    }
    this.teardownPeer();
    const attempt = ++this.attempt;
    const live = () => attempt === this.attempt && !this.closed;
    let joined = false;
    this.connStatus = this.myId ? "reconnecting" : "connecting";
    this.emit();

    const options = await peerOptions();
    if (!live()) return;
    const peer = new Peer(options);
    this.peer = peer;
    // True once the host has answered over the broker: the room exists, so any
    // failure after that is about the network path between the two devices.
    let iceStarted = false;
    const reachedHost = () => iceStarted || Boolean(this.conn?.peerConnection?.remoteDescription);
    const networkMessage = () => `Found room ${this.code}, but couldn't open a connection to the host's device. ` +
      (hasTurn
        ? "One of the networks is blocking the connection. Try a different Wi-Fi network."
        : "These networks don't allow a direct device-to-device link, which is common on mobile data and on some Wi-Fi routers. Try connecting both devices to another network, such as a phone's hotspot.");
    let timeout = setTimeout(() => {
      if (!live() || joined) return;
      if (reachedHost()) {
        // ICE is still checking candidate pairs; give it the rest of its budget.
        timeout = setTimeout(() => { if (live() && !joined) this.onLost(networkMessage()); }, ICE_TIMEOUT_MS - JOIN_TIMEOUT_MS);
        return;
      }
      this.onLost(`Couldn't reach room ${this.code}. Check the code, and make sure the host still has the room open on their screen.`);
    }, JOIN_TIMEOUT_MS);

    peer.on("open", () => {
      if (!live()) return;
      const conn = peer.connect(PEER_PREFIX + this.code, { reliable: true });
      this.conn = conn;
      conn.on("iceStateChanged", (state) => {
        if (!live()) return;
        if (state !== "new") iceStarted = true;
        if (state === "failed" && !joined) { clearTimeout(timeout); this.onLost(networkMessage()); }
      });
      conn.on("open", () => {
        if (live()) conn.send({ type: "join", name: this.name, avatar: this.avatar, token: this.token });
      });
      conn.on("data", (msg) => {
        if (!live() || !msg || typeof msg !== "object") return;
        if (msg.type === "joined") { joined = true; clearTimeout(timeout); }
        this.onMessage(msg);
      });
      const lost = () => { if (live()) { clearTimeout(timeout); this.onLost(reachedHost() && !joined ? networkMessage() : undefined); } };
      conn.on("close", lost);
      conn.on("error", lost);
    });
    peer.on("error", (err) => {
      if (!live()) return;
      clearTimeout(timeout);
      if (err.type === "peer-unavailable") {
        if (this.myId) this.onLost();
        else this.setFatal(`Room ${this.code} wasn't found. Double-check the code. The host has to keep the room tab open.`);
      } else if (err.type === "browser-incompatible") {
        this.setFatal("This browser doesn't support WebRTC. Try a recent Chrome, Edge, Firefox or Safari.");
      } else if (!peer.open || err.type !== "network") {
        this.onLost();
      }
    });
  }

  onLost(message) {
    if (this.closed || this.fatal) return;
    if (this.myId && this.retries < 5) {
      this.retries++;
      this.connStatus = "reconnecting";
      this.emit();
      const attempt = this.attempt;
      setTimeout(() => { if (attempt === this.attempt) this.connect(); }, 1500);
      return;
    }
    this.setFatal(message || (this.myId ? "Lost connection to the host." : "Couldn't connect to the host."), Boolean(this.myId));
  }

  setFatal(message, canRejoin = false) {
    this.fatal = message;
    this.canRejoin = canRejoin;
    this.connStatus = "failed";
    this.attempt++;
    this.teardownPeer();
    this.emit();
  }

  rejoin() {
    this.fatal = null;
    this.retries = 0;
    this.connect();
  }

  onMessage(msg) {
    switch (msg.type) {
      case "joined":
        this.myId = msg.playerId;
        this.retries = 0;
        this.connStatus = "joined";
        this.emit();
        break;
      case "state": {
        const s = msg.state;
        if (!s || typeof s !== "object") return;
        this.state = s;
        this.localEndsAt = performance.now() + (Number(s.remainingMs) || 0);
        if (this.pending && (s.status !== "QUESTION" || s.currentQuestionIndex !== this.pending.round)) this.pending = null;
        this.emit();
        break;
      }
      case "answerError":
        this.pending = null;
        toast(msg.error || "Couldn't lock in your answer.");
        this.emit();
        break;
      case "error":
        this.setFatal(msg.error || "The host rejected the connection.");
        break;
      case "closed":
        this.setFatal("The host closed this room.");
        break;
      default:
        break;
    }
  }

  remainingMs() {
    return this.state ? Math.max(0, this.localEndsAt - performance.now()) : 0;
  }

  snapshot() { return this.state; }

  answer(roundIndex, answerIndex) {
    if (this.pending) return;
    this.pending = { round: roundIndex, answerIndex };
    this.sendMsg({ type: "answer", roundIndex, answerIndex });
    this.emit();
  }

  close() {
    if (this.closed) return;
    this.sendMsg({ type: "leave" });
    this.closed = true;
    clearInterval(this.pingTimer);
    const peer = this.peer;
    this.peer = null;
    if (peer) setTimeout(() => { try { peer.destroy(); } catch (_) { /* ignore */ } }, 250);
  }
}

// ---------------------------------------------------------------------------
// UI
// ---------------------------------------------------------------------------

const viewEl = document.getElementById("view");
const headerPill = document.getElementById("headerPill");
const leaveBtn = document.getElementById("leaveBtn");
const toastEl = document.getElementById("toast");

const ui = {
  screen: "hub",
  session: null,
  lastKey: "",
  form: {
    name: store.get("aegis-name", ""),
    avatar: store.get("aegis-avatar", "STRENGTH"),
    roundCount: 10,
    timeLimitSec: 15,
    pool: "ALL",
    hostPlays: true,
    code: ""
  },
  error: ""
};

let toastTimer = null;
function toast(text) {
  toastEl.textContent = text;
  toastEl.classList.remove("hidden");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toastEl.classList.add("hidden"), 2200);
}

function joinLink(code) {
  return `${location.origin}${location.pathname}?code=${encodeURIComponent(code)}`;
}

function setUrlCode(code) {
  const url = code ? `${location.pathname}?code=${encodeURIComponent(code)}` : location.pathname;
  history.replaceState(null, "", url);
}

function crest(attr) {
  return `<span class="crest ${escapeHtml(attr)}" aria-label="${escapeHtml(ATTR_LABEL[attr] || attr)} crest">${escapeHtml(ATTR_SHORT[attr] || "?")}</span>`;
}

function segGroup(group, options, current) {
  return `<div class="seg" role="group">${options.map(([value, label]) => `
    <button type="button" data-seg="${group}" data-value="${escapeHtml(value)}" aria-pressed="${String(value) === String(current)}">${escapeHtml(label)}</button>
  `).join("")}</div>`;
}

const AVATAR_OPTIONS = ATTRS.map((a) => [a, ATTR_SHORT[a]]);
const ROUND_OPTIONS = [[5, "5"], [10, "10"], [15, "15"], [20, "20"]];
const TIMER_OPTIONS = [[10, "10s Blitz"], [15, "15s Classic"], [20, "20s Relaxed"]];
const POOL_OPTIONS = [["ALL", "All"], ["STRENGTH", "STR"], ["AGILITY", "AGI"], ["INTELLIGENCE", "INT"], ["UNIVERSAL", "UNI"]];

function errorBox() {
  return ui.error ? `<div class="error-box" role="alert">${escapeHtml(ui.error)}</div>` : "";
}

// ---- Static screens --------------------------------------------------------

function renderHub() {
  return `
    <section class="hero-banner">
      <div class="copy">
        <h1>Aegis Quiz</h1>
        <p>Hear a Dota 2 hero line, name the hero first. Live Kahoot-style trivia for your whole party. No accounts, no installs.</p>
      </div>
    </section>
    <div class="mode-grid">
      <button type="button" class="mode-card" data-action="nav" data-to="host" id="host_room_button">
        <span class="icon" aria-hidden="true">🛡️</span>
        <strong>Host a Room</strong>
        <span class="sub">Put this screen on a TV or laptop. It plays the hero voices and runs the match.</span>
      </button>
      <button type="button" class="mode-card" data-action="nav" data-to="join" id="join_room_button">
        <span class="icon" aria-hidden="true">⚔️</span>
        <strong>Join a Room</strong>
        <span class="sub">Enter the 6-character code from the host's screen and play from your phone.</span>
      </button>
      <button type="button" class="mode-card" data-action="nav" data-to="solo" id="solo_practice_button">
        <span class="icon" aria-hidden="true">🎧</span>
        <strong>Solo Practice</strong>
        <span class="sub">Play alone against the clock with real hero voices.</span>
      </button>
    </div>
    <section class="card">
      <h2>How it works</h2>
      <ol class="how">
        <li><span class="n">1</span><span>One person hosts a room. Their screen shows the room code and plays each hero's real voice line.</span></li>
        <li><span class="n">2</span><span>Everyone else opens this site on their phone and joins with the code. They can be on any network.</span></li>
        <li><span class="n">3</span><span>Pick the hero who said the line. Faster correct answers score more, and streaks earn killstreak bonuses.</span></li>
      </ol>
      <p class="sub" style="margin-top:14px;">${HEROES.length} heroes · ${HEROES.reduce((n, h) => n + h.lines.length, 0)} authentic hero lines</p>
    </section>
  `;
}

function nameField() {
  return `
    <div class="field">
      <label for="nameInput">Arena nickname</label>
      <input type="text" id="nameInput" data-field="name" maxlength="24" placeholder="e.g. InvokerMain" autocomplete="nickname" value="${escapeHtml(ui.form.name)}" />
    </div>
    <div class="field">
      <span class="label">Hero attribute crest</span>
      ${segGroup("avatar", AVATAR_OPTIONS, ui.form.avatar)}
    </div>`;
}

function matchFields() {
  return `
    <div class="field"><span class="label">Rounds</span>${segGroup("roundCount", ROUND_OPTIONS, ui.form.roundCount)}</div>
    <div class="field"><span class="label">Answer timer</span>${segGroup("timeLimitSec", TIMER_OPTIONS, ui.form.timeLimitSec)}</div>
    <div class="field"><span class="label">Hero pool</span>${segGroup("pool", POOL_OPTIONS, ui.form.pool)}</div>`;
}

function renderHostSetup() {
  return `
    <button type="button" class="back-link" data-action="nav" data-to="hub">← Back</button>
    <section class="card">
      <h1>Host a Room</h1>
      <p class="sub">Your browser runs the match. Keep this tab open and in front until the game ends, and turn your volume up.</p>
      ${nameField()}
      ${matchFields()}
      <button type="button" class="toggle-row" role="switch" data-action="toggle-hostplays" id="host_plays_toggle" aria-checked="${ui.form.hostPlays}">
        <span><strong>I'm playing too</strong><br /><span class="sub">Turn off if this screen is a shared TV.</span></span>
        <span class="switch" aria-hidden="true"></span>
      </button>
      <button type="button" class="primary-btn" data-action="create-room" id="create_room_button">Create Room</button>
      ${errorBox()}
    </section>`;
}

function renderJoin() {
  return `
    <button type="button" class="back-link" data-action="nav" data-to="hub">← Back</button>
    <section class="card">
      <h1>Enter the Live Arena</h1>
      <p class="sub">Type the room code shown on the host's screen.</p>
      <div class="field">
        <label for="codeInput">6-character room code</label>
        <input type="text" id="codeInput" data-field="code" class="code-input" maxlength="6" placeholder="K7M9P2" autocomplete="off" autocapitalize="characters" spellcheck="false" value="${escapeHtml(ui.form.code)}" />
      </div>
      ${nameField()}
      <button type="button" class="primary-btn" data-action="join-room" id="join_submit_button">Enter Arena</button>
      ${errorBox()}
    </section>`;
}

function renderSoloSetup() {
  return `
    <button type="button" class="back-link" data-action="nav" data-to="hub">← Back</button>
    <section class="card">
      <h1>Solo Practice</h1>
      <p class="sub">Just you and the heroes. The voice line plays on this device.</p>
      ${matchFields()}
      <button type="button" class="primary-btn" data-action="start-solo" id="start_solo_button">Start Practice</button>
    </section>`;
}

// ---- Live room ---------------------------------------------------------------

const VOICE_LABEL = {
  IDLE: "Hero voice ready",
  LOADING: "Summoning hero voice…",
  PLAYING: "🔊 Playing hero voice",
  SPOKEN: "🗣️ Clip unavailable, reading the line aloud",
  READY: "Hero voice ready to replay",
  MUTED: "🔇 Hero voice muted",
  BLOCKED: "Browser blocked autoplay. Tap Replay.",
  NO_CLIP: "Hero voice unavailable. Tap Replay to retry."
};

function voiceBar(session) {
  if (!session.isHost) return "";
  const v = session.voice;
  return `
    <div class="voice-bar">
      <span class="status">${escapeHtml(VOICE_LABEL[v.status] || "")}</span>
      <span class="btns">
        <button type="button" class="ghost-btn" data-action="voice-replay" id="voice_replay_button">Replay</button>
        <button type="button" class="ghost-btn" data-action="voice-mute" id="voice_mute_button">${v.muted ? "Unmute" : "Mute"}</button>
      </span>
    </div>`;
}

function myPlayer(st, session) {
  return (st.players || []).find((p) => p.uid === session.myId) || null;
}

function rosterRow(p, idx, session, extra) {
  return `
    <div class="row ${p.uid === session.myId ? "me" : ""} ${p.connected === false ? "off" : ""}">
      <div class="who">
        ${idx != null ? `<strong class="gold">#${idx + 1}</strong>` : ""}
        ${crest(p.avatarKey)}
        <strong>${escapeHtml(p.displayName)}</strong>
        ${p.clientType === "HOST" ? `<span class="badge gold">HOST</span>` : ""}
        ${p.connected === false ? `<span class="badge">offline</span>` : ""}
      </div>
      <div>${extra || ""}</div>
    </div>`;
}

function renderLobby(st, session) {
  const players = st.players || [];
  const roster = players.map((p) => rosterRow(p, null, session, "")).join("")
    || `<p class="sub">No one has joined yet. Share the code!</p>`;
  const meta = `LOBBY · ${st.roundCount} ROUNDS · ${st.timeLimitSec}s · ${escapeHtml(POOL_LABEL[st.attributeFilter] || "All").toUpperCase()}`;

  if (!session.isHost) {
    const me = myPlayer(st, session);
    return `
      <section class="card">
        <span class="pill">${meta}</span>
        <h1 style="margin-top:12px;">You're in, ${escapeHtml(me ? me.displayName : session.name)}!</h1>
        <p class="sub">Waiting for ${escapeHtml(st.hostName)} to start the match. Watch the host's screen and listen for the voice line.</p>
        <div class="roster">${roster}</div>
      </section>`;
  }

  const net = {
    connecting: `<span class="pill">Opening room…</span>`,
    online: `<span class="pill teal">● Room open</span>`,
    reconnecting: `<span class="pill">Reconnecting…</span>`
  }[session.netStatus] || "";
  const link = joinLink(st.code);
  return `
    <section class="card center">
      <div class="stage-top"><span class="pill">${meta}</span>${net}</div>
      <p class="label" style="margin-top:16px;">Room code</p>
      <div class="room-code" id="roomCode">${escapeHtml(st.code)}</div>
      <p class="sub">Players open this link, or go to this site and enter the code.</p>
      <div class="link-box">
        <code>${escapeHtml(link)}</code>
        <button type="button" class="secondary-btn" data-action="copy-link" id="copy_link_button">Copy</button>
        ${navigator.share ? `<button type="button" class="secondary-btn" data-action="share-link" id="share_link_button">Share</button>` : ""}
      </div>
    </section>
    <section class="card">
      <h2>Players (${players.length})</h2>
      ${st.hostParticipating ? "" : `<p class="sub">You're spectating. This screen plays the voices and shows the results.</p>`}
      <div class="roster">${roster}</div>
      <button type="button" class="primary-btn" data-action="start" id="start_match_button" ${players.length ? "" : "disabled"}>Start Match</button>
    </section>`;
}

function renderGetReady(st) {
  return `
    <section class="quote-stage">
      <span class="pill">ROUND ${st.currentQuestionIndex + 1} OF ${st.roundCount}</span>
      <h1 class="display gold" style="margin-top:18px;">Incoming Hero Line</h1>
      <div class="countdown-num" id="countdownNum">3</div>
      <p class="sub">Listen closely. Faster correct answers earn more points.</p>
    </section>`;
}

function renderQuestion(st, session) {
  const q = st.question || { quote: "", choices: [] };
  const me = myPlayer(st, session);
  const canPlay = session.isPlayer && me;
  const localPick = session.pending && session.pending.round === st.currentQuestionIndex ? session.pending.answerIndex : null;
  const lockedIdx = localPick != null ? localPick : (me && me.answered ? me.lastAnswerIndex : null);
  const locked = canPlay && (localPick != null || (me && me.answered));

  const tiles = q.choices.map((name, idx) => {
    let cls = `tile t${idx}`;
    if (locked) cls += lockedIdx === idx ? " selected" : " dim";
    const disabled = !canPlay || locked;
    return `
      <button type="button" class="${cls}" data-action="answer" data-i="${idx}" id="answer_tile_${idx}" ${disabled ? "disabled" : ""}>
        <span class="shape" aria-hidden="true">${SHAPES[idx]}</span>
        <span>${escapeHtml(name)}</span>
      </button>`;
  }).join("");

  let status;
  if (!canPlay) status = "Players are choosing…";
  else if (locked) status = "Answer locked in. Waiting for the reveal…";
  else status = "Which Dota 2 hero says this line?";

  return `
    <section class="quote-stage">
      <div class="stage-top">
        <span class="pill">ROUND ${st.currentQuestionIndex + 1} / ${st.roundCount}</span>
        <span class="pill" id="timerNum">${Math.ceil(st.remainingMs / 1000)}s</span>
      </div>
      <div class="quote-text">“${escapeHtml(q.quote)}”</div>
      <div class="timer-wrap"><div class="timer-bar" id="timerBar"></div></div>
    </section>
    ${voiceBar(session)}
    <div class="tiles">${tiles}</div>
    <section class="card center" style="padding:14px 18px;">
      <strong>${status}</strong>
      ${session.solo ? "" : `<p class="sub" style="margin-top:4px;">${st.answeredCount} / ${st.activeCount ?? st.players.length} locked in</p>`}
      ${session.isHost ? `<button type="button" class="secondary-btn" style="margin-top:12px;width:100%;" data-action="reveal" id="reveal_now_button">Reveal Now</button>` : ""}
    </section>`;
}

function renderReveal(st, session) {
  const q = st.question;
  const me = myPlayer(st, session);
  let result = "";
  if (session.isPlayer && me) {
    if (me.lastAnswerCorrect) {
      const label = Scoring.killstreakLabel(me.streak);
      result = `<div class="result-line good">+${me.lastRoundPoints} PTS${me.streak >= 2 ? ` · ${me.streak}x streak` : ""}</div>
        ${label ? `<div class="streak">${label}</div>` : ""}`;
    } else {
      result = `<div class="result-line bad">${me.answered ? "Denied! +0 PTS" : "Too slow! +0 PTS"}</div>`;
    }
  }
  const total = Math.max(1, (st.voteCounts || []).reduce((a, b) => a + b, 0));
  const votes = q.choices.map((name, idx) => {
    const count = (st.voteCounts || [])[idx] || 0;
    const right = idx === q.correctIndex;
    return `
      <div class="vote-bar-row">
        <div class="vote-head"><span>${SHAPES[idx]} ${escapeHtml(name)} ${right ? "✓" : ""}</span><span>${count}</span></div>
        <div class="vote-track"><div class="vote-fill" style="width:${Math.round((count / total) * 100)}%;background:${TILE_COLORS[idx]};opacity:${right ? 1 : 0.45}"></div></div>
      </div>`;
  }).join("");
  const isLast = st.currentQuestionIndex + 1 >= st.roundCount;

  return `
    <section class="quote-stage">
      <span class="pill">THE HERO WAS</span>
      <h1 class="display gold" style="margin-top:12px;font-size:32px;">${escapeHtml(q.correctHeroName)}</h1>
      <p class="sub">${escapeHtml(q.correctHeroTitle)} · ${escapeHtml(q.correctHeroAttribute)}</p>
      <p class="sub" style="margin-top:10px;font-style:italic;">“${escapeHtml(q.quote)}”</p>
      ${result}
    </section>
    ${voiceBar(session)}
    ${session.solo ? "" : `<section class="card"><h2>Room picks</h2>${votes}</section>`}
    ${session.isHost
      ? `<button type="button" class="primary-btn" style="margin-top:0;" data-action="advance" id="show_standings_button">${isLast ? "Final Results" : "Show Standings"}</button>`
      : `<p class="sub center">Waiting for the host…</p>`}`;
}

function renderLeaderboard(st, session) {
  const rows = (st.players || []).map((p, idx) => rosterRow(p, idx, session, `
    <strong>${p.score.toLocaleString()} pts</strong>
    ${p.lastRoundPoints > 0 ? `<span class="badge">+${p.lastRoundPoints}</span>` : ""}`)).join("");
  return `
    <section class="card">
      <span class="pill">AFTER ROUND ${st.currentQuestionIndex + 1} OF ${st.roundCount}</span>
      <h1 class="display" style="margin-top:12px;">Arena Standings</h1>
      <div class="roster">${rows}</div>
      ${session.isHost
        ? `<button type="button" class="primary-btn" data-action="next" id="next_round_button">Next Round</button>`
        : `<p class="sub center" style="margin-top:14px;">Waiting for the host to start the next round…</p>`}
    </section>`;
}

function renderFinished(st, session) {
  const top = st.players || [];
  const [p1, p2, p3] = top;
  const col = (p, cls, rank) => p ? `
    <div class="podium-col ${cls}">
      <div class="${rank === 1 ? "gold" : "sub"}" style="font-weight:800;">#${rank}</div>
      <strong>${escapeHtml(p.displayName)}</strong>
      <div class="gold" style="font-weight:800;">${p.score.toLocaleString()}</div>
    </div>` : "";
  const rows = top.map((p, idx) => rosterRow(p, idx, session, `
    <strong>${p.score.toLocaleString()}</strong>
    <span class="sub">${p.correctCount}/${st.roundCount}${p.bestStreak >= 2 ? ` · best ${p.bestStreak}x` : ""}</span>`)).join("");
  const me = myPlayer(st, session);
  const heading = session.solo && me
    ? `You named ${me.correctCount} of ${st.roundCount} heroes`
    : "Aegis Champions";

  return `
    <section class="card">
      <span class="pill">MATCH COMPLETE</span>
      <h1 class="display gold" style="margin-top:12px;">${escapeHtml(heading)}</h1>
      ${session.solo ? "" : `<div class="podium">${col(p2, "p2", 2)}${col(p1, "p1", 1)}${col(p3, "p3", 3)}</div>`}
      <div class="roster">${rows}</div>
      ${session.isHost
        ? `<div class="btn-row" style="margin-top:18px;">
             <button type="button" class="secondary-btn" data-action="leave" id="back_to_hub_button">Back to Hub</button>
             <button type="button" class="primary-btn" style="margin-top:0;" data-action="again" id="play_again_button">Play Again</button>
           </div>`
        : `<p class="sub center" style="margin-top:14px;">The host can start a new match in this room. Stay here to play again.</p>`}
    </section>`;
}

function renderRoomBody() {
  const s = ui.session;
  if (s.fatal) {
    return `
      <section class="card">
        <h2>${s.isHost ? "Couldn't open the room" : "Disconnected"}</h2>
        <p class="sub" style="margin-top:8px;">${escapeHtml(s.fatal)}</p>
        <div class="btn-row" style="margin-top:16px;">
          <button type="button" class="secondary-btn" data-action="leave" id="fatal_back_button">Back to Hub</button>
          ${!s.isHost && s.canRejoin ? `<button type="button" class="secondary-btn" data-action="rejoin" id="rejoin_button">Rejoin</button>` : ""}
        </div>
      </section>`;
  }
  const st = s.snapshot();
  if (!st || (!s.isHost && !s.myId)) {
    return `<section class="card center"><h2>Connecting to room ${escapeHtml(s.code)}…</h2><p class="sub" style="margin-top:8px;">Finding the host. This usually takes a few seconds.</p></section>`;
  }
  const banner = !s.isHost && s.connStatus === "reconnecting"
    ? `<div class="error-box" role="status" style="margin-top:0;">Connection hiccup. Reconnecting to the host…</div>` : "";
  const body = {
    LOBBY: renderLobby,
    GET_READY: renderGetReady,
    QUESTION: renderQuestion,
    REVEAL: renderReveal,
    LEADERBOARD: renderLeaderboard,
    FINISHED: renderFinished
  }[st.status] || renderLobby;
  return banner + body(st, s);
}

// ---- Render loop -----------------------------------------------------------

function render(force = false) {
  const s = ui.session;
  let html;
  let key;
  if (ui.screen === "room" && s) {
    const st = s.snapshot();
    const stable = st ? { ...st, remainingMs: 0 } : null;
    key = JSON.stringify([
      "room", stable, s.fatal, s.myId, s.pending, s.connStatus, s.netStatus,
      s.isHost ? [s.voice.status, s.voice.muted] : null
    ]);
    if (!force && key === ui.lastKey) return;
    // Keep keyboard focus stable across re-renders where possible.
    const focusedId = document.activeElement && document.activeElement.id;
    html = renderRoomBody();
    viewEl.innerHTML = html;
    if (focusedId) document.getElementById(focusedId)?.focus({ preventScroll: true });
    headerPill.textContent = s.solo ? "SOLO PRACTICE" : `ROOM ${st && st.code ? st.code : s.code || ""}`;
    leaveBtn.classList.remove("hidden");
  } else {
    key = `${ui.screen}`;
    if (!force && key === ui.lastKey) return;
    html = { hub: renderHub, host: renderHostSetup, join: renderJoin, solo: renderSoloSetup }[ui.screen]();
    viewEl.innerHTML = html;
    headerPill.textContent = "WEB ARENA";
    leaveBtn.classList.add("hidden");
  }
  ui.lastKey = key;
  tick();
}

function tick() {
  const s = ui.session;
  if (ui.screen !== "room" || !s) return;
  const st = s.snapshot();
  if (!st) return;
  const rem = s.remainingMs();
  if (st.status === "QUESTION") {
    const bar = document.getElementById("timerBar");
    const num = document.getElementById("timerNum");
    const total = st.timeLimitSec * 1000;
    if (bar) {
      bar.style.width = `${Math.max(0, Math.min(100, (rem / total) * 100))}%`;
      bar.classList.toggle("urgent", rem <= 4000);
    }
    if (num) num.textContent = `${Math.ceil(rem / 1000)}s`;
  } else if (st.status === "GET_READY") {
    const num = document.getElementById("countdownNum");
    if (num) num.textContent = String(Math.max(1, Math.ceil(rem / 1000)));
  }
}
setInterval(tick, 100);

function go(screen) {
  ui.screen = screen;
  ui.error = "";
  render(true);
  window.scrollTo({ top: 0 });
}

function enterRoom(session) {
  ui.session = session;
  session.onChange = () => render();
  ui.screen = "room";
  ui.error = "";
  render(true);
  window.scrollTo({ top: 0 });
}

function leaveRoom() {
  const s = ui.session;
  if (s) {
    s.close();
    if (!s.isHost) {
      store.sessionRemove("aegis-active-join");
      store.sessionRemove(`aegis-token-${s.code}`);
    }
  }
  ui.session = null;
  setUrlCode(null);
  go("hub");
}

function rememberProfile() {
  store.set("aegis-name", ui.form.name);
  store.set("aegis-avatar", ui.form.avatar);
}

function startJoin(code, name, avatar) {
  store.sessionSet("aegis-active-join", JSON.stringify({ code, name, avatar }));
  setUrlCode(code);
  enterRoom(new ClientSession({ code, name, avatar }));
}

// ---- Event handling ----------------------------------------------------------

viewEl.addEventListener("input", (e) => {
  const field = e.target.dataset && e.target.dataset.field;
  if (!field) return;
  if (field === "code") {
    const cleaned = e.target.value.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6);
    if (cleaned !== e.target.value) e.target.value = cleaned;
    ui.form.code = cleaned;
  } else {
    ui.form[field] = e.target.value;
  }
});

viewEl.addEventListener("keydown", (e) => {
  if (e.key !== "Enter" || !e.target.dataset || !e.target.dataset.field) return;
  const primary = viewEl.querySelector(".primary-btn");
  if (primary && !primary.disabled) primary.click();
});

viewEl.addEventListener("click", (e) => {
  const seg = e.target.closest("[data-seg]");
  if (seg) {
    const group = seg.dataset.seg;
    const raw = seg.dataset.value;
    ui.form[group] = /^\d+$/.test(raw) ? Number(raw) : raw;
    seg.parentElement.querySelectorAll("button").forEach((b) => b.setAttribute("aria-pressed", String(b === seg)));
    return;
  }
  const el = e.target.closest("[data-action]");
  if (!el || el.disabled) return;
  const s = ui.session;
  switch (el.dataset.action) {
    case "nav":
      go(el.dataset.to);
      break;
    case "toggle-hostplays":
      ui.form.hostPlays = !ui.form.hostPlays;
      el.setAttribute("aria-checked", String(ui.form.hostPlays));
      break;
    case "create-room": {
      const name = cleanName(ui.form.name, "Host");
      rememberProfile();
      const session = new HostSession({
        name,
        avatar: ui.form.avatar,
        roundCount: ui.form.roundCount,
        timeLimitSec: ui.form.timeLimitSec,
        pool: ui.form.pool,
        hostPlays: ui.form.hostPlays
      }, { solo: false });
      session.voice.unlock();
      enterRoom(session);
      break;
    }
    case "join-room": {
      const code = ui.form.code.trim().toUpperCase();
      if (!/^[A-Z0-9]{6}$/.test(code)) {
        ui.error = "Enter the 6-character room code shown on the host's screen.";
        render(true);
        document.getElementById("codeInput")?.focus();
        return;
      }
      const name = cleanName(ui.form.name, "Arena Hero");
      rememberProfile();
      startJoin(code, name, ui.form.avatar);
      break;
    }
    case "start-solo": {
      const session = new HostSession({
        name: cleanName(ui.form.name, "You"),
        avatar: ui.form.avatar,
        roundCount: ui.form.roundCount,
        timeLimitSec: ui.form.timeLimitSec,
        pool: ui.form.pool,
        hostPlays: true
      }, { solo: true });
      enterRoom(session);
      session.start();
      break;
    }
    case "start": s?.start(); break;
    case "reveal": s?.reveal(); break;
    case "advance": s?.advance(); break;
    case "next": s?.next(); break;
    case "again": s?.playAgain(); break;
    case "answer": {
      const st = s?.snapshot();
      if (!st || st.status !== "QUESTION") return;
      const idx = Number(el.dataset.i);
      if (s.isHost) {
        const res = s.submitAnswer(s.myId, st.currentQuestionIndex, idx);
        if (!res.ok) toast(res.error);
      } else {
        s.answer(st.currentQuestionIndex, idx);
      }
      break;
    }
    case "voice-replay": s?.voice.replay(); break;
    case "voice-mute": s?.voice.toggleMute(); break;
    case "copy-link": {
      const link = joinLink(s.snapshot().code);
      const done = () => toast("Join link copied");
      if (navigator.clipboard) navigator.clipboard.writeText(link).then(done, () => toast(link));
      else toast(link);
      break;
    }
    case "share-link": {
      const code = s.snapshot().code;
      navigator.share({ title: "Join my Aegis Quiz room", text: `Room code ${code}`, url: joinLink(code) }).catch(() => {});
      break;
    }
    case "rejoin": s?.rejoin(); break;
    case "leave": leaveRoom(); break;
    default: break;
  }
});

function confirmLeave() {
  const s = ui.session;
  if (!s) return true;
  const st = s.snapshot();
  const midMatch = st && st.status !== "LOBBY" && st.status !== "FINISHED" && !s.fatal;
  if (s.isHost && !s.solo && !s.fatal) return confirm("Close this room? Everyone in it will be disconnected.");
  if (midMatch) return confirm("Leave this match?");
  return true;
}

leaveBtn.addEventListener("click", () => { if (confirmLeave()) leaveRoom(); });
document.getElementById("homeBtn").addEventListener("click", () => {
  if (ui.screen === "room") { if (confirmLeave()) leaveRoom(); }
  else go("hub");
});

window.addEventListener("beforeunload", (e) => {
  const s = ui.session;
  if (s && s.isHost && !s.solo && !s.closed && !s.fatal) {
    e.preventDefault();
    e.returnValue = "";
  }
});
window.addEventListener("pagehide", () => {
  const s = ui.session;
  if (s && s.isHost) s.close();
});

// ---- Boot ------------------------------------------------------------------

(function boot() {
  const params = new URLSearchParams(location.search);
  const code = (params.get("code") || "").toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6);
  if (code.length === 6) {
    ui.form.code = code;
    // A refresh mid-match rejoins as the same player (the token lives in sessionStorage).
    let saved = null;
    try { saved = JSON.parse(store.sessionGet("aegis-active-join") || "null"); } catch (_) { saved = null; }
    if (saved && saved.code === code) {
      startJoin(code, saved.name, saved.avatar);
      return;
    }
    go("join");
    return;
  }
  go("hub");
})();
