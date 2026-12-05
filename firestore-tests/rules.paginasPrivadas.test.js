// Reglas en espera: páginas de negocio en borrador privadas (firestore.moderation.rules.paginas-privadas).
// Se activan cuando la versión mínima de la app sea la que ya filtra por is_online.
const fs = require('fs');
const path = require('path');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, getDoc, setDoc, collection, query, where, getDocs, collectionGroup } = require('firebase/firestore');

const RULES = process.env.RULES || path.join(__dirname, '..', 'firestore.moderation.rules.paginas-privadas');
let env;
const pw = (email) => ({ email, firebase: { sign_in_provider: 'password' } });

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-nexur-paginas',
    firestore: { rules: fs.readFileSync(RULES, 'utf8') },
  });
});
after(async () => { await env.cleanup(); });

beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (c) => {
    const db = c.firestore();
    await setDoc(doc(db, 'users/owner1/settings/PRODUCTS'), { business_name: 'Tienda', business_type: 'PRODUCTS', is_online: true });
    await setDoc(doc(db, 'users/owner1/settings/HOTEL'), { business_name: 'Hotel borrador', business_type: 'HOTEL', is_online: false });
    await setDoc(doc(db, 'users/owner1/settings/LOANS'), { business_name: 'Financiera sin publicar', business_type: 'LOANS' });
    await setDoc(doc(db, 'users/owner1/team/collab1'), { uid: 'collab1', status: 'ACTIVE', businessTypes: ['HOTEL'], permissions: { 'hotel.frontdesk': true } });
  });
});

const ctx = {
  owner: () => env.authenticatedContext('owner1', pw('owner@x.com')).firestore(),
  collab: () => env.authenticatedContext('collab1', pw('collab@x.com')).firestore(),
  buyer: () => env.authenticatedContext('buyer1', pw('buyer@x.com')).firestore(),
  anon: () => env.authenticatedContext('anon1', { firebase: { sign_in_provider: 'anonymous' } }).firestore(),
  unauth: () => env.unauthenticatedContext().firestore(),
};

describe('Páginas de negocio: borradores privados', () => {
  it('cualquiera abre una página publicada', async () => {
    for (const c of [ctx.buyer, ctx.anon, ctx.unauth]) {
      await assertSucceeds(getDoc(doc(c(), 'users/owner1/settings/PRODUCTS')));
    }
  });

  it('nadie ajeno abre un borrador (is_online false o sin marcar)', async () => {
    for (const c of [ctx.buyer, ctx.anon, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'users/owner1/settings/HOTEL')));
      await assertFails(getDoc(doc(c(), 'users/owner1/settings/LOANS')));
    }
  });

  it('el dueño y su colaborador ven sus borradores', async () => {
    await assertSucceeds(getDoc(doc(ctx.owner(), 'users/owner1/settings/HOTEL')));
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/settings')));
    await assertSucceeds(getDoc(doc(ctx.collab(), 'users/owner1/settings/HOTEL')));
    await assertSucceeds(getDocs(collection(ctx.collab(), 'users/owner1/settings')));
  });

  it('una página que no existe se puede consultar (la app pregunta por páginas no creadas)', async () => {
    await assertSucceeds(getDoc(doc(ctx.buyer(), 'users/owner1/settings/business')));
  });

  it('un visitante lista solo las publicadas de un negocio', async () => {
    await assertFails(getDocs(collection(ctx.buyer(), 'users/owner1/settings')));
    const snap = await assertSucceeds(getDocs(query(collection(ctx.buyer(), 'users/owner1/settings'), where('is_online', '==', true))));
    if (snap.size !== 1) throw new Error(`esperaba 1 página publicada, llegaron ${snap.size}`);
  });

  it('Mercado y buscador: solo consultas de páginas publicadas', async () => {
    await assertFails(getDocs(collectionGroup(ctx.unauth(), 'settings')));
    await assertFails(getDocs(query(collectionGroup(ctx.buyer(), 'settings'), where('business_type', '==', 'HOTEL'))));
    await assertSucceeds(getDocs(query(collectionGroup(ctx.unauth(), 'settings'), where('is_online', '==', true))));
    await assertSucceeds(getDocs(query(collectionGroup(ctx.buyer(), 'settings'), where('is_online', '==', true), where('business_type', '==', 'HOTEL'))));
  });
});
