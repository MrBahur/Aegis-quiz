// Behavioural tests for the browser page the Android host serves (app/src/main/assets/web/index.html).
// Run: node --test app/src/test/web/*.test.mjs
import test from "node:test";
import assert from "node:assert/strict";
import {
  loadPage, flush, probeOk, joinOk, snapshot, player, QUESTION, CODE, TOKEN, ME, RANK_FIXTURE
} from "./lan-page-harness.mjs";

const TOKEN_KEY = `aegis_lan_token_192.168.1.20:8080_${CODE}`;
const JOIN_KEY = "aegis_lan_join_192.168.1.20:8080";
// Values built inside the vm context belong to another realm; compare plain copies.
const plain = (v) => JSON.parse(JSON.stringify(v));

function deferred() {
  let resolve;
  const promise = new Promise((r) => { resolve = r; });
  return { promise, resolve };
}

/** A handler routing by path; unknown paths 404. */
function routes(map) {
  return (req) => {
    const p = new URL(req.url, "http://h").pathname;
    const fn = map[p];
    if (!fn) return { status: 404, body: { ok: false, reason: "not_found" } };
    return fn(req);
  };
}

function joinRequests(page) {
  return page.requests.filter((r) => r.url.startsWith("/api/join"));
}

async function joinedPage(stateBody, extraRoutes = {}, { played } = {}) {
  let snap = stateBody;
  const page = loadPage({
    played,
    handler: routes({
      "/api/probe": () => probeOk(),
      "/api/join": () => joinOk(),
      "/api/state": () => ({ status: 200, body: typeof snap === "function" ? snap() : snap }),
      ...extraRoutes
    })
  });
  await flush();
  page.input("nameInput", "Me");
  page.input("codeInput", CODE);
  await page.api.joinRoom();
  await flush();
  page.setSnapshot = (s) => { snap = s; };
  return page;
}

test("a second join while one is in flight sends no second request", async () => {
  const gate = deferred();
  const page = loadPage({
    handler: routes({
      "/api/probe": () => probeOk(),
      "/api/join": () => gate.promise,
      "/api/state": () => ({ status: 200, body: snapshot() })
    })
  });
  await flush();
  page.input("codeInput", CODE);
  page.click("joinBtn");
  page.click("joinBtn");
  page.api.joinRoom();
  await flush();
  assert.equal(joinRequests(page).length, 1);
  assert.match(page.app.innerHTML, /id="joinBtn" disabled/);
  gate.resolve(joinOk());
  await flush();
  assert.equal(page.state.view, "room");
  assert.equal(joinRequests(page).length, 1);
});

test("join sends protocol 2 and never puts the token in a URL", async () => {
  const page = await joinedPage(snapshot());
  const join = joinRequests(page)[0];
  assert.equal(join.body.protocol, 2);
  assert.equal(join.body.code, CODE);
  assert.equal(join.headers["X-Aegis-Token"], undefined, "a first join has no token");
  await page.advance(500);
  const polls = page.requests.filter((r) => r.url.startsWith("/api/state"));
  assert.ok(polls.length >= 1);
  for (const r of page.requests) assert.ok(!r.url.includes(TOKEN), `token leaked in ${r.url}`);
  for (const r of polls) assert.equal(r.headers["X-Aegis-Token"], TOKEN);
  assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), TOKEN);
  assert.equal(page.ctx.localStorage.map.size >= 0, true);
  for (const v of page.ctx.localStorage.map.values()) assert.ok(!v.includes(TOKEN), "token must not be in localStorage");
});

test("typed drafts survive probe completion and re-renders", async () => {
  const gate = deferred();
  const page = loadPage({ handler: routes({ "/api/probe": () => gate.promise }) });
  await flush();
  page.input("nameInput", "Drafty");
  page.input("codeInput", "ZZZ999");
  page.click(null, { crest: "AGILITY" }); // forces a full render
  gate.resolve(probeOk());
  await flush();
  page.api.render();
  assert.match(page.app.innerHTML, /value="Drafty"/);
  assert.match(page.app.innerHTML, /value="ZZZ999"/);
  assert.equal(page.state.draftCode, "ZZZ999", "the probe must not replace a typed code");
  assert.match(page.probeBanner.innerHTML + page.app.innerHTML, /running room ABC123, not ZZZ999/);
});

