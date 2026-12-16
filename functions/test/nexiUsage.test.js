"use strict";

const test = require("node:test");
const assert = require("node:assert");
const { sanitizeCounters, sanitizeActionTypes, sanitizeDay, mergeMax, summarize } = require("../nexiUsage");

test("contadores saneados y con tope", () => {
  assert.deepEqual(sanitizeCounters({ aiQueries: 3.7, localAnswers: -2, actionsDone: "9", paidTasks: 1e9, extra: 5 }), {
    aiQueries: 3, localAnswers: 0, actionsDone: 9, actionsUndone: 0, paidTasks: 5000,
  });
  assert.deepEqual(sanitizeActionTypes({ QUICK_SALE: 2, "bad-key": 3, CLOSE_CASH: 0 }), { QUICK_SALE: 2 });
  assert.equal(sanitizeDay("2026-12-16"), "2026-12-16");
  assert.equal(sanitizeDay("16/12/2026"), null);
});

test("reintentos no duplican: se queda el mayor", () => {
  assert.deepEqual(mergeMax({ aiQueries: 5, localAnswers: 2 }, { aiQueries: 3, localAnswers: 4 }), { aiQueries: 5, localAnswers: 4 });
});

test("resumen del panel", () => {
  const s = summarize([
    { uid: "a", day: "2026-12-15", aiQueries: 2, actionsDone: 1, actionTypes: { QUICK_SALE: 1 } },
    { uid: "a", day: "2026-12-16", aiQueries: 3, actionTypes: { QUICK_SALE: 2, CLOSE_CASH: 1 } },
    { uid: "b", day: "2026-12-16", localAnswers: 4 },
  ]);
  assert.equal(s.activeUsers, 2);
  assert.equal(s.totals.aiQueries, 5);
  assert.equal(s.byDay["2026-12-16"].localAnswers, 4);
  assert.deepEqual(s.topActions[0], { type: "QUICK_SALE", count: 3 });
});
