const fs = require('fs');
const path = require('path');
const { initializeTestEnvironment, assertSucceeds } = require('@firebase/rules-unit-testing');
const { doc, setDoc, getDoc, serverTimestamp } = require('firebase/firestore');

const RULES = process.env.RULES || path.join(__dirname, '..', 'firestore.moderation.rules');
let env;
const google = (email) => ({ email, email_verified: true, firebase: { sign_in_provider: 'google.com' } });
const A = 'cxVHJ2HhgvWtCGSNs26zMHNaNgF2';
const B = 'lYXWfBNpL3fBa7Y73P4RbL6Nc8N2';
const ID = `${A}_${B}`;

before(async () => {
  env = await initializeTestEnvironment({ projectId: 'demo-nexur', firestore: { rules: fs.readFileSync(RULES, 'utf8') } });
});
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  // Copia del documento real de producción (chat_status de dos cuentas).
  await env.withSecurityRulesDisabled(async (c) => {
    await setDoc(doc(c.firestore(), `chat_status/${ID}`), {
      participants: [A, B], requestedBy: '', requestStatus: 'ACCEPTED',
      participantPhotos: { [A]: 'https://x/a.jpg', [B]: 'https://x/b.jpg' },
      participantBusinessLogos: { [B]: 'https://x/logo.png' },
      participantNames: { [A]: 'Comprador', [B]: 'Dueño' },
      participantTitles: { [A]: 'Comprador', [B]: 'Dueño de tienda' },
      typingAt: { [A]: 0, [B]: 0 },
      lastMessageAt: 1796835734903,
      lastDeliveredAt: { [B]: 1796131748228, [A]: 1796835734903 },
      lastReadAt: { [B]: 1796131748228, [A]: 1796835734903 },
    });
  });
});

describe('chat_status: escrituras reales de la app', () => {
  const db = (uid) => env.authenticatedContext(uid, google(`${uid}@x.com`)).firestore();
  it('receptor confirma entregado/leído (merge)', async () => {
    await assertSucceeds(setDoc(doc(db(B), `chat_status/${ID}`),
      { participants: [A, B], lastDeliveredAt: { [B]: 1796836000000 }, lastReadAt: { [B]: 1796836000000 } }, { merge: true }));
  });
  it('"escribiendo" con hora del servidor (merge)', async () => {
    await assertSucceeds(setDoc(doc(db(B), `chat_status/${ID}`),
      { participants: [A, B], typingAt: { [B]: serverTimestamp() } }, { merge: true }));
  });
  it('emisor actualiza lastMessageAt y perfil (merge)', async () => {
    await assertSucceeds(setDoc(doc(db(A), `chat_status/${ID}`), {
      participants: [A, B], requestStatus: 'ACCEPTED', requestedBy: '', lastMessageAt: 1796836100000,
      typingAt: { [A]: 0 }, participantNames: { [A]: 'Comprador' }, participantTitles: { [A]: 'Comprador' },
      participantPhotos: { [A]: 'https://x/a2.jpg' },
    }, { merge: true }));
  });
  it('ambos leen el documento', async () => {
    await assertSucceeds(getDoc(doc(db(A), `chat_status/${ID}`)));
    await assertSucceeds(getDoc(doc(db(B), `chat_status/${ID}`)));
  });
});

// Documentos de producción con claves PLANAS heredadas ("lastReadAt.uid" como un solo campo):
// las reglas rechazan cualquier escritura hasta quitarlas. La app las borra con update(FieldPath, delete()).
describe('chat_status con claves heredadas', () => {
  const { updateDoc, deleteField, FieldPath } = require('firebase/firestore');
  const { assertFails } = require('@firebase/rules-unit-testing');
  const db = (uid) => env.authenticatedContext(uid, google(`${uid}@x.com`)).firestore();
  const C = 'LZp8FciWhGVExTwCAVSUJOf9Lqk2';
  const LID = `${C}_${B}`;
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), `chat_status/${LID}`), {
        participants: [C, B], requestStatus: 'ACCEPTED', requestedBy: '',
        [`lastReadAt.${C}`]: 1795806678014, [`lastDeliveredAt.${C}`]: 1795806678014,
        lastMessageAt: 1796355579109,
        lastDeliveredAt: { [C]: 1796264730302, [B]: 1796355579109 },
        lastReadAt: { [C]: 1796264730302, [B]: 1796355579109 },
      });
    });
  });
  it('con claves planas, el receptor NO puede confirmar entregado', async () => {
    await assertFails(setDoc(doc(db(C), `chat_status/${LID}`),
      { participants: [B, C].sort(), lastDeliveredAt: { [C]: 1796400000000 } }, { merge: true }));
  });
  it('un participante puede quitar las claves planas y luego confirmar', async () => {
    await assertSucceeds(updateDoc(doc(db(C), `chat_status/${LID}`),
      new FieldPath(`lastReadAt.${C}`), deleteField(), new FieldPath(`lastDeliveredAt.${C}`), deleteField()));
    await assertSucceeds(setDoc(doc(db(C), `chat_status/${LID}`),
      { participants: [B, C].sort(), lastDeliveredAt: { [C]: 1796400000000 } }, { merge: true }));
  });
});

describe('chat_status: completar lastMessageAt', () => {
  const db = (uid) => env.authenticatedContext(uid, google(`${uid}@x.com`)).firestore();
  it('un participante añade lastMessageAt a un documento que no lo tiene', async () => {
    const ID2 = `${A}_zzzzzzzzzzzzzzzzzzzzzzzzzzzz`;
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), `chat_status/${ID2}`), {
        participants: [A, 'zzzzzzzzzzzzzzzzzzzzzzzzzzzz'], lastDeliveredAt: { [A]: 1 }, lastReadAt: { [A]: 1 },
      });
    });
    await assertSucceeds(setDoc(doc(db(A), `chat_status/${ID2}`),
      { participants: [A, 'zzzzzzzzzzzzzzzzzzzzzzzzzzzz'], lastMessageAt: 1796836000000 }, { merge: true }));
  });
});
