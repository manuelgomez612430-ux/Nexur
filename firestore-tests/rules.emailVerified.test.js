// Propuesta: colaboradores y access_keys exigen correo verificado.
// Ejecutar: RULES=../firestore.moderation.rules.email-verified (lo hace el script test:email-verified).
const fs = require('fs');
const path = require('path');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, getDoc, setDoc, updateDoc, deleteDoc, collection, getDocs } = require('firebase/firestore');

const RULES = path.join(__dirname, '..', 'firestore.moderation.rules.email-verified');
let env;
const tok = (email, verified, provider = 'password') => ({ email, email_verified: verified, firebase: { sign_in_provider: provider } });

before(async () => {
  env = await initializeTestEnvironment({ projectId: 'demo-nexur-ev', firestore: { rules: fs.readFileSync(RULES, 'utf8') } });
});
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (c) => {
    const db = c.firestore();
    await setDoc(doc(db, 'users/owner1'), { name: 'Dueño' });
    await setDoc(doc(db, 'users/owner1/collaborators/collab@x.com'), { email: 'collab@x.com', status: 'ACTIVE', role: 'CAJERO', name: 'Colab' });
    await setDoc(doc(db, 'users/owner1/sales/s1'), { total: 10 });
    await setDoc(doc(db, 'access_keys/collab@x.com'), { ownerId: 'owner1', email: 'collab@x.com', role: 'CAJERO' });
  });
});

const verified = () => env.authenticatedContext('collab1', tok('collab@x.com', true)).firestore();
const google = () => env.authenticatedContext('collab1', tok('Collab@X.com', true, 'google.com')).firestore();
const unverified = () => env.authenticatedContext('collab1', tok('collab@x.com', false)).firestore();
const owner = () => env.authenticatedContext('owner1', tok('owner@x.com', false)).firestore();

describe('Propuesta: colaboradores con correo verificado', () => {
  it('el correo (aun verificado) ya no da acceso al negocio: el equipo es por cuenta', async () => {
    for (const c of [verified, google]) {
      await assertFails(getDoc(doc(c(), 'users/owner1/sales/s1')));
      await assertFails(updateDoc(doc(c(), 'users/owner1/collaborators/collab@x.com'), { name: 'Nuevo' }));
      // La clave vieja solo la ve el dueño del correo verificado (para limpiarla)
      await assertSucceeds(getDoc(doc(c(), 'access_keys/collab@x.com')));
    }
  });
  it('con el mismo correo SIN verificar no accede ni ve su clave', async () => {
    const c = unverified;
    await assertFails(getDoc(doc(c(), 'users/owner1/sales/s1')));
    await assertFails(setDoc(doc(c(), 'users/owner1/sales/hack'), { total: 1 }));
    await assertFails(updateDoc(doc(c(), 'users/owner1/collaborators/collab@x.com'), { name: 'Nuevo' }));
    await assertFails(getDoc(doc(c(), 'access_keys/collab@x.com')));
    await assertFails(deleteDoc(doc(c(), 'access_keys/collab@x.com')));
  });
  it('el dueño no necesita correo verificado para su propio negocio', async () => {
    await assertSucceeds(getDoc(doc(owner(), 'users/owner1/sales/s1')));
    await assertSucceeds(getDoc(doc(owner(), 'access_keys/collab@x.com')));
  });
});
