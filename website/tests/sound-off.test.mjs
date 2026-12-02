// The "Hero voices" setup toggle: a room or solo practice created with soundOn: false
// stays silent for the whole match (no Replay or Unmute), while the default still plays voices.
// Run: node --test "website/tests/*.test.mjs"
import test from "node:test";
import assert from "node:assert/strict";
import { loadApp } from "./harness.mjs";

const BASE = { name: "Host", avatar: "STRENGTH", roundCount: 2, timeLimitSec: 15, pool: "ALL", hostPlays: true };

function questionSrc(session) {
  session.start();
  session.setPhase("QUESTION");
  return session.voice.audio.src;
}

for (const solo of [false, true]) {
  const mode = solo ? "solo practice" : "hosted room";

  test(`${mode} created with sound off starts muted and plays no voice`, async () => {
    const { app } = loadApp();
    const session = new app.HostSession({ ...BASE, soundOn: false }, { solo });
    assert.equal(session.voice.muted, true);
    assert.equal(session.voice.status, "MUTED");
    questionSrc(session);
    await new Promise((r) => setImmediate(r));
    assert.equal(session.voice.status, "MUTED");
    assert.equal(session.voice.audioActive, false);

    // Mid-game controls can't turn the sound back on.
    session.voice.toggleMute();
    session.voice.replay();
    await new Promise((r) => setImmediate(r));
    assert.equal(session.voice.muted, true);
    assert.equal(session.voice.status, "MUTED");

    // Neither the question nor the reveal screen offers voice controls.
    app.ui.session = session;
    app.ui.screen = "room";
    for (const phase of ["QUESTION", "REVEAL"]) {
      session.setPhase(phase);
      const html = app.renderRoomBody();
      assert.ok(!html.includes("voice_replay_button"), `Replay shown on ${phase}`);
      assert.ok(!html.includes("voice_mute_button"), `Mute shown on ${phase}`);
    }
  });

  test(`${mode} with sound on still shows the voice controls`, () => {
    const { app } = loadApp();
    const session = new app.HostSession(BASE, { solo });
    questionSrc(session);
    app.ui.session = session;
    app.ui.screen = "room";
    assert.ok(app.renderRoomBody().includes("voice_mute_button"));
  });

  test(`${mode} keeps voices on by default`, () => {
    const { app } = loadApp();
    const session = new app.HostSession(BASE, { solo });
    assert.equal(session.voice.muted, false);
    questionSrc(session);
    assert.equal(session.voice.status, "LOADING");
  });
}
