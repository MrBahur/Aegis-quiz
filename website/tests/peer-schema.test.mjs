// Unit tests for website/peer-schema.js, the player's validation of host messages.
// Run: node --test website/tests/
import test from "node:test";
import assert from "node:assert/strict";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const schema = require("../peer-schema.js");
const { sanitizeSnapshot, sanitizeJoined, sanitizeProbeInfo, peerText, LIMITS } = schema;

// A benign marker: if it ever reaches the page as markup, the renderer is unsafe.
const MARKUP = '<b data-probe="1">x</b>';

function player(overrides = {}) {
  return {
    uid: "p_abc123defg", displayName: "Ana", avatarKey: "AGILITY", clientType: "WEB",
    score: 1200, streak: 2, bestStreak: 2, correctCount: 2, answered: true,
    lastAnswerIndex: 1, lastAnswerCorrect: true, lastRoundPoints: 900, connected: true,
    ...overrides
  };
}

function snapshot(status = "LOBBY", overrides = {}) {
  const showAnswer = ["REVEAL", "LEADERBOARD", "FINISHED"].includes(status);
  const question = status === "QUESTION"
    ? { quote: "A quote.", choices: ["Axe", "Lina", "Lion", "Pudge"], choiceIds: ["axe", "lina", "lion", "pudge"] }
    : showAnswer
      ? {
          quote: "A quote.", choices: ["Axe", "Lina", "Lion", "Pudge"], choiceIds: ["axe", "lina", "lion", "pudge"],
          correctIndex: 2, correctHeroName: "Lion", correctHeroTitle: "the Demon Witch", correctHeroAttribute: "Intelligence"
        }
      : null;
  return {
    code: "K7M9P2", hostName: "Host", status, roundCount: 5, timeLimitSec: 15, attributeFilter: "ALL",
    hostParticipating: true, currentQuestionIndex: 0, remainingMs: 4000, answeredCount: 1, activeCount: 2,
    players: [
      player(showAnswer ? { lastAnswerMs: 2400, lastStreakBroken: false } : {}),
      player({ uid: "host", displayName: "Host", clientType: "HOST", ...(showAnswer ? { lastAnswerMs: -1, lastStreakBroken: true } : {}) })
    ],
    voteCounts: [0, 0, 1, 0],
    question,
    ...overrides
  };
}

test("accepts a well-formed snapshot in every phase", () => {
  for (const status of ["LOBBY", "GET_READY", "QUESTION", "REVEAL", "LEADERBOARD", "FINISHED"]) {
    const st = sanitizeSnapshot(snapshot(status));
    assert.ok(st, status);
    assert.equal(st.status, status);
    assert.equal(st.players.length, 2);
  }
});

test("keeps phaseMs for the progress bars and defaults it to 0 when missing", () => {
  assert.equal(sanitizeSnapshot(snapshot("REVEAL", { phaseMs: 6000 })).phaseMs, 6000);
  assert.equal(sanitizeSnapshot(snapshot("LEADERBOARD")).phaseMs, 0);
});

test("returns a fresh copy with only known fields", () => {
  const raw = snapshot("LOBBY", { extra: "field", players: [player({ injected: MARKUP })] });
  const st = sanitizeSnapshot(raw);
  assert.ok(st);
  assert.equal("extra" in st, false);
  assert.equal("injected" in st.players[0], false);
  assert.notEqual(st.players, raw.players);
  raw.players[0].displayName = "changed later";
  assert.equal(st.players[0].displayName, "Ana");
});

test("keeps markup in text fields as plain text (the renderer escapes it)", () => {
  const st = sanitizeSnapshot(snapshot("LOBBY", { hostName: MARKUP, players: [player({ displayName: MARKUP })] }));
  assert.equal(st.hostName, MARKUP);
  assert.equal(st.players[0].displayName, MARKUP);
});

test("strips control and bidi-override characters instead of rejecting the room", () => {
  const st = sanitizeSnapshot(snapshot("LOBBY", { players: [player({ displayName: "A‮na\u0007" })] }));
  assert.equal(st.players[0].displayName, "Ana");
  assert.equal(schema.stripUnsafeChars("x\u0000y⁦z"), "xyz");
});

const INVALID_TYPES = {
  "not an object": "LOBBY",
  "an array": [],
  "unknown status": { status: "HACKED" },
  "numeric string score": { players: [player({ score: "1200" })] },
  "markup as a number field": { currentQuestionIndex: MARKUP },
  "markup as roundCount": { roundCount: MARKUP },
  "fractional score": { players: [player({ score: 1.5 })] },
  "negative score": { players: [player({ score: -1 })] },
  "NaN remainingMs": { remainingMs: Number.NaN },
  "huge remainingMs": { remainingMs: LIMITS.phaseMs + 1 },
  "string phaseMs": { phaseMs: "6000" },
  "huge phaseMs": { phaseMs: LIMITS.phaseMs + 1 },
  "players as a string": { players: MARKUP },
  "too many players": { players: Array.from({ length: LIMITS.players + 1 }, (_, i) => player({ uid: `p_${i}` })) },
  "duplicate player ids": { players: [player(), player()] },
  "player id with markup": { players: [player({ uid: MARKUP })] },
  "object display name": { players: [player({ displayName: { toString: () => MARKUP } })] },
  "blank display name": { players: [player({ displayName: "   " })] },
  "overlong display name": { players: [player({ displayName: "x".repeat(LIMITS.name + 1) })] },
  "unknown avatar": { players: [player({ avatarKey: MARKUP })] },
  "boolean as string": { players: [player({ connected: "true" })] },
  "three vote counts": { voteCounts: [0, 0, 0] },
  "string vote count": { voteCounts: [0, "1", 0, 0] },
  "unknown attribute filter": { attributeFilter: MARKUP },
  "room code with markup": { code: MARKUP },
  "current round past the end": { currentQuestionIndex: 5 },
  "sparse player list": { players: [, player()] } // eslint-disable-line no-sparse-arrays
};

