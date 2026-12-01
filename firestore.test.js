const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const HOST_UID = "host_user_001";
const PLAYER_UID = "player_user_002";
const OUTSIDER_UID = "outsider_user_003";
const ROOM_CODE = "K7M9P2";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validRoomPayload(hostUid = HOST_UID, code = ROOM_CODE, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    code,
    hostUid,
    hostName: "Juggernaut Host",
    hostParticipating: true,
    status: "LOBBY",
    roundCount: 10,
    timeLimitSec: 15,
    attributeFilter: "ALL",
    currentQuestionIndex: 0,
    questionIds: ["pudge_1", "axe_1", "invoker_1", "sniper_1", "lion_1"],
    matchSeed: 12345678,
    memberUids: [hostUid],
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validPlayerPayload(uid, roomCode = ROOM_CODE, hostUid = HOST_UID, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    uid,
    roomCode,
    hostUid,
    displayName: "PudgeEnjoyer",
    avatarKey: "STRENGTH",
    clientType: "ANDROID",
    score: 0,
    streak: 0,
    bestStreak: 0,
    correctCount: 0,
    lastRoundIndex: -1,
    lastAnswerIndex: -1,
    lastAnswerCorrect: false,
    lastRoundPoints: 0,
    joinedAt: now,
    updatedAt: now,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write rooms, players, or match history", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("rooms").doc(ROOM_CODE).get());
  await assertFails(unauthDb.collection("rooms").doc(ROOM_CODE).set(validRoomPayload()));
  await assertFails(
    unauthDb.collection("users").doc(HOST_UID).collection("matchHistory").get()
  );
});