test("a stale probe reply is ignored", async () => {
  const first = deferred();
  let n = 0;
  const page = loadPage({
    handler: routes({ "/api/probe": () => (++n === 1 ? first.promise : probeOk({ code: "NEW111" })) })
  });
  await flush();
  await page.api.probeHost();
  first.resolve(probeOk({ code: "OLD000" }));
  await flush();
  assert.equal(page.state.probe.code, "NEW111");
});

test("join reply validation rejects a bad token, a foreign room and a bad generation", async () => {
  for (const bad of [
    joinOk({ token: "short" }),
    joinOk({ roomCode: "OTHER1" }),
    joinOk({ playerId: "<script>" }),
    joinOk({ matchGeneration: "1" }),
    { status: 200, raw: "not json" }
  ]) {
    const page = loadPage({ handler: routes({ "/api/probe": () => probeOk(), "/api/join": () => bad }) });
    await flush();
    page.input("codeInput", CODE);
    await page.api.joinRoom();
    await flush();
    assert.equal(page.state.view, "form", JSON.stringify(bad));
    assert.ok(page.state.error.length > 0);
    assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), null);
  }
});

test("join failures map to distinct outcomes", async () => {
  const cases = [
    [{ status: 404, body: { ok: false, reason: "closed", error: "Room closed" } }, "fatal", /Room closed/],
    [{ status: 404, body: { ok: false, reason: "wrong_room", error: "Wrong room" } }, "form", /Wrong room/],
    [{ status: 400, body: { ok: false, reason: "full", error: "This room is full." } }, "form", /full/],
    [{ status: 400, body: { ok: false, reason: "started", error: "Match already started." } }, "form", /started/],
    [{ status: 503, body: { ok: false, reason: "busy" } }, "form", /busy/]
  ];
  for (const [resp, view, text] of cases) {
    const page = loadPage({ handler: routes({ "/api/probe": () => probeOk(), "/api/join": () => resp }) });
    await flush();
    page.input("codeInput", CODE);
    await page.api.joinRoom();
    await flush();
    assert.equal(page.state.view, view, resp.body.reason);
    assert.match(page.app.innerHTML, text, resp.body.reason);
  }
});

test("lost connection retries, then offers Retry that resumes the same seat", async () => {
  let up = true;
  const page = await joinedPage(snapshot());
  page.ctx.fetch = ((orig) => async (url, init) => {
    if (!up) { page.requests.push({ url, headers: init?.headers || {} }); throw new Error("offline"); }
    return orig(url, init);
  })(page.ctx.fetch);
  up = false;
  await page.advance(500);
  assert.equal(page.state.reconnecting, 1);
  assert.match(page.app.innerHTML, /Reconnecting \(1\/5\)/);
  await page.advance(1500 * 6);
  assert.equal(page.state.view, "fatal");
  assert.match(page.app.innerHTML, /id="retryBtn"/);
  assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), TOKEN, "retry keeps the room token");
  up = true;
  page.click("retryBtn");
  await flush();
  const lastJoin = joinRequests(page).at(-1);
  assert.equal(lastJoin.headers["X-Aegis-Token"], TOKEN);
  assert.equal(page.state.view, "room");
});

