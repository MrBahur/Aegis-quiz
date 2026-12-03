// Runs the real HostSession and ClientSession from app.js (in a Node vm, see
// harness.mjs) through a whole match, including a rematch and a rejoin. Every
// host message goes through the player's validation and every screen is rendered,
// using benign markup in names and host text to check that nothing renders as HTML.
// Run: node --test "website/tests/*.test.mjs"
import test from "node:test";
import assert from "node:assert/strict";
import { loadApp, fakeConn } from "./harness.mjs";

// A benign marker: if it ever reaches the page as markup, a renderer is unsafe.
const MARKUP = '<b data-probe="1">x</b>';
const ESCAPED = "&lt;b data-probe=&quot;1&quot;&gt;x&lt;/b&gt;";

function assertNoMarkup(html, where) {
  // The raw marker tags only appear if peer text was inserted as HTML. (Escaped text
  // inside a real tag's attribute, like a button label, is fine.)
  assert.ok(!html.includes("<b data-probe") && !html.includes("<i>b</i>"), `peer text rendered as markup on ${where}`);
}

/** A host room with two web players whose names contain markup. */
function setupRoom(app, { roundCount = 2 } = {}) {
  const host = new app.HostSession(
    { name: "Host", avatar: "STRENGTH", roundCount, timeLimitSec: 15, pool: "ALL", hostPlays: true },
    { solo: false }
  );
  const conns = [fakeConn(), fakeConn()];
  host.onMessage(conns[0], { type: "join", name: MARKUP, avatar: "AGILITY", token: "token-a" });
  host.onMessage(conns[1], { type: "join", name: "Bo<i>b</i>", avatar: "<x>", token: "token-b" });
  return { host, conns };
}

/** A player session that receives exactly what the host sent to `conn`. */
function joinAsClient(app, conn) {
  const client = new app.ClientSession({ code: "K7M9P2", name: "Ana", avatar: "AGILITY" });
  for (const msg of conn.sent) client.onMessage(structuredClone(msg));
  conn.sent.length = 0;
  return client;
}

function deliver(client, conn) {
  for (const msg of conn.sent) assert.notEqual(client.onMessage(structuredClone(msg)), null, `rejected a real ${msg.type} message`);
  conn.sent.length = 0;
}

function renderAs(app, session) {
  app.ui.session = session;
  app.ui.screen = "room";
  app.ui.seenUids = null;
  return app.renderRoomBody();
}

test("every real host snapshot passes validation and renders safely in every phase", () => {
  const { app, counters } = loadApp();
  const { host, conns } = setupRoom(app);
  const client = joinAsClient(app, conns[0]);
  assert.match(client.myId, /^p_/);
  const audioBefore = counters.audio;
  const seen = new Set();

  const step = (label) => {
    deliver(client, conns[0]);
    conns[1].sent.length = 0;
    const st = client.snapshot();
    assert.ok(st, `${label}: client has state`);
    assert.equal(st.status, host.room.status, `${label}: client follows the host`);
    seen.add(st.status);
    const playerHtml = renderAs(app, client);
    const hostHtml = renderAs(app, host);
    assertNoMarkup(playerHtml, `player ${label}`);
    assertNoMarkup(hostHtml, `host ${label}`);
    return { st, playerHtml, hostHtml };
  };

  let { playerHtml, hostHtml } = step("lobby");
  assert.ok(playerHtml.includes(ESCAPED), "player lobby shows the name as text");
  assert.ok(hostHtml.includes(ESCAPED), "host lobby shows the name as text");
  assert.ok(hostHtml.includes(`aria-label="Remove ${ESCAPED}"`), "kick button label is escaped");

  for (let round = 0; round < 2; round++) {
    if (round === 0) host.start();
    else host.next();
    step(`get ready ${round}`);
    host.setPhase("QUESTION");
    const { st } = step(`question ${round}`);
    // Reveal-time answer visibility: nothing during QUESTION hints at the answer.
    assert.equal("correctIndex" in st.question, false);
    assert.ok(st.players.every((p) => !("lastAnswerMs" in p)));
    host.onMessage(conns[0], { type: "answer", roundIndex: round, answerIndex: 1 });
    host.onMessage(conns[1], { type: "answer", roundIndex: round, answerIndex: 2 });
    const other = step(`question answered ${round}`).st.players.find((p) => p.uid !== client.myId && p.uid !== "host");
    assert.equal(other.lastAnswerIndex, -1, "other players' picks stay hidden during QUESTION");
    host.reveal();
    const reveal = step(`reveal ${round}`);
    assert.ok(Number.isInteger(reveal.st.question.correctIndex));
    host.advance();
    ({ playerHtml } = step(round === 1 ? "finished" : `leaderboard ${round}`));
  }
  assert.ok(playerHtml.includes(ESCAPED), "results render names as text");

  // Rematch: back to the lobby with the same players.
  host.playAgain();
  const rematch = step("rematch lobby").st;
  assert.equal(rematch.currentQuestionIndex, 0);
  assert.ok(rematch.players.every((p) => p.score === 0));

  assert.deepEqual([...seen].sort(), ["FINISHED", "GET_READY", "LEADERBOARD", "LOBBY", "QUESTION", "REVEAL"]);
  // Host-only hero voices: past its own streak announcer, the player session creates no audio element.
  assert.equal(counters.audio, audioBefore);
  assert.equal(client.voice, undefined);
});

