// Chat del negocio: business_inbox/{dueño}/threads/{cliente}(/messages/{id}).
// npm --prefix firestore-tests run test:business-chat (con el emulador de Firestore).
const fs = require('fs');
const path = require('path');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, setDoc, getDoc, getDocs, updateDoc, deleteDoc, collection, query, orderBy } = require('firebase/firestore');

const RULES = process.env.RULES || path.join(__dirname, '..', 'firestore.moderation.rules');
let env;
const google = (email) => ({ email, email_verified: true, firebase: { sign_in_provider: 'google.com' } });
const OWNER = 'owner1';
const AGENT = 'agent1';      // colaborador con chat.business
const CASHIER = 'cashier1';  // colaborador SIN chat.business
const CUSTOMER = 'cust1';
const STRANGER = 'other1';
const T = `business_inbox/${OWNER}/threads/${CUSTOMER}`;
const db = (uid) => env.authenticatedContext(uid, google(`${uid}@x.com`)).firestore();

const msg = (over = {}) => ({
  id: 'm1', side: 'CUSTOMER', senderUid: CUSTOMER, senderName: 'Ana', message: 'Hola, ¿tienen stock?',
  messageType: 'TEXT', timestamp: 1797000000000, chatId: `biz_${OWNER}_${CUSTOMER}`, ...over,
});

before(async () => {
  env = await initializeTestEnvironment({ projectId: 'demo-nexur', firestore: { rules: fs.readFileSync(RULES, 'utf8') } });
});
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (c) => {
    const f = c.firestore();
    await setDoc(doc(f, `users/${OWNER}/team/${AGENT}`), { status: 'ACTIVE', permissions: { 'chat.business': true, 'products.sell': true } });
    await setDoc(doc(f, `users/${OWNER}/team/${CASHIER}`), { status: 'ACTIVE', permissions: { cash: true } });
    await setDoc(doc(f, T), {
      ownerUid: OWNER, customerUid: CUSTOMER, customerName: 'Ana', status: 'OPEN', lastMessageAt: 1797000000000,
      unreadForBusiness: 2, unreadForCustomer: 1, assignedTo: '', assignedName: '', businessReadAt: 0, customerReadAt: 0,
    });
    await setDoc(doc(f, `${T}/messages/m0`), msg({ id: 'm0' }));
    // El negocio está publicado en el Mercado (ficha que arma el servidor).
    await setDoc(doc(f, `marketplace_stores/${OWNER}_PRODUCTS`), { ownerUid: OWNER, businessType: 'PRODUCTS' });
  });
});

describe('business_inbox: lectura', () => {
  it('dueño, colaborador con permiso y el propio cliente leen', async () => {
    await assertSucceeds(getDoc(doc(db(OWNER), T)));
    await assertSucceeds(getDoc(doc(db(AGENT), T)));
    await assertSucceeds(getDoc(doc(db(CUSTOMER), T)));
    await assertSucceeds(getDocs(query(collection(db(AGENT), `business_inbox/${OWNER}/threads`), orderBy('lastMessageAt', 'desc'))));
    await assertSucceeds(getDocs(collection(db(CUSTOMER), `${T}/messages`)));
  });
  it('colaborador sin permiso y extraños no leen', async () => {
    await assertFails(getDoc(doc(db(CASHIER), T)));
    await assertFails(getDoc(doc(db(STRANGER), T)));
    await assertFails(getDocs(collection(db(CASHIER), `business_inbox/${OWNER}/threads`)));
    await assertFails(getDocs(collection(db(STRANGER), `${T}/messages`)));
  });
  it('colaborador suspendido pierde el acceso al instante', async () => {
    await env.withSecurityRulesDisabled((c) => setDoc(doc(c.firestore(), `users/${OWNER}/team/${AGENT}`), { status: 'SUSPENDED', permissions: { 'chat.business': true } }));
    await assertFails(getDoc(doc(db(AGENT), T)));
  });
});

