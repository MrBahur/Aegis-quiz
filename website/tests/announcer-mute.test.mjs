// The in-match Mute button silences hero voice lines only. Killstreak announcer cues
// ("Double Kill", "Rampage", …) must keep playing, in hosted rooms and solo practice.
// Only a silent match chosen at setup (soundOn: false) turns the announcer off.
// Run: node --test "website/tests/*.test.mjs"
import test from "node:test";
import assert from "node:assert/strict";
import { loadApp } from "./harness.mjs";

const BASE = { name: "Host", avatar: "STRENGTH", roundCount: 3, timeLimitSec: 15, pool: "ALL", hostPlays: true };
const ANNOUNCER = "assets/audio/announcer/";

/** Plays `rounds` questions with the host answering each one correctly, ending on that round's REVEAL. */
function answerCorrectly(session, rounds) {
  session.start();
  for (let i = 0; i < rounds; i++) {
    session.setPhase("QUESTION", i);
    const q = session.currentQuestion();
    assert.equal(session.submitAnswer(session.myId, i, q.correctIndex).ok, true);
    if (session.room.status !== "REVEAL") session.setPhase("REVEAL");
  }
}

/** Records every clip the host's media element is asked to play. */
function trackPlayback(voice) {
  const played = [];
  const paused = [];
  const audio = voice.audio;
  audio.play = () => { played.push(audio.src); return Promise.resolve(); };
  audio.pause = () => { paused.push(audio.src); };
  return { played, paused };
}

for (const solo of [false, true]) {
  const mode = solo ? "solo practice" : "hosted room";

  test(`${mode}: announcer plays a double kill with sound on`, () => {
    const { app } = loadApp();
    const session = new app.HostSession(BASE, { solo });
    const { played } = trackPlayback(session.voice);
    answerCorrectly(session, 2);
    assert.equal(played.at(-1), `${ANNOUNCER}double_kill.mp3`);
  });

  test(`${mode}: muting hero voices keeps the announcer`, () => {
    const { app } = loadApp();
    const session = new app.HostSession(BASE, { solo });
    const { played } = trackPlayback(session.voice);
    session.voice.toggleMute();
    assert.equal(session.voice.muted, true);
    answerCorrectly(session, 3);

    assert.deepEqual(played.filter((src) => src.startsWith(ANNOUNCER)), [
      `${ANNOUNCER}double_kill.mp3`,
      `${ANNOUNCER}triple_kill_killing_spree.mp3`
    ]);
    // Hero voice lines stay muted (the silent data: clip is the Start click's autoplay unlock).
    const heroClips = played.filter((src) => !src.startsWith(ANNOUNCER) && !src.startsWith("data:"));
    assert.deepEqual(heroClips, []);
    assert.equal(session.voice.muted, true);
    assert.equal(session.voice.status, "MUTED");
  });

  test(`${mode}: pressing Mute during the reveal doesn't cut the announcer`, () => {
    const { app } = loadApp();
    const session = new app.HostSession(BASE, { solo });
    const { played, paused } = trackPlayback(session.voice);
    answerCorrectly(session, 2);
    assert.equal(played.at(-1), `${ANNOUNCER}double_kill.mp3`);
    const pausesBefore = paused.length;

    session.voice.toggleMute();
    assert.equal(paused.length, pausesBefore, "Mute paused the announcer cue");
    assert.equal(session.voice.status, "MUTED");

    // Leaving the reveal still stops the cue.
    session.setPhase("LEADERBOARD");
    assert.equal(paused.length, pausesBefore + 1);
  });

  test(`${mode}: a silent match plays no announcer`, () => {
    const { app } = loadApp();
    const session = new app.HostSession({ ...BASE, soundOn: false }, { solo });
    const { played } = trackPlayback(session.voice);
    answerCorrectly(session, 3);
    assert.deepEqual(played.filter((src) => src.startsWith(ANNOUNCER)), []);
  });
}
