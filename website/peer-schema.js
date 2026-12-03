/*
 * Aegis Quiz: the schema for messages a player's browser receives from a room host.
 *
 * A host is just another browser on the internet, so a player must treat
 * everything it sends as untrusted. ClientSession passes every host message
 * through these functions. Each one returns a fresh plain object that holds only
 * the known fields, with checked types and ranges, or null when the message is
 * invalid. The renderers in app.js read only these copies, so a host can never
 * get markup, odd types or extra fields onto a player's screen.
 *
 * The limits are generous bounds around what HostSession (app.js) sends today.
 * If the host's messages change, update this file and peer-schema.test.mjs too.
 *
 * Loaded as a classic script (window.AegisPeerSchema) and by Node tests (module.exports).
 */
(function (root) {
  "use strict";

  const STATUSES = ["LOBBY", "GET_READY", "QUESTION", "REVEAL", "LEADERBOARD", "FINISHED"];
  const ATTRIBUTES = ["STRENGTH", "AGILITY", "INTELLIGENCE", "UNIVERSAL"];
  const POOLS = ["ALL", ...ATTRIBUTES];
  const ATTRIBUTE_LABELS = ["Strength", "Agility", "Intelligence", "Universal"];
  const CLIENT_TYPES = ["HOST", "WEB"];
  const PROBE_STATUSES = ["LOBBY", "IN_PROGRESS"];

  const LIMITS = Object.freeze({
    players: 40,          // MAX_PLAYERS in app.js
    rounds: 20,           // sampleQuestions() caps a match at 20 rounds
    choices: 4,
    timeLimitSec: 120,
    phaseMs: 10 * 60 * 1000,
    name: 32,             // player and host names (cleanName() keeps 24)
    heroName: 48,
    heroTitle: 96,
    quote: 600,
    message: 300,         // error text shown to the player
    score: 10000000,
    streak: 1000,
    roundPoints: 5000
  });

  const ROOM_CODE = /^[A-Z0-9]{6}$/;
  const PLAYER_ID = /^[A-Za-z0-9_-]{1,40}$/;
  const HERO_ID = /^[a-z0-9_]{1,48}$/;
  // C0/C1 control characters and the Unicode bidi overrides, which can disguise text.
  // They are removed rather than rejected: a snapshot carries every player's name,
  // so rejecting it would let one player's name break the room for everyone.
  const UNSAFE_CHARS = /[\u0000-\u001f\u007f-\u009f‪-‮⁦-⁩]/g;

  // Only plain data objects count. This rejects arrays, class instances, and objects
  // whose prototype a "__proto__" key replaced while the message was decoded.
  // The prototype test works across realms: it accepts any realm's Object.prototype.
  function isRecord(value) {
    if (value === null || typeof value !== "object" || Array.isArray(value)) return false;
    const proto = Object.getPrototypeOf(value);
    return proto === null || Object.getPrototypeOf(proto) === null;
  }

  function own(obj, key) {
    return Object.prototype.hasOwnProperty.call(obj, key) ? obj[key] : undefined;
  }

  function int(value, min, max) {
    return Number.isInteger(value) && value >= min && value <= max ? value : null;
  }

  function bool(value) {
    return typeof value === "boolean" ? value : null;
  }

  /** A bounded, non-blank string with control and bidi-override characters removed. */
  function text(value, maxLength) {
    if (typeof value !== "string" || value.length > maxLength) return null;
    const clean = value.replace(UNSAFE_CHARS, "");
    return clean.trim() ? clean : null;
  }

  function oneOf(value, allowed) {
    return typeof value === "string" && allowed.includes(value) ? value : null;
  }

  function match(value, pattern) {
    return typeof value === "string" && pattern.test(value) ? value : null;
  }

  /** Copies an array whose every item passes `check`, or returns null. */
  function list(value, check, { min = 0, max }) {
    if (!Array.isArray(value) || value.length < min || value.length > max) return null;
    const out = [];
    for (let i = 0; i < value.length; i++) {
      if (!Object.prototype.hasOwnProperty.call(value, i)) return null; // holes
      const item = check(value[i]);
      if (item === null) return null;
      out.push(item);
    }
    return out;
  }

  function hasNull(record) {
    return Object.values(record).some((v) => v === null);
  }

  function sanitizePlayer(raw, showAnswer) {
    if (!isRecord(raw)) return null;
    const p = {
      uid: match(own(raw, "uid"), PLAYER_ID),
      displayName: text(own(raw, "displayName"), LIMITS.name),
      avatarKey: oneOf(own(raw, "avatarKey"), ATTRIBUTES),
      clientType: oneOf(own(raw, "clientType"), CLIENT_TYPES),
      score: int(own(raw, "score"), 0, LIMITS.score),
      streak: int(own(raw, "streak"), 0, LIMITS.streak),
      bestStreak: int(own(raw, "bestStreak"), 0, LIMITS.streak),
      correctCount: int(own(raw, "correctCount"), 0, LIMITS.rounds),
      answered: bool(own(raw, "answered")),
      lastAnswerIndex: int(own(raw, "lastAnswerIndex"), -1, LIMITS.choices - 1),
      lastAnswerCorrect: bool(own(raw, "lastAnswerCorrect")),
      lastRoundPoints: int(own(raw, "lastRoundPoints"), 0, LIMITS.roundPoints),
      connected: bool(own(raw, "connected"))
    };
    // Answer timing is only sent once answers are shown (REVEAL and later).
    if (showAnswer) {
      p.lastAnswerMs = int(own(raw, "lastAnswerMs"), -1, LIMITS.phaseMs);
      p.lastStreakBroken = bool(own(raw, "lastStreakBroken"));
    }
    return hasNull(p) ? null : p;
  }

  function sanitizeQuestion(raw, withAnswer) {
    if (!isRecord(raw)) return null;
    const n = LIMITS.choices;
    const q = {
      quote: text(own(raw, "quote"), LIMITS.quote),
      choices: list(own(raw, "choices"), (v) => text(v, LIMITS.heroName), { min: n, max: n }),
      choiceIds: list(own(raw, "choiceIds"), (v) => match(v, HERO_ID), { min: n, max: n })
    };
    // During QUESTION the answer fields are dropped even if a host sends them.
    if (withAnswer) {
      q.correctIndex = int(own(raw, "correctIndex"), 0, n - 1);
      q.correctHeroName = text(own(raw, "correctHeroName"), LIMITS.heroName);
      q.correctHeroTitle = text(own(raw, "correctHeroTitle"), LIMITS.heroTitle);
      q.correctHeroAttribute = oneOf(own(raw, "correctHeroAttribute"), ATTRIBUTE_LABELS);
    }
    return hasNull(q) ? null : q;
  }

  /**
   * Validates a room snapshot ({ type: "state", state }) from the host.
   * Returns a sanitized copy, or null if any field is missing, mistyped or out of range.
   */
  function sanitizeSnapshot(raw) {
    if (!isRecord(raw)) return null;
    const status = oneOf(own(raw, "status"), STATUSES);
    if (!status) return null;
    const showAnswer = status === "REVEAL" || status === "LEADERBOARD" || status === "FINISHED";

    const roundCount = int(own(raw, "roundCount"), 1, LIMITS.rounds);
    const st = {
      code: match(own(raw, "code"), ROOM_CODE),
      hostName: text(own(raw, "hostName"), LIMITS.name),
      status,
      roundCount,
      timeLimitSec: int(own(raw, "timeLimitSec"), 1, LIMITS.timeLimitSec),
      attributeFilter: oneOf(own(raw, "attributeFilter"), POOLS),
      hostParticipating: bool(own(raw, "hostParticipating")),
      // Optional so an older host's snapshots still validate (sound on).
      soundOn: own(raw, "soundOn") == null ? true : bool(own(raw, "soundOn")),
      currentQuestionIndex: roundCount === null ? null : int(own(raw, "currentQuestionIndex"), 0, roundCount - 1),
      remainingMs: int(own(raw, "remainingMs"), 0, LIMITS.phaseMs),
      // Full length of the timed phase, for the auto-advance progress bars. Optional
      // so an older host's snapshots still validate (0 = no bar).
      phaseMs: own(raw, "phaseMs") == null ? 0 : int(own(raw, "phaseMs"), 0, LIMITS.phaseMs),
      answeredCount: int(own(raw, "answeredCount"), 0, LIMITS.players),
      activeCount: int(own(raw, "activeCount"), 0, LIMITS.players),
      players: list(own(raw, "players"), (p) => sanitizePlayer(p, showAnswer), { max: LIMITS.players }),
      voteCounts: list(own(raw, "voteCounts"), (v) => int(v, 0, LIMITS.players), { min: LIMITS.choices, max: LIMITS.choices })
    };
    if (hasNull(st)) return null;
    if (new Set(st.players.map((p) => p.uid)).size !== st.players.length) return null;

    // Phase-specific question data: none before the question, no answer during it,
    // and the full answer at REVEAL. The scoreboard and results don't use it.
    const rawQuestion = own(raw, "question");
    if (status === "QUESTION" || status === "REVEAL") {
      st.question = sanitizeQuestion(rawQuestion, status === "REVEAL");
      if (!st.question) return null;
    } else if (showAnswer && rawQuestion != null) {
      st.question = sanitizeQuestion(rawQuestion, true);
      if (!st.question) return null;
    } else {
      st.question = null;
    }
    return st;
  }

  /** Validates { type: "joined", playerId, roomCode }. Returns { playerId } or null. */
  function sanitizeJoined(msg) {
    if (!isRecord(msg)) return null;
    const playerId = match(own(msg, "playerId"), PLAYER_ID);
    return playerId ? { playerId } : null;
  }

  /** Host-supplied message text (errors), or `fallback` when it isn't plain, short text. */
  function peerText(value, fallback) {
    const clean = text(value, LIMITS.message);
    return clean === null ? fallback : clean.trim();
  }

  /** Validates the Join screen's { type: "probeInfo" } reply. */
  function sanitizeProbeInfo(msg) {
    if (!isRecord(msg)) return null;
    const info = {
      status: oneOf(own(msg, "status"), PROBE_STATUSES),
      playerCount: int(own(msg, "playerCount"), 0, LIMITS.players),
      maxPlayers: int(own(msg, "maxPlayers"), 1, LIMITS.players)
    };
    return hasNull(info) ? null : info;
  }

  /** Removes the characters `text()` strips, for names the host cleans before sending. */
  function stripUnsafeChars(value) {
    return String(value ?? "").replace(UNSAFE_CHARS, "");
  }

  const api = Object.freeze({ LIMITS, sanitizeSnapshot, sanitizeJoined, sanitizeProbeInfo, peerText, stripUnsafeChars });
  if (typeof module === "object" && module && module.exports) module.exports = api;
  else root.AegisPeerSchema = api;
})(typeof window !== "undefined" ? window : globalThis);
