// Streak announcer cues ("Double Kill", "Triple Kill", …) are per player: each player's
// own device plays their own streak at the reveal. The host tab plays the hero voices,
// and a streak cue only for the host's own answers when the host is playing.
// Run: node --test "website/tests/*.test.mjs"
import test from "node:test";
import assert from "node:assert/strict";
import { loadApp, fakeConn } from "./harness.mjs";

const ANNOUNCER = "assets/audio/announcer/";
const BASE = { name: "Host", avatar: "STRENGTH", roundCount: 4, timeLimitSec: 15, pool: "ALL", hostPlays: true };

/** Records every clip an Audio element is asked to play. */
function trackPlayback(audio) {
  const played = [];
  audio.play = () => { played.push(audio.src); return Promise.resolve(); };
  return played;
}

const cues = (played) => played.filter((src) => src.startsWith(ANNOUNCER)).map((src) => src.slice(ANNOUNCER.length));

/** A host room with two web players, each with a live ClientSession fed by the host. */
function setupRoom(app, config = {}) {
  const host = new app.HostSession({ ...BASE, ...config }, { solo: false });
  const players = ["Ana", "Bo"].map((name, i) => {
    const conn = fakeConn();
    host.onMessage(conn, { type: "join", name, avatar: "AGILITY", token: `token-${i}` });
    const client = new app.ClientSession({ code: host.room.code, name, avatar: "AGILITY" });
    const played = trackPlayback(client.announcer.audio);
    return { conn, client, played };
  });
  const deliver = () => {
    for (const { conn, client } of players) {
      for (const msg of conn.sent) assert.notEqual(client.onMessage(structuredClone(msg)), null, `rejected ${msg.type}`);
      conn.sent.length = 0;
    }
  };
  deliver();
  return { host, players, deliver, hostPlayed: trackPlayback(host.voice.audio) };
}

/**
 * Plays one round. `right` lists who answers correctly ("host", 0, 1); everyone else
 * answers wrong. Ends on that round's REVEAL with every client up to date.
 */
function playRound(host, players, deliver, round, right) {
  if (round === 0) host.start();
  else { host.advance(); host.next(); }
  deliver();
  host.setPhase("QUESTION", round);
  deliver();
  const q = host.currentQuestion();
  const pick = (who) => (right.includes(who) ? q.correctIndex : (q.correctIndex + 1) % 4);
  if (host.room.hostParticipating) host.submitAnswer(host.myId, round, pick("host"));
  players.forEach(({ client }, i) => {
    const uid = host.players.find((p) => p.displayName === client.name).uid;
    host.submitAnswer(uid, round, pick(i));
  });
  if (host.room.status !== "REVEAL") host.setPhase("REVEAL");
  deliver();
}

test("each player hears only their own streak, on their own device", () => {
  const { app } = loadApp();
  const { host, players, deliver, hostPlayed } = setupRoom(app);

  playRound(host, players, deliver, 0, [0, 1]);
  playRound(host, players, deliver, 1, [0, 1]);
  assert.deepEqual(cues(players[0].played), ["double_kill.mp3"]);
  assert.deepEqual(cues(players[1].played), ["double_kill.mp3"]);

  playRound(host, players, deliver, 2, [0]);
  assert.deepEqual(cues(players[0].played), ["double_kill.mp3", "triple_kill_killing_spree.mp3"]);
  assert.deepEqual(cues(players[1].played), ["double_kill.mp3"], "a broken streak plays nothing");

  // The host answered wrong every round, so the host tab never plays a streak cue.
  assert.deepEqual(cues(hostPlayed), []);
});

test("a playing host hears their own streak, not the players'", () => {
  const { app } = loadApp();
  const { host, players, deliver, hostPlayed } = setupRoom(app);

  playRound(host, players, deliver, 0, ["host", 0]);
  playRound(host, players, deliver, 1, ["host", 0]);
  playRound(host, players, deliver, 2, [0]);
  playRound(host, players, deliver, 3, [0]);
  assert.deepEqual(cues(hostPlayed), ["double_kill.mp3"]);
  assert.deepEqual(cues(players[0].played), [
    "double_kill.mp3", "triple_kill_killing_spree.mp3", "ultra_kill_dominating.mp3"
  ]);
  assert.deepEqual(cues(players[1].played), []);
});

test("a spectating host plays hero voices but no streak cues", () => {
  const { app } = loadApp();
  const { host, players, deliver, hostPlayed } = setupRoom(app, { hostPlays: false });

  playRound(host, players, deliver, 0, [0, 1]);
  playRound(host, players, deliver, 1, [0, 1]);
  assert.deepEqual(cues(hostPlayed), []);
  assert.deepEqual(cues(players[0].played), ["double_kill.mp3"]);
});

test("a silent match plays no streak cues on any device", () => {
  const { app } = loadApp();
  const { host, players, deliver, hostPlayed } = setupRoom(app, { soundOn: false });

  playRound(host, players, deliver, 0, ["host", 0, 1]);
  playRound(host, players, deliver, 1, ["host", 0, 1]);
  assert.equal(players[0].client.snapshot().soundOn, false);
  assert.deepEqual(cues(hostPlayed), []);
  for (const { played } of players) assert.deepEqual(cues(played), []);
});

test("the cue plays once per reveal, and not for a player arriving mid-reveal", () => {
  const { app } = loadApp();
  const { host, players, deliver } = setupRoom(app);

  playRound(host, players, deliver, 0, [0]);
  playRound(host, players, deliver, 1, [0]);
  // The host rebroadcasts during the reveal; the cue doesn't repeat.
  host.broadcast();
  deliver();
  assert.deepEqual(cues(players[0].played), ["double_kill.mp3"]);

  // A fresh session (a reload during the reveal) only sees the REVEAL state.
  const late = new app.ClientSession({ code: host.room.code, name: "Ana", avatar: "AGILITY" });
  const latePlayed = trackPlayback(late.announcer.audio);
  host.onMessage(players[0].conn, { type: "join", name: "Ana", avatar: "AGILITY", token: "token-0" });
  for (const msg of players[0].conn.sent) late.onMessage(structuredClone(msg));
  assert.equal(late.snapshot().status, "REVEAL");
  assert.deepEqual(cues(latePlayed), []);
});

test("an older host without soundOn still validates, with sound on", () => {
  const { app } = loadApp();
  const { host } = setupRoom(app);
  const snap = host.buildSnapshot(null);
  delete snap.soundOn;
  assert.equal(app.PeerSchema.sanitizeSnapshot(snap).soundOn, true);
  assert.equal(app.PeerSchema.sanitizeSnapshot({ ...snap, soundOn: "no" }), null);
});
