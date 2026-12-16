const test = require("node:test");
const assert = require("node:assert/strict");
const { sendAnnouncementPush } = require("../announcementPush");

/** Firestore mínimo en memoria: users (con devices), settings y el documento del comunicado. */
function fakeDb({ users, settingsOwners = [], announcement = {} }) {
  const annState = { ...announcement };
  const ref = {
    update: async (patch) => Object.assign(annState, patch),
  };
  const userDocs = users.map((u) => ({
    id: u.id,
    data: () => u.data || {},
    ref: {
      collection: () => ({
        get: async () => ({ docs: (u.tokens || []).map((t, i) => ({ id: `d${i}`, data: () => ({ token: t }) })) }),
      }),
    },
  }));
  let queries = 0;
  const db = {
    annState,
    ref,
    queries: () => queries,
    runTransaction: async (fn) =>
      fn({
        get: async () => ({ exists: true, data: () => ({ ...annState }) }),
        update: (_r, patch) => Object.assign(annState, patch),
      }),
    collectionGroup: () => ({
      select: () => ({
        get: async () => ({
          forEach: (cb) => settingsOwners.forEach((uid) => cb({ ref: { path: `users/${uid}/settings/main` } })),
        }),
      }),
    }),
    collection: () => {
      const build = (startIdx, limit) => ({
        orderBy: () => build(startIdx, limit),
        limit: (n) => build(startIdx, n),
        startAfter: (doc) => build(userDocs.indexOf(doc) + 1, limit),
        get: async () => {
          queries += 1;
          const docs = userDocs.slice(startIdx, startIdx + limit);
          return { empty: docs.length === 0, docs };
        },
      });
      return build(0, 400);
    },
  };
  return db;
}

function run(db, data, sent) {
  return sendAnnouncementPush({
    db,
    messaging: {
      sendEachForMulticast: async (msg) => {
        sent.push(msg.tokens);
        return { successCount: msg.tokens.length };
      },
    },
    ref: db.ref,
    data,
    msgId: "m1",
    serverTimestamp: () => "TS",
    isUserInactive: (d) => d.is_banned === true,
    collectTokens: (devices, legacy) => [...devices.map((d) => d.token), ...(legacy ? [legacy] : [])],
    buildMessage: (tokens) => ({ tokens }),
  });
}

test("envía por páginas, sin tokens repetidos ni usuarios bloqueados", async () => {
  const users = [];
  for (let i = 0; i < 850; i++) users.push({ id: `u${String(i).padStart(4, "0")}`, tokens: [`t${i}`] });
  users.push({ id: "z1", tokens: ["t1"] }); // token repetido en otra cuenta
  users.push({ id: "z2", tokens: ["tb"], data: { is_banned: true } });
  const db = fakeDb({ users });
  const sent = [];
  const r = await run(db, { sendPush: true, content: "Hola" }, sent);
  assert.equal(r.sentCount, 850);
  assert.equal(r.targetCount, 850);
  assert.ok(sent.length >= 3, "un envío por página");
  assert.ok(!sent.flat().includes("tb"));
  assert.equal(db.annState.pushProcessedAt, "TS");
});

test("un segundo evento del mismo comunicado no vuelve a enviar", async () => {
  const db = fakeDb({ users: [{ id: "a", tokens: ["x"] }], announcement: { pushStartedAt: "antes" } });
  const sent = [];
  const r = await run(db, { sendPush: true, content: "Hola" }, sent);
  assert.equal(r.skipped, "ALREADY_SENT");
  assert.equal(sent.length, 0);
});

test("STORE_OWNERS solo llega a dueños de negocio", async () => {
  const db = fakeDb({
    users: [
      { id: "a", tokens: ["ta"] },
      { id: "b", tokens: ["tb"] },
    ],
    settingsOwners: ["b"],
  });
  const sent = [];
  await run(db, { sendPush: true, content: "Hola", audience: "STORE_OWNERS" }, sent);
  assert.deepEqual(sent.flat(), ["tb"]);
});

test("sin push o sin texto no hace nada", async () => {
  const db = fakeDb({ users: [{ id: "a", tokens: ["ta"] }] });
  const sent = [];
  assert.equal((await run(db, { sendPush: false, content: "x" }, sent)).skipped, "NO_PUSH");
  assert.equal((await run(db, { sendPush: true, content: "  " }, sent)).skipped, "EMPTY");
  assert.equal(sent.length, 0);
});