test("a player who drops mid-match rejoins as the same player", () => {
  const { app } = loadApp();
  const { host, conns } = setupRoom(app);
  const client = joinAsClient(app, conns[0]);
  const uid = client.myId;
  host.start();
  host.setPhase("QUESTION");
  host.onDrop(conns[0]);
  const again = fakeConn();
  host.onMessage(again, { type: "join", name: MARKUP, avatar: "AGILITY", token: "token-a" });
  deliver(client, again);
  assert.equal(client.myId, uid);
  assert.equal(client.snapshot().status, "QUESTION");
  assertNoMarkup(renderAs(app, client), "rejoined question");
});

test("invalid snapshots are ignored and never rendered", () => {
  const { app } = loadApp();
  const { host, conns } = setupRoom(app);
  const client = joinAsClient(app, conns[0]);
  const good = client.snapshot();
  const before = renderAs(app, client);

  const bad = [
    { ...good, players: [{ ...good.players[0], score: MARKUP }] },
    { ...good, currentQuestionIndex: MARKUP },
    { ...good, status: MARKUP }
  ];
  for (const state of bad.slice(0, 2)) {
    assert.equal(client.onMessage({ type: "state", state }), null);
    assert.equal(client.snapshot(), good, "kept the last valid state");
    assert.equal(client.fatal, null, "one bad message is not fatal");
    assert.equal(renderAs(app, client), before);
  }
  // A valid snapshot resets the count...
  host.broadcast();
  deliver(client, conns[0]);
  for (const state of bad.slice(0, 2)) client.onMessage({ type: "state", state });
  assert.equal(client.fatal, null);
  // ...and a third bad one in a row tells the player the host's data can't be read.
  client.onMessage({ type: "state", state: bad[2] });
  assert.match(client.fatal, /couldn't read/);
  const html = renderAs(app, client);
  assertNoMarkup(html, "fatal screen");
  assert.ok(!html.includes(MARKUP));
});

test("invalid join metadata ends the session with a safe message", () => {
  const { app } = loadApp();
  const client = new app.ClientSession({ code: "K7M9P2", name: "Ana", avatar: "AGILITY" });
  assert.equal(client.onMessage({ type: "joined", playerId: MARKUP }), null);
  assert.equal(client.myId, null);
  assert.match(client.fatal, /couldn't read/);
  assertNoMarkup(renderAs(app, client), "join failure");
});

test("host error text renders as text and odd types fall back", () => {
  const { app } = loadApp();
  const client = new app.ClientSession({ code: "K7M9P2", name: "Ana", avatar: "AGILITY" });
  client.onMessage({ type: "error", error: MARKUP });
  assert.equal(client.fatal, MARKUP);
  const html = renderAs(app, client);
  assertNoMarkup(html, "host error");
  assert.ok(html.includes(ESCAPED));

  const other = new app.ClientSession({ code: "K7M9P2", name: "Ana", avatar: "AGILITY" });
  other.onMessage({ type: "error", error: { html: MARKUP } });
  assert.equal(other.fatal, "The host rejected the connection.");
  // Unknown and malformed messages are ignored.
  for (const msg of [null, "state", 42, [], { type: 7 }, { type: "unknown" }]) assert.equal(other.onMessage(msg), null);
});

test("the host cleans control and bidi characters out of player names", () => {
  const { app } = loadApp();
  const host = new app.HostSession(
    { name: "Host", avatar: "STRENGTH", roundCount: 1, timeLimitSec: 15, pool: "ALL", hostPlays: false },
    { solo: false }
  );
  host.onMessage(fakeConn(), { type: "join", name: "‮evil\u0000name", avatar: "AGILITY", token: "t" });
  assert.equal(host.players[0].displayName, "evilname");
  assert.ok(app.PeerSchema.sanitizeSnapshot(host.snapshot()));
});