test("rejects invalid types and out-of-range values", () => {
  for (const [name, overrides] of Object.entries(INVALID_TYPES)) {
    const raw = overrides && typeof overrides === "object" && !Array.isArray(overrides) ? snapshot("LOBBY", overrides) : overrides;
    assert.equal(sanitizeSnapshot(raw), null, name);
  }
});

test("rejects objects whose prototype was replaced by a __proto__ key", () => {
  // A decoder that does obj[key] = value turns a "__proto__" key into the prototype.
  const decoded = {};
  decoded["__proto__"] = snapshot("LOBBY");
  assert.equal(sanitizeSnapshot(decoded), null);
  const decodedPlayer = {};
  decodedPlayer["__proto__"] = player();
  assert.equal(sanitizeSnapshot(snapshot("LOBBY", { players: [decodedPlayer] })), null);
  // JSON.parse keeps "__proto__" as an ordinary own key, which is simply ignored.
  const parsed = JSON.parse(JSON.stringify(snapshot("LOBBY")).replace("{", '{"__proto__":{"status":"FINISHED"},'));
  assert.equal(sanitizeSnapshot(parsed).status, "LOBBY");
});

test("enforces phase-specific question fields", () => {
  // Required while a question is open or revealed.
  assert.equal(sanitizeSnapshot(snapshot("QUESTION", { question: null })), null);
  assert.equal(sanitizeSnapshot(snapshot("REVEAL", { question: null })), null);
  // REVEAL needs the answer.
  const noAnswer = snapshot("REVEAL");
  delete noAnswer.question.correctIndex;
  assert.equal(sanitizeSnapshot(noAnswer), null);
  // Choices must be exactly four names and four hero ids.
  assert.equal(sanitizeSnapshot(snapshot("QUESTION", { question: { quote: "q", choices: ["a", "b", "c"], choiceIds: ["a", "b", "c"] } })), null);
  assert.equal(sanitizeSnapshot(snapshot("QUESTION", { question: { quote: "q", choices: ["a", "b", "c", "d"], choiceIds: ["a", "b", "c", MARKUP] } })), null);
  assert.equal(sanitizeSnapshot(snapshot("REVEAL", { question: { ...snapshot("REVEAL").question, correctIndex: 4 } })), null);
  assert.equal(sanitizeSnapshot(snapshot("REVEAL", { question: { ...snapshot("REVEAL").question, correctHeroAttribute: MARKUP } })), null);
  // Before a question there is nothing to show, whatever the host sends.
  const early = sanitizeSnapshot(snapshot("GET_READY", { question: snapshot("REVEAL").question }));
  assert.equal(early.question, null);
  // The scoreboard and results may omit the question.
  assert.equal(sanitizeSnapshot(snapshot("LEADERBOARD", { question: null })).question, null);
});

test("never keeps answer data during QUESTION", () => {
  const leaky = snapshot("QUESTION", { question: { ...snapshot("REVEAL").question } });
  const st = sanitizeSnapshot(leaky);
  assert.ok(st);
  for (const key of ["correctIndex", "correctHeroName", "correctHeroTitle", "correctHeroAttribute"]) {
    assert.equal(key in st.question, false, key);
  }
  // Answer timing is only kept once answers are shown.
  const timed = sanitizeSnapshot(snapshot("QUESTION", { players: [player({ lastAnswerMs: 1000, lastStreakBroken: true })] }));
  assert.equal("lastAnswerMs" in timed.players[0], false);
  assert.equal("lastStreakBroken" in timed.players[0], false);
});

test("validates join metadata", () => {
  assert.deepEqual(sanitizeJoined({ type: "joined", playerId: "p_abc123defg", roomCode: "K7M9P2" }), { playerId: "p_abc123defg" });
  for (const bad of [null, "joined", { playerId: 7 }, { playerId: MARKUP }, { playerId: "" }, { playerId: "x".repeat(41) }, {}]) {
    assert.equal(sanitizeJoined(bad), null, JSON.stringify(bad));
  }
});

test("validates probe replies", () => {
  assert.deepEqual(
    sanitizeProbeInfo({ type: "probeInfo", status: "LOBBY", playerCount: 3, maxPlayers: 40, hostName: MARKUP }),
    { status: "LOBBY", playerCount: 3, maxPlayers: 40 }
  );
  for (const bad of [{ status: "OPEN", playerCount: 1, maxPlayers: 40 }, { status: "LOBBY", playerCount: "3", maxPlayers: 40 }, { status: "LOBBY", playerCount: 1, maxPlayers: 0 }]) {
    assert.equal(sanitizeProbeInfo(bad), null, JSON.stringify(bad));
  }
});

test("host error text falls back when it isn't short plain text", () => {
  assert.equal(peerText("  This room is full.  ", "fallback"), "This room is full.");
  assert.equal(peerText(MARKUP, "fallback"), MARKUP); // still text; rendered escaped
  assert.equal(peerText({ toString: () => "x" }, "fallback"), "fallback");
  assert.equal(peerText("x".repeat(LIMITS.message + 1), "fallback"), "fallback");
  assert.equal(peerText("", "fallback"), "fallback");
});
