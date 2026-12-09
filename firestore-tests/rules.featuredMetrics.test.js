// Métricas de Destacados: los compradores solo suman +1 a vistas o clics de una campaña existente.
const fs = require('fs');
const path = require('path');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, getDoc, setDoc, updateDoc, increment } = require('firebase/firestore');

const RULES = process.env.RULES || path.join(__dirname, '..', 'firestore.moderation.rules');
let env;

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-nexur-featured',
    firestore: { rules: fs.readFileSync(RULES, 'utf8') },
  });
});
after(async () => { await env.cleanup(); });

beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (c) => {
    const db = c.firestore();
    await setDoc(doc(db, 'featured_campaigns/c1'), { isFeatured: true, plan: 'week' });
    await setDoc(doc(db, 'featured_campaigns/c2'), { isFeatured: true, plan: 'week' });
    await setDoc(doc(db, 'featured_metrics/c2'), { impressionsCount: 5, clicksCount: 2 });
  });
});

const anon = () => env.authenticatedContext('anon1', { firebase: { sign_in_provider: 'anonymous' } }).firestore();
const unauth = () => env.unauthenticatedContext().firestore();

describe('featured_metrics', () => {
  it('create: primera vista de una campaña nueva', async () => {
    await assertSucceeds(setDoc(doc(anon(), 'featured_metrics/c1'), { impressionsCount: increment(1) }, { merge: true }));
  });
  it('create: primer clic', async () => {
    await assertSucceeds(setDoc(doc(anon(), 'featured_metrics/c1'), { clicksCount: increment(1) }, { merge: true }));
  });
  it('create: no acepta 5 de golpe ni ambos a la vez', async () => {
    await assertFails(setDoc(doc(anon(), 'featured_metrics/c1'), { impressionsCount: 5 }));
    await assertFails(setDoc(doc(anon(), 'featured_metrics/c1'), { impressionsCount: 1, clicksCount: 1 }));
  });
  it('create: no para campañas que no existen', async () => {
    await assertFails(setDoc(doc(anon(), 'featured_metrics/nope'), { impressionsCount: increment(1) }, { merge: true }));
  });
  it('update: +1 estricto', async () => {
    await assertSucceeds(setDoc(doc(anon(), 'featured_metrics/c2'), { impressionsCount: increment(1) }, { merge: true }));
    await assertSucceeds(updateDoc(doc(anon(), 'featured_metrics/c2'), { clicksCount: increment(1) }));
    await assertFails(updateDoc(doc(anon(), 'featured_metrics/c2'), { clicksCount: increment(3) }));
    await assertFails(updateDoc(doc(anon(), 'featured_metrics/c2'), { impressionsCount: 0 }));
    await assertFails(updateDoc(doc(anon(), 'featured_metrics/c2'), { hacked: true }));
  });
  it('sin sesión no escribe; nadie lee salvo superadmin', async () => {
    await assertFails(setDoc(doc(unauth(), 'featured_metrics/c1'), { impressionsCount: increment(1) }, { merge: true }));
    await assertFails(getDoc(doc(anon(), 'featured_metrics/c2')));
  });
  it('la campaña sigue siendo intocable', async () => {
    await assertFails(updateDoc(doc(anon(), 'featured_campaigns/c1'), { isFeatured: false }));
    await assertSucceeds(getDoc(doc(unauth(), 'featured_campaigns/c1')));
  });
});