test("a refresh that cannot reach the host keeps the token and offers Retry", async () => {
  const session = {
    [TOKEN_KEY]: TOKEN,
    [JOIN_KEY]: JSON.stringify({ code: CODE, name: "Me", avatar: "AGILITY" })
  };
  let reachable = false;
  const page = loadPage({
    search: `?code=${CODE}`,
    session,
    handler: routes({
      "/api/probe": () => probeOk(),
      "/api/join": () => { if (!reachable) throw new Error("offline"); return joinOk(); },
      "/api/state": () => ({ status: 200, body: snapshot() })
    })
  });
  await flush();
  assert.equal(joinRequests(page)[0].headers["X-Aegis-Token"], TOKEN, "boot resumes with the saved token");
  assert.equal(page.state.view, "fatal");
  assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), TOKEN);
  reachable = true;
  page.click("retryBtn");
  await flush();
  assert.equal(page.state.view, "room");
  assert.equal(page.state.avatarKey, "AGILITY");
});

test("a saved token for another room is not used", async () => {
  const otherKey = "aegis_lan_token_192.168.1.20:8080_OTHER1";
  const page = loadPage({
    search: `?code=${CODE}`,
    session: { [otherKey]: TOKEN, [JOIN_KEY]: JSON.stringify({ code: "OTHER1", name: "Me" }) },
    handler: routes({ "/api/probe": () => probeOk(), "/api/join": () => joinOk() })
  });
  await flush();
  assert.equal(joinRequests(page).length, 0, "no automatic rejoin into a different room");
  await page.api.joinRoom({ code: CODE });
  await flush();
  assert.equal(joinRequests(page)[0].headers["X-Aegis-Token"], undefined);
});

test("expired credentials: bounded token rejoin, then a clean new-player path", async () => {
  let joins = 0;
  const page = await joinedPage(snapshot(), {
    "/api/join": () => (++joins === 1 ? joinOk() : { status: 401, body: { ok: false, reason: "session_expired" } })
  });
  page.setSnapshot(null);
  page.ctx.fetch = ((orig) => async (url, init) => {
    if (url.startsWith("/api/state")) {
      page.requests.push({ url, headers: init?.headers || {} });
      return { status: 401, text: async () => JSON.stringify({ ok: false, reason: "session_expired" }) };
    }
    return orig(url, init);
  })(page.ctx.fetch);
  await page.advance(500);
  await flush();
  const rejoin = joinRequests(page).at(-1);
  assert.equal(rejoin.headers["X-Aegis-Token"], TOKEN);
  assert.equal(page.state.view, "form");
  assert.match(page.state.error, /expired/);
  assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), null, "expired credentials are cleared");
  assert.equal(page.ctx.sessionStorage.getItem(JOIN_KEY), null);
});

test("removed and closed clear credentials and show a terminal screen", async () => {
  for (const [reason, title] of [["removed", /Removed/], ["closed", /Room closed/]]) {
    const page = await joinedPage({ ok: false, reason });
    page.ctx.fetch = ((orig) => async (url, init) => {
      if (url.startsWith("/api/state")) return { status: reason === "removed" ? 403 : 404, text: async () => JSON.stringify({ ok: false, reason }) };
      return orig(url, init);
    })(page.ctx.fetch);
    await page.advance(500);
    assert.equal(page.state.view, "fatal");
    assert.match(page.app.innerHTML, title);
    assert.doesNotMatch(page.app.innerHTML, /id="retryBtn"/);
    assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), null);
  }
});

test("leave sends the token in a header and clears credentials", async () => {
  const page = await joinedPage(snapshot(), { "/api/leave": () => ({ status: 200, body: { ok: true } }) });
  page.click("leaveBtn");
  await flush();
  const leave = page.requests.find((r) => r.url === "/api/leave");
  assert.equal(leave.headers["X-Aegis-Token"], TOKEN);
  assert.equal(leave.body.playerId, undefined);
  assert.equal(page.ctx.sessionStorage.getItem(TOKEN_KEY), null);
  assert.equal(page.state.view, "form");
});

