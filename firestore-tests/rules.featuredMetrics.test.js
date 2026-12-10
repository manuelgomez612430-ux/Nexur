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

describe('destacados pagados: lectura del dueño y contadores del vendedor', () => {
  const owner = () => env.authenticatedContext('owner1', { firebase: { sign_in_provider: 'google.com' } }).firestore();
  const buyer = () => env.authenticatedContext('buyer1', { firebase: { sign_in_provider: 'google.com' } }).firestore();

  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'featured_campaigns/PRODUCT_owner1_inventory_p1'), { ownerUid: 'owner1', isFeatured: true });
      await setDoc(doc(db, 'featured_metrics/PRODUCT_owner1_inventory_p1'), { impressionsCount: 3, clicksCount: 1 });
      await setDoc(doc(db, 'marketplace_products/owner1_inventory_p1'), { ownerUid: 'owner1', active: true });
      await setDoc(doc(db, 'marketplace_stores/owner1_PRODUCTS'), { ownerUid: 'owner1' });
      await setDoc(doc(db, 'product_metrics/owner1_inventory_p1'), { viewsCount: 4, clicksCount: 0 });
      await setDoc(doc(db, 'store_metrics/owner1_PRODUCTS/days/20261210'), { pageVisits: 2 });
      await setDoc(doc(db, 'featured_intents/i1'), { uid: 'owner1' });
    });
  });

  it('el dueño lee las métricas de su destacado; otro comprador no', async () => {
    await assertSucceeds(getDoc(doc(owner(), 'featured_metrics/PRODUCT_owner1_inventory_p1')));
    await assertFails(getDoc(doc(buyer(), 'featured_metrics/PRODUCT_owner1_inventory_p1')));
  });

  it('nadie escribe campañas, intentos ni tokens desde la app', async () => {
    await assertFails(setDoc(doc(owner(), 'featured_campaigns/PRODUCT_owner1_inventory_p1'), { ownerUid: 'owner1', isFeatured: true, featuredUntil: new Date() }));
    await assertFails(setDoc(doc(owner(), 'featured_campaigns/nuevo'), { ownerUid: 'owner1', isFeatured: true }));
    await assertFails(getDoc(doc(owner(), 'featured_intents/i1')));
    await assertFails(setDoc(doc(owner(), 'featured_purchase_tokens/t1'), { uid: 'owner1' }));
  });

  it('product_metrics: +1 a vistas o clics; lectura solo del dueño', async () => {
    await assertSucceeds(setDoc(doc(buyer(), 'product_metrics/owner1_inventory_p1'), { viewsCount: increment(1) }, { merge: true }));
    await assertSucceeds(setDoc(doc(buyer(), 'product_metrics/owner1_inventory_p1'), { clicksCount: increment(1) }, { merge: true }));
    await assertFails(setDoc(doc(buyer(), 'product_metrics/owner1_inventory_p1'), { viewsCount: increment(5) }, { merge: true }));
    await assertFails(setDoc(doc(buyer(), 'product_metrics/owner1_inventory_p1'), { viewsCount: increment(1), clicksCount: increment(1) }, { merge: true }));
    await assertFails(setDoc(doc(buyer(), 'product_metrics/owner1_inventory_p1'), { hacked: 1 }, { merge: true }));
    await assertFails(setDoc(doc(buyer(), 'product_metrics/noexiste'), { viewsCount: increment(1) }, { merge: true }));
    await assertFails(setDoc(doc(unauth(), 'product_metrics/owner1_inventory_p1'), { viewsCount: increment(1) }, { merge: true }));
    await assertSucceeds(getDoc(doc(owner(), 'product_metrics/owner1_inventory_p1')));
    await assertFails(getDoc(doc(buyer(), 'product_metrics/owner1_inventory_p1')));
  });

  it('store_metrics por día: +1 a un contador; lectura solo del dueño', async () => {
    const day = (d) => doc(buyer(), `store_metrics/owner1_PRODUCTS/days/${d}`);
    await assertSucceeds(setDoc(day('20261210'), { pageVisits: increment(1) }, { merge: true }));
    await assertSucceeds(setDoc(day('20261211'), { productViews: increment(1) }, { merge: true }));
    await assertSucceeds(setDoc(day('20261211'), { productClicks: increment(1) }, { merge: true }));
    await assertFails(setDoc(day('20261211'), { pageVisits: increment(2) }, { merge: true }));
    await assertFails(setDoc(day('20261212'), { pageVisits: increment(1), productViews: increment(1) }, { merge: true }));
    await assertFails(setDoc(day('hoy'), { pageVisits: increment(1) }, { merge: true }));
    await assertFails(setDoc(doc(buyer(), 'store_metrics/otro_PRODUCTS/days/20261210'), { pageVisits: increment(1) }, { merge: true }));
    await assertSucceeds(getDoc(doc(owner(), 'store_metrics/owner1_PRODUCTS/days/20261210')));
    await assertFails(getDoc(doc(buyer(), 'store_metrics/owner1_PRODUCTS/days/20261210')));
  });
});