describe('business_inbox: mensajes', () => {
  it('el cliente escribe en SU conversación', async () => {
    await assertSucceeds(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg()));
  });
  it('el cliente no escribe como negocio ni en la conversación de otro', async () => {
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg({ side: 'BUSINESS' })));
    await assertFails(setDoc(doc(db(STRANGER), `${T}/messages/m1`), msg({ senderUid: STRANGER })));
  });
  it('cliente bloqueado por el dueño no escribe', async () => {
    await env.withSecurityRulesDisabled((c) => setDoc(doc(c.firestore(), `users/${OWNER}/blocked_users/${CUSTOMER}`), { at: 1 }));
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg()));
  });
  it('dueño y colaborador con permiso responden como negocio', async () => {
    await assertSucceeds(setDoc(doc(db(OWNER), `${T}/messages/r1`), msg({ id: 'r1', side: 'BUSINESS', senderUid: OWNER, senderName: 'Manuel' })));
    await assertSucceeds(setDoc(doc(db(AGENT), `${T}/messages/r2`), msg({ id: 'r2', side: 'BUSINESS', senderUid: AGENT, senderName: 'Luis', messageType: 'ORDER_ALERT', linkedOrderId: 'o1' })));
  });
  it('colaborador sin permiso no responde; nadie firma como otro', async () => {
    await assertFails(setDoc(doc(db(CASHIER), `${T}/messages/r1`), msg({ id: 'r1', side: 'BUSINESS', senderUid: CASHIER })));
    await assertFails(setDoc(doc(db(AGENT), `${T}/messages/r1`), msg({ id: 'r1', side: 'BUSINESS', senderUid: OWNER })));
  });
  it('rechaza campos desconocidos, tipos raros y textos largos', async () => {
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg({ hacked: true })));
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg({ messageType: 'REACTION' })));
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg({ message: 'x'.repeat(4001) })));
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m2`), msg()));
  });
  it('nadie edita ni borra mensajes', async () => {
    await assertFails(updateDoc(doc(db(CUSTOMER), `${T}/messages/m0`), { message: 'cambiado' }));
    await assertFails(deleteDoc(doc(db(OWNER), `${T}/messages/m0`)));
  });
  it('sin negocio publicado en el Mercado nadie escribe en el chat del negocio', async () => {
    await env.withSecurityRulesDisabled((c) => deleteDoc(doc(c.firestore(), `marketplace_stores/${OWNER}_PRODUCTS`)));
    await assertFails(setDoc(doc(db(OWNER), `${T}/messages/r1`), msg({ id: 'r1', side: 'BUSINESS', senderUid: OWNER, senderName: 'Manuel' })));
    await assertFails(setDoc(doc(db(AGENT), `${T}/messages/r2`), msg({ id: 'r2', side: 'BUSINESS', senderUid: AGENT, senderName: 'Luis' })));
    await assertFails(setDoc(doc(db(CUSTOMER), `${T}/messages/m1`), msg()));
  });
  it('vale cualquier sistema publicado (por ejemplo, solo préstamos)', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await deleteDoc(doc(c.firestore(), `marketplace_stores/${OWNER}_PRODUCTS`));
      await setDoc(doc(c.firestore(), `marketplace_stores/${OWNER}_LOANS`), { ownerUid: OWNER, businessType: 'LOANS' });
    });
    await assertSucceeds(setDoc(doc(db(OWNER), `${T}/messages/r1`), msg({ id: 'r1', side: 'BUSINESS', senderUid: OWNER, senderName: 'Manuel' })));
  });
  it('el dueño no se escribe a sí mismo como cliente', async () => {
    const own = `business_inbox/${OWNER}/threads/${OWNER}/messages/x1`;
    await assertFails(setDoc(doc(db(OWNER), own), msg({ id: 'x1', senderUid: OWNER })));
  });
});

describe('business_inbox: conversación', () => {
  it('el equipo marca leído, se asigna y termina', async () => {
    await assertSucceeds(updateDoc(doc(db(AGENT), T), { businessReadAt: 1797000000500, businessReadBy: AGENT, unreadForBusiness: 0 }));
    await assertSucceeds(updateDoc(doc(db(AGENT), T), { assignedTo: AGENT, assignedName: 'Luis' }));
    await assertSucceeds(updateDoc(doc(db(OWNER), T), { status: 'DONE' }));
  });
  it('el equipo no toca otros campos ni firma la lectura de otro', async () => {
    await assertFails(updateDoc(doc(db(AGENT), T), { customerName: 'Otro' }));
    await assertFails(updateDoc(doc(db(AGENT), T), { status: 'ARCHIVED' }));
    await assertFails(updateDoc(doc(db(AGENT), T), { businessReadAt: 1, businessReadBy: OWNER, unreadForBusiness: 0 }));
    await assertFails(updateDoc(doc(db(CASHIER), T), { status: 'DONE' }));
  });
  it('el cliente solo marca su lectura', async () => {
    await assertSucceeds(updateDoc(doc(db(CUSTOMER), T), { customerReadAt: 1797000000900, unreadForCustomer: 0 }));
    await assertFails(updateDoc(doc(db(CUSTOMER), T), { status: 'DONE' }));
    await assertFails(updateDoc(doc(db(CUSTOMER), T), { unreadForBusiness: 0 }));
  });
  it('nadie crea ni borra conversaciones (las arma el servidor)', async () => {
    await assertFails(setDoc(doc(db(CUSTOMER), `business_inbox/${OWNER}/threads/${STRANGER}`), { ownerUid: OWNER }));
    await assertFails(setDoc(doc(db(STRANGER), `business_inbox/${OWNER}/threads/${STRANGER}`), { ownerUid: OWNER }));
    await assertFails(deleteDoc(doc(db(OWNER), T)));
  });
});