test("Host can create valid room, advance phases, and cannot update after FINISHED", async () => {
  const hostDb = testEnv.authenticatedContext(HOST_UID).firestore();
  const roomRef = hostDb.collection("rooms").doc(ROOM_CODE);

  // Valid create matching AegisRepository.createRoom
  await assertSucceeds(roomRef.set(validRoomPayload()));

  // Ghost field rejected (Shadow Update / Create test)
  await assertFails(
    hostDb.collection("rooms").doc("X2Y3Z4").set(
      validRoomPayload(HOST_UID, "X2Y3Z4", { isAdmin: true })
    )
  );

  // Tampered future timestamp rejected
  await assertFails(
    hostDb.collection("rooms").doc("X2Y3Z5").set(
      validRoomPayload(HOST_UID, "X2Y3Z5", {
        createdAt: new Date(Date.now() + 60000),
      })
    )
  );

  // Host transitions room to QUESTION with phaseStartedAt
  await assertSucceeds(
    roomRef.update({
      status: "QUESTION",
      currentQuestionIndex: 0,
      phaseStartedAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Host transitions room to FINISHED
  await assertSucceeds(
    roomRef.update({
      status: "FINISHED",
      updatedAt: new Date(Date.now() - 300),
    })
  );

  // Terminal state locking: no updates permitted after FINISHED
  await assertFails(
    roomRef.update({
      status: "LOBBY",
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Android player can join LOBBY, submit answers monotonically, and cannot forge initial score", async () => {
  const hostDb = testEnv.authenticatedContext(HOST_UID).firestore();
  const playerDb = testEnv.authenticatedContext(PLAYER_UID).firestore();
  const outsiderDb = testEnv.authenticatedContext(OUTSIDER_UID).firestore();

  await assertSucceeds(hostDb.collection("rooms").doc(ROOM_CODE).set(validRoomPayload()));

  // Player appends only their own UID to memberUids
  await assertSucceeds(
    playerDb.collection("rooms").doc(ROOM_CODE).update({
      memberUids: [HOST_UID, PLAYER_UID],
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Player cannot modify host-only fields like status
  await assertFails(
    playerDb.collection("rooms").doc(ROOM_CODE).update({
      status: "QUESTION",
      updatedAt: new Date(Date.now() - 800),
    })
  );

  // Player cannot join with forged initial score
  await assertFails(
    playerDb
      .collection("rooms")
      .doc(ROOM_CODE)
      .collection("players")
      .doc(PLAYER_UID)
      .set(validPlayerPayload(PLAYER_UID, ROOM_CODE, HOST_UID, { score: 9000 }))
  );

  // Valid Android player creation
  const playerRef = playerDb
    .collection("rooms")
    .doc(ROOM_CODE)
    .collection("players")
    .doc(PLAYER_UID);
  await assertSucceeds(playerRef.set(validPlayerPayload(PLAYER_UID)));

  // Outsider cannot tamper with player's score
  await assertFails(
    outsiderDb
      .collection("rooms")
      .doc(ROOM_CODE)
      .collection("players")
      .doc(PLAYER_UID)
      .update({
        score: 5000,
        lastRoundIndex: 0,
        updatedAt: new Date(Date.now() - 500),
      })
  );

  // Valid round 0 answer submission
  await assertSucceeds(
    playerRef.update({
      score: 920,
      streak: 1,
      bestStreak: 1,
      correctCount: 1,
      lastRoundIndex: 0,
      lastAnswerIndex: 2,
      lastAnswerCorrect: true,
      lastRoundPoints: 920,
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Re-submitting same round index (0 -> 0) is rejected by monotonic guard
  await assertFails(
    playerRef.update({
      score: 1840,
      streak: 2,
      bestStreak: 2,
      correctCount: 2,
      lastRoundIndex: 0,
      lastAnswerIndex: 2,
      lastAnswerCorrect: true,
      lastRoundPoints: 920,
      updatedAt: new Date(Date.now() - 300),
    })
  );
});

test("Host can bridge local Wi-Fi WEB browser player while non-host cannot", async () => {
  const hostDb = testEnv.authenticatedContext(HOST_UID).firestore();
  const playerDb = testEnv.authenticatedContext(PLAYER_UID).firestore();
  const webId = "web_a1b2c3d4";

  await assertSucceeds(hostDb.collection("rooms").doc(ROOM_CODE).set(validRoomPayload()));

  // Non-host cannot spoof a WEB player
  await assertFails(
    playerDb
      .collection("rooms")
      .doc(ROOM_CODE)
      .collection("players")
      .doc(webId)
      .set(validPlayerPayload(webId, ROOM_CODE, HOST_UID, { clientType: "WEB" }))
  );

  // Host creates and updates bridged WEB player
  const webPlayerRef = hostDb
    .collection("rooms")
    .doc(ROOM_CODE)
    .collection("players")
    .doc(webId);
  await assertSucceeds(
    webPlayerRef.set(validPlayerPayload(webId, ROOM_CODE, HOST_UID, { clientType: "WEB" }))
  );

  await assertSucceeds(
    webPlayerRef.update({
      score: 850,
      streak: 1,
      bestStreak: 1,
      correctCount: 1,
      lastRoundIndex: 0,
      lastAnswerIndex: 1,
      lastAnswerCorrect: true,
      lastRoundPoints: 850,
      updatedAt: new Date(Date.now() - 200),
    })
  );
});

test("Aligned client list queries succeed and unfiltered rooms list fails", async () => {
  const hostDb = testEnv.authenticatedContext(HOST_UID).firestore();
  await assertSucceeds(hostDb.collection("rooms").doc(ROOM_CODE).set(validRoomPayload()));
  await assertSucceeds(
    hostDb
      .collection("rooms")
      .doc(ROOM_CODE)
      .collection("players")
      .doc(HOST_UID)
      .set(validPlayerPayload(HOST_UID))
  );

  // Matches AegisRepository.observeMyRooms
  await assertSucceeds(
    hostDb.collection("rooms").where("memberUids", "array-contains", HOST_UID).get()
  );

  // Unfiltered rooms list MUST fail
  await assertFails(hostDb.collection("rooms").get());

  // Matches AegisRepository.observePlayers
  await assertSucceeds(
    hostDb
      .collection("rooms")
      .doc(ROOM_CODE)
      .collection("players")
      .where("roomCode", "==", ROOM_CODE)
      .get()
  );
});

test("Personal matchHistory is strictly private to owner and immutable", async () => {
  const hostDb = testEnv.authenticatedContext(HOST_UID).firestore();
  const outsiderDb = testEnv.authenticatedContext(OUTSIDER_UID).firestore();
  const historyRef = hostDb
    .collection("users")
    .doc(HOST_UID)
    .collection("matchHistory")
    .doc(ROOM_CODE);

  await assertSucceeds(
    historyRef.set({
      roomCode: ROOM_CODE,
      rank: 1,
      totalPlayers: 4,
      score: 8450,
      correctCount: 9,
      totalRounds: 10,
      bestStreak: 6,
      attributeFilter: "ALL",
      playedAt: new Date(Date.now() - 1000),
    })
  );

  // Owner can list and read their own history
  await assertSucceeds(
    hostDb.collection("users").doc(HOST_UID).collection("matchHistory").get()
  );

  // Outsider cannot read or write host's history
  await assertFails(
    outsiderDb.collection("users").doc(HOST_UID).collection("matchHistory").get()
  );
  await assertFails(
    outsiderDb
      .collection("users")
      .doc(HOST_UID)
      .collection("matchHistory")
      .doc("HACK99")
      .set({
        roomCode: "HACK99",
        rank: 1,
        totalPlayers: 1,
        score: 9999,
        correctCount: 10,
        totalRounds: 10,
        bestStreak: 10,
        attributeFilter: "ALL",
        playedAt: new Date(Date.now() - 500),
      })
  );

  // Match history records are immutable (no updates)
  await assertFails(historyRef.update({ score: 99999 }));
});