test("snapshot validator rejects malformed host input", () => {
  const page = loadPage({ handler: routes({ "/api/probe": () => probeOk() }) });
  const { sanitizeSnapshot } = page.api;
  const q = { status: "QUESTION", question: QUESTION, remainingMs: 5000 };
  assert.ok(sanitizeSnapshot(snapshot(q), ME, CODE));
  const bad = {
    "round == roundCount": snapshot({ ...q, currentQuestionIndex: 5 }),
    "string boolean": snapshot({ players: [player(ME, { answered: "false" })] }),
    "string number": snapshot({ players: [player(ME, { score: "100" })] }),
    "float index": snapshot({ ...q, currentQuestionIndex: 0.5 }),
    "huge round count": snapshot({ roundCount: 9999 }),
    "foreign room": snapshot({ code: "OTHER1" }),
    "unknown status": snapshot({ status: "PAUSED" }),
    "3 choices": snapshot({ ...q, question: { ...QUESTION, choices: QUESTION.choices.slice(0, 3) } }),
    "duplicate choices": snapshot({ ...q, question: { ...QUESTION, choices: ["Axe", "Axe", "Bane", "Lina"] } }),
    "bad hero id": snapshot({ ...q, question: { ...QUESTION, choiceIds: ["antimage", "../x", "bane", "lina"] } }),
    "reveal without answer": snapshot({ status: "REVEAL", question: QUESTION }),
    "duplicate uid": snapshot({ players: [player(ME), player(ME)] }),
    "bad match generation": snapshot({ matchGeneration: "2" }),
    "bad voteCounts": snapshot({ status: "REVEAL", question: { ...QUESTION, correctIndex: 1 }, voteCounts: [1, 2] })
  };
  for (const [name, raw] of Object.entries(bad)) assert.equal(sanitizeSnapshot(raw, ME, CODE), null, name);
  // Older hosts send avatarKey instead of avatar.
  const legacy = sanitizeSnapshot(snapshot({ players: [{ ...player(ME), avatar: undefined, avatarKey: "INTELLIGENCE" }] }), ME, CODE);
  assert.equal(legacy.players[0].avatar, "INTELLIGENCE");
});

test("answer privacy: QUESTION never exposes the answer or other players' picks", () => {
  const page = loadPage({ handler: routes({ "/api/probe": () => probeOk() }) });
  const leaky = snapshot({
    status: "QUESTION",
    remainingMs: 5000,
    question: { ...QUESTION, correctIndex: 2, correctHeroName: "Bane" },
    voteCounts: [0, 0, 3, 0],
    players: [
      player(ME, { answered: true, lastRoundIndex: 0, lastAnswerIndex: 1 }),
      player("other", { answered: true, lastRoundIndex: 0, lastAnswerIndex: 2, lastAnswerCorrect: true, lastRoundPoints: 900 })
    ]
  });
  const snap = page.api.sanitizeSnapshot(leaky, ME, CODE);
  assert.equal(snap.question.correctIndex, null);
  assert.equal(snap.question.correctHeroName, null);
  assert.deepEqual(plain(snap.voteCounts), [0, 0, 0, 0]);
  const other = snap.players.find((p) => p.uid === "other");
  assert.equal(other.lastAnswerIndex, -1);
  assert.equal(other.lastAnswerCorrect, false);
  assert.equal(other.lastRoundPoints, 0);
  assert.equal(snap.players.find((p) => p.uid === ME).lastAnswerIndex, 1, "your own pick stays visible");
});

test("peer text is escaped when rendered", async () => {
  const page = await joinedPage(snapshot({
    hostName: "<img src=x onerror=alert(1)>",
    players: [player(ME, { displayName: "Me" }), player("evil", { displayName: "<script>x</script>" })]
  }));
  await page.advance(500);
  assert.doesNotMatch(page.app.innerHTML, /<script>x/);
  assert.doesNotMatch(page.app.innerHTML, /<img src=x/);
  assert.match(page.app.innerHTML, /&lt;script&gt;x&lt;\/script&gt;/);
});

test("a late answer completion does not touch a newer round", async () => {
  const gate = deferred();
  const page = await joinedPage(
    snapshot({ status: "QUESTION", remainingMs: 15000, question: QUESTION }),
    { "/api/answer": () => gate.promise }
  );
  await page.advance(500);
  page.api.submitAnswer(1);
  await flush();
  const answer = page.requests.find((r) => r.url === "/api/answer");
  assert.deepEqual(
    { round: answer.body.roundIndex, gen: answer.body.matchGeneration, protocol: answer.body.protocol },
    { round: 0, gen: 1, protocol: 2 }
  );
  assert.equal(answer.headers["X-Aegis-Token"], TOKEN);
  page.api.submitAnswer(2);
  await flush();
  assert.equal(page.requests.filter((r) => r.url === "/api/answer").length, 1, "one pick per round");
  page.setSnapshot(snapshot({ status: "QUESTION", currentQuestionIndex: 1, remainingMs: 15000, question: QUESTION }));
  await page.advance(500);
  gate.resolve({ status: 409, body: { ok: false, reason: "time_up", error: "Too late" } });
  await flush();
  assert.equal(page.state.error, "");
  assert.equal(page.state.localPick, null);
  assert.doesNotMatch(page.app.innerHTML, /Too late/);
});

test("a rejected answer in the same round unlocks the tiles with the reason", async () => {
  const page = await joinedPage(
    snapshot({ status: "QUESTION", remainingMs: 15000, question: QUESTION }),
    { "/api/answer": () => ({ status: 409, body: { ok: false, reason: "time_up", error: "Time is up." } }) }
  );
  await page.advance(500);
  await page.api.submitAnswer(0);
  await flush();
  assert.equal(page.state.localPick, null);
  assert.match(page.app.innerHTML, /Time is up\./);
});

test("rank ties follow the shared fixture without host ranks", () => {
  const page = loadPage({ handler: routes({ "/api/probe": () => probeOk() }) });
  const players = RANK_FIXTURE.players.map((p) => player(p.uid, p));
  const snap = page.api.sanitizeSnapshot(snapshot({ status: "FINISHED", players }), "a", CODE);
  assert.deepEqual(plain(page.api.standings(snap.players).map((p) => p.uid)), RANK_FIXTURE.expectedOrder);
});

test("the host's published ranks decide the podium and movement", async () => {
  // Host order differs from the local fallback on purpose: the page must follow the host.
  const hostOrder = ["p1", "a", "p2", "zz", "b1", "b2", "z2"];
  const prev = { p1: 3, a: 1, p2: 2, zz: 4, b1: 5, b2: 6, z2: 7 };
  const players = RANK_FIXTURE.players.map((p) =>
    player(p.uid, { ...p, rank: hostOrder.indexOf(p.uid) + 1, prevRank: prev[p.uid] })
  );
  players.push(player(ME, { displayName: "Me", rank: 8, prevRank: 8 }));
  const page = await joinedPage(snapshot({ status: "FINISHED", players }));
  await page.advance(500);
  const snap = page.state.snapshot;
  assert.deepEqual(plain(page.api.standings(snap.players).map((p) => p.uid)), [...hostOrder, ME]);
  const moves = page.api.rankMoves(snap.players);
  assert.equal(moves.get("p1"), 2);
  assert.equal(moves.get("a"), -1);
  assert.match(page.app.innerHTML, /id="podiumWinner">Émile</);

  // A rank list that isn't a permutation is ignored in favour of the shared tie policy.
  const broken = players.map((p) => ({ ...p, rank: 1 }));
  const fallback = page.api.sanitizeSnapshot(snapshot({ status: "FINISHED", players: broken }), ME, CODE);
  assert.deepEqual(
    plain(page.api.standings(fallback.players).filter((p) => p.uid !== ME).map((p) => p.uid)),
    RANK_FIXTURE.expectedOrder
  );
});

test("the reveal pill counts against the active roster", async () => {
  const page = await joinedPage(snapshot({
    status: "REVEAL",
    question: { ...QUESTION, correctIndex: 0 },
    voteCounts: [1, 0, 0, 0],
    activeCount: 2,
    answeredCount: 1,
    players: [
      player(ME, { lastRoundIndex: 0, lastAnswerIndex: 0, lastAnswerCorrect: true, lastRoundPoints: 900, score: 900 }),
      player("other"),
      player("gone", { connected: false })
    ]
  }));
  await page.advance(500);
  assert.match(page.app.innerHTML, /<span class="pill teal">1\/2<\/span>/);
});

test("oversized responses are treated as unreadable", async () => {
  const page = loadPage({
    handler: routes({ "/api/probe": () => ({ status: 200, raw: JSON.stringify({ ok: true, pad: "x".repeat(140000) }) }) })
  });
  await flush();
  assert.equal(page.state.probe.kind, "unavailable");
});

// Streak cues are per player: this page plays only its own player's streak, at the reveal.
// Hero voice lines stay on the Host.
const revealSnap = (round, me, extra = {}) => snapshot({
  status: "REVEAL",
  currentQuestionIndex: round,
  question: { ...QUESTION, correctIndex: 0 },
  voteCounts: [1, 0, 0, 0],
  players: [
    player(ME, { lastRoundIndex: round, lastAnswerIndex: 0, ...me }),
    player("other", { streak: 5, lastRoundIndex: round, lastAnswerIndex: 0, lastAnswerCorrect: true })
  ],
  ...extra
});
const questionSnap = (round, extra = {}) => snapshot({ status: "QUESTION", currentQuestionIndex: round, remainingMs: 15000, question: QUESTION, ...extra });
const cues = (played) => played.filter((src) => src.startsWith("/announcer/"));

test("the page plays its own player's streak cue once, on entering the reveal", async () => {
  const played = [];
  const page = await joinedPage(questionSnap(1), {}, { played });
  await page.advance(500);
  page.setSnapshot(revealSnap(1, { streak: 2, lastAnswerCorrect: true }));
  await page.advance(500);
  await page.advance(500);
  assert.deepEqual(cues(played), ["/announcer/double_kill.mp3"], "once per reveal, and not the other player's streak");

  page.setSnapshot(questionSnap(2));
  await page.advance(500);
  page.setSnapshot(revealSnap(2, { streak: 3, lastAnswerCorrect: true }));
  await page.advance(500);
  assert.deepEqual(cues(played), ["/announcer/double_kill.mp3", "/announcer/triple_kill_killing_spree.mp3"]);

  // A wrong answer, or a streak under 2, plays nothing.
  page.setSnapshot(questionSnap(3));
  await page.advance(500);
  page.setSnapshot(revealSnap(3, { streak: 0, lastAnswerCorrect: false, lastStreakBroken: true }));
  await page.advance(500);
  page.setSnapshot(questionSnap(4));
  await page.advance(500);
  page.setSnapshot(revealSnap(4, { streak: 1, lastAnswerCorrect: true }));
  await page.advance(500);
  assert.equal(cues(played).length, 2);
});

test("no streak cue in a silent match or for a page that arrives mid-reveal", async () => {
  const played = [];
  const silent = await joinedPage(questionSnap(1, { soundOn: false }), {}, { played });
  await silent.advance(500);
  silent.setSnapshot(revealSnap(1, { streak: 2, lastAnswerCorrect: true }, { soundOn: false }));
  await silent.advance(500);
  assert.equal(silent.state.snapshot.soundOn, false);
  assert.deepEqual(cues(played), []);

  const late = await joinedPage(revealSnap(1, { streak: 2, lastAnswerCorrect: true }), {}, { played });
  await late.advance(500);
  assert.equal(late.state.snapshot.status, "REVEAL");
  assert.deepEqual(cues(played), []);
});

test("soundOn is optional for older hosts but must be a boolean", () => {
  const page = loadPage({ handler: () => ({ status: 404, body: {} }) });
  assert.equal(page.api.sanitizeSnapshot(snapshot(), ME, CODE).soundOn, true);
  assert.equal(page.api.sanitizeSnapshot(snapshot({ soundOn: false }), ME, CODE).soundOn, false);
  assert.equal(page.api.sanitizeSnapshot(snapshot({ soundOn: "false" }), ME, CODE), null);
});
