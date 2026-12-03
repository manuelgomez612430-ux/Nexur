const fs = require('fs');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, getDoc, setDoc, updateDoc, deleteDoc, collection, query, where, getDocs, collectionGroup, addDoc } = require('firebase/firestore');

const path = require('path');
const RULES = process.env.RULES || path.join(__dirname, '..', 'firestore.moderation.rules');
let env;
const pw = (email) => ({ email, firebase: { sign_in_provider: 'password' } });

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-nexur',
    firestore: { rules: fs.readFileSync(RULES, 'utf8') }, // host/puerto los pone 'firebase emulators:exec'
  });
});
after(async () => { await env.cleanup(); });

beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (c) => {
    const db = c.firestore();
    await setDoc(doc(db, 'admins/admin1'), { role: 'SUPER' });
    await setDoc(doc(db, 'users/owner1'), { name: 'Dueño', email: 'owner@x.com', phone: '999', dni: '123', is_verified: false });
    await setDoc(doc(db, 'users/owner1/profile/info'), { name: 'Dueño' });
    await setDoc(doc(db, 'users/owner1/settings/PRODUCTS'), { business_name: 'Tienda', is_verified: false });
    await setDoc(doc(db, 'users/owner1/collaborators/collab@x.com'), { email: 'collab@x.com', status: 'PENDING', role: 'RECEPCIONISTA', roles: ['RECEPCIONISTA'], permissions: { can_view_cash: false }, name: 'Colab' });
    await setDoc(doc(db, 'users/owner1/collaborators/revoked@x.com'), { email: 'revoked@x.com', status: 'REVOKED' });
    await setDoc(doc(db, 'users/owner1/sales/s1'), { total: 10 });
    await setDoc(doc(db, 'users/owner1/loan_clients/c1'), { dni: '555' });
    await setDoc(doc(db, 'users/owner1/inventory/p1'), { nombre: 'Prod', precioVenta: 5 });
    await setDoc(doc(db, 'users/owner1/booking_requests/b1'), { buyerId: 'buyer1', status: 'PENDING' });
    await setDoc(doc(db, 'access_keys/collab@x.com'), { ownerId: 'owner1', email: 'collab@x.com', role: 'RECEPCIONISTA' });
    await setDoc(doc(db, 'orders/o1'), { buyerId: 'buyer1', storeId: 'owner1', totalAmount: 20, items: [], status: 'PENDING', deliveryPersonId: '' });
    await setDoc(doc(db, 'orders/o1/messages/m1'), { senderId: 'buyer1', message: 'hola' });
    await setDoc(doc(db, 'direct_chats/c1'), { participants: ['buyer1', 'owner1'], lastMessage: 'x' });
    await setDoc(doc(db, 'direct_chats/SYSTEM_ANNOUNCEMENTS_CHAT/messages/a1'), { message: 'aviso' });
    await setDoc(doc(db, 'friend_requests/f1'), { fromUid: 'buyer1', toUid: 'owner1', status: 'PENDING' });
  });
});

const ctx = {
  owner: () => env.authenticatedContext('owner1', pw('owner@x.com')).firestore(),
  collab: () => env.authenticatedContext('collab1', pw('Collab@X.com')).firestore(),
  revoked: () => env.authenticatedContext('rev1', pw('revoked@x.com')).firestore(),
  buyer: () => env.authenticatedContext('buyer1', pw('buyer@x.com')).firestore(),
  evil: () => env.authenticatedContext('evil', pw('evil@x.com')).firestore(),
  anon: () => env.authenticatedContext('anon1', { firebase: { sign_in_provider: 'anonymous' } }).firestore(),
  unauth: () => env.unauthenticatedContext().firestore(),
  admin: () => env.authenticatedContext('admin1', pw('admin@x.com')).firestore(),
};

describe('C1 Datos privados del negocio', () => {
  it('dueño lee y escribe ventas', async () => {
    await assertSucceeds(getDoc(doc(ctx.owner(), 'users/owner1/sales/s1')));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/sales/s2'), { total: 1 }));
  });
  it('colaborador (email con mayúsculas en el token) lee y escribe', async () => {
    await assertSucceeds(getDoc(doc(ctx.collab(), 'users/owner1/loan_clients/c1')));
    await assertSucceeds(setDoc(doc(ctx.collab(), 'users/owner1/sales/s3'), { total: 1 }));
    await assertSucceeds(getDocs(collection(ctx.collab(), 'users/owner1/sales')));
  });
  it('colaborador revocado NO accede', async () => {
    await assertFails(getDoc(doc(ctx.revoked(), 'users/owner1/sales/s1')));
  });
  it('comprador, atacante, invitado anónimo y sin sesión NO acceden', async () => {
    for (const c of [ctx.buyer, ctx.evil, ctx.anon, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'users/owner1/loan_clients/c1')));
      await assertFails(getDocs(collection(c(), 'users/owner1/sales')));
      await assertFails(setDoc(doc(c(), 'users/owner1/sales/hack'), { total: -1 }));
      await assertFails(deleteDoc(doc(c(), 'users/owner1/sales/s1')));
    }
  });
  it('SuperAdmin del panel web lee y borra', async () => {
    await assertSucceeds(getDocs(collection(ctx.admin(), 'users/owner1/sales')));
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'users/owner1/sales/s1')));
  });
});

describe('C2 Escalada a colaborador', () => {
  it('atacante NO puede crear access_key apuntando a otro dueño', async () => {
    await assertFails(setDoc(doc(ctx.evil(), 'access_keys/evil@x.com'), { ownerId: 'owner1', email: 'evil@x.com' }));
  });
  it('atacante NO puede agregarse a collaborators', async () => {
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/collaborators/evil@x.com'), { email: 'evil@x.com', status: 'ACTIVE' }));
  });
  it('atacante NO puede leer ni borrar access_keys ajenas', async () => {
    await assertFails(getDocs(query(collection(ctx.evil(), 'access_keys'), where('email', '==', 'collab@x.com'))));
    await assertFails(deleteDoc(doc(ctx.evil(), 'access_keys/collab@x.com')));
  });
  it('dueño invita y quita; colaborador consulta sus invitaciones', async () => {
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/collaborators/nuevo@x.com'), { email: 'nuevo@x.com', status: 'PENDING' }));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'access_keys/nuevo@x.com'), { ownerId: 'owner1', email: 'nuevo@x.com', role: 'R', businessType: 'HOTEL', businessName: 'X' }));
    await assertSucceeds(getDocs(query(collection(ctx.collab(), 'access_keys'), where('email', '==', 'collab@x.com'))));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'access_keys'), where('ownerId', '==', 'owner1'))));
    await assertSucceeds(deleteDoc(doc(ctx.owner(), 'access_keys/collab@x.com')));
  });
  it('colaborador edita su ficha pero NO su estado ni permisos', async () => {
    await assertSucceeds(updateDoc(doc(ctx.collab(), 'users/owner1/collaborators/collab@x.com'), { name: 'Nuevo nombre' }));
    await assertFails(updateDoc(doc(ctx.collab(), 'users/owner1/collaborators/collab@x.com'), { status: 'ACTIVE' }));
    await assertFails(updateDoc(doc(ctx.collab(), 'users/owner1/collaborators/collab@x.com'), { 'permissions.can_view_cash': true }));
  });
  it('solicitud para unirse: solo la propia', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/owner1/collaborator_requests/buyer1'), { requesterId: 'buyer1', status: 'PENDING' }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/collaborator_requests/buyer1'), { requesterId: 'buyer1', status: 'PENDING' }));
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/collaborator_requests')));
    await assertFails(getDocs(collection(ctx.evil(), 'users/owner1/collaborator_requests')));
  });
});

describe('C3 Perfiles de usuario', () => {
  it('lectura individual sigue funcionando (modo invitado)', async () => {
    await assertSucceeds(getDoc(doc(ctx.unauth(), 'users/owner1')));
    await assertSucceeds(getDoc(doc(ctx.anon(), 'users/owner1/profile/info')));
  });
  it('nadie puede listar/enumerar la colección users (excepto SuperAdmin)', async () => {
    for (const c of [ctx.unauth, ctx.anon, ctx.evil]) await assertFails(getDocs(collection(c(), 'users')));
    await assertSucceeds(getDocs(collection(ctx.admin(), 'users')));
  });
});

describe('C4 Catálogo', () => {
  it('lectura pública del catálogo', async () => {
    await assertSucceeds(getDoc(doc(ctx.unauth(), 'users/owner1/inventory/p1')));
    await assertSucceeds(getDocs(collectionGroup(ctx.anon(), 'inventory')));
    await assertSucceeds(getDocs(collectionGroup(ctx.unauth(), 'settings')));
  });
  it('solo dueño/colaborador modifican', async () => {
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1/inventory/p1'), { precioVenta: 6 }));
    await assertSucceeds(updateDoc(doc(ctx.collab(), 'users/owner1/inventory/p1'), { precioVenta: 7 }));
    await assertFails(updateDoc(doc(ctx.evil(), 'users/owner1/inventory/p1'), { precioVenta: 0 }));
    await assertFails(deleteDoc(doc(ctx.anon(), 'users/owner1/inventory/p1')));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/hotel_rooms/r1'), { n: 1 }));
  });
  it('dueño no puede ocultar/desocultar moderación', async () => {
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1/inventory/p1'), { is_hidden_by_admin: false }));
  });
});

describe('C5 Pedidos y chats', () => {
  it('comprador crea su pedido; no a nombre de otro', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'orders/o2'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 5, items: [] }));
    await assertFails(setDoc(doc(ctx.evil(), 'orders/o3'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/o4'), { buyerId: 'buyer1', storeId: 'owner1', status: 'DELIVERED' }));
    await assertFails(setDoc(doc(ctx.anon(), 'orders/o5'), { buyerId: 'anon1', storeId: 'owner1', status: 'PENDING' }));
  });
  it('lectura solo de participantes', async () => {
    await assertSucceeds(getDoc(doc(ctx.buyer(), 'orders/o1')));
    await assertSucceeds(getDoc(doc(ctx.owner(), 'orders/o1')));
    await assertSucceeds(getDoc(doc(ctx.collab(), 'orders/o1')));
    await assertFails(getDoc(doc(ctx.evil(), 'orders/o1')));
    await assertFails(getDocs(collection(ctx.evil(), 'orders')));
    await assertSucceeds(getDoc(doc(ctx.evil(), 'orders/no-existe')));
  });
  it('consultas de la app (por buyerId / storeId)', async () => {
    await assertSucceeds(getDocs(query(collection(ctx.buyer(), 'orders'), where('buyerId', '==', 'buyer1'))));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'orders'), where('storeId', '==', 'owner1'), where('status', '==', 'PENDING'))));
  });
  it('nadie cambia total ni productos; comprador solo cancela', async () => {
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1'), { totalAmount: 1 }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/o1'), { totalAmount: 999 }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1'), { status: 'DELIVERED' }));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'orders/o1'), { lastMessage: 'hola' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'orders/o1'), { status: 'ACCEPTED' }));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'orders/o1'), { status: 'CANCELLED' }));
    await assertFails(updateDoc(doc(ctx.evil(), 'orders/o1'), { status: 'CANCELLED' }));
  });
  it('mensajes del pedido', async () => {
    await assertSucceeds(getDocs(collection(ctx.owner(), 'orders/o1/messages')));
    await assertFails(getDocs(collection(ctx.evil(), 'orders/o1/messages')));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'orders/o1/messages/m2'), { senderId: 'owner1', message: 'ok' }));
    await assertFails(setDoc(doc(ctx.owner(), 'orders/o1/messages/m3'), { senderId: 'buyer1', message: 'suplantado' }));
    await assertFails(setDoc(doc(ctx.evil(), 'orders/o1/messages/m4'), { senderId: 'evil', message: 'x' }));
  });
  it('chats directos y canal de anuncios', async () => {
    await assertSucceeds(getDoc(doc(ctx.buyer(), 'direct_chats/c1')));
    await assertFails(getDoc(doc(ctx.evil(), 'direct_chats/c1')));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'direct_chats'), where('participants', 'array-contains', 'owner1'))));
    await assertFails(getDocs(collection(ctx.evil(), 'direct_chats')));
    await assertSucceeds(getDocs(collection(ctx.unauth(), 'direct_chats/SYSTEM_ANNOUNCEMENTS_CHAT/messages')));
    await assertFails(setDoc(doc(ctx.evil(), 'direct_chats/SYSTEM_ANNOUNCEMENTS_CHAT/messages/x'), { message: 'falso' }));
    await assertSucceeds(setDoc(doc(ctx.evil(), 'direct_chats/c9'), { participants: ['evil', 'owner1'] }));
    await assertFails(setDoc(doc(ctx.evil(), 'direct_chats/c10'), { participants: ['buyer1', 'owner1'] }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'direct_chats/c1'), { participants: ['buyer1', 'evil'] }));
  });
});

describe('C6 Verificación', () => {
  it('usuario NO se autoverifica', async () => {
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { verificationStatus: 'APPROVED' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { is_verified: true }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { isVerifiedOfficial: true }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1/settings/PRODUCTS'), { is_verified: true }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { courtesy_plan_tier: 'VIP_30' }));
  });
  it('edición normal del perfil sigue funcionando', async () => {
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1'), { name: 'Nuevo', fcmToken: 'abc' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1/settings/PRODUCTS'), { business_name: 'Nueva' }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/buyer1'), { name: 'Comprador', email: 'buyer@x.com' }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/evil'), { name: 'x', is_verified: true }));
  });
});

describe('A1-A3 Notificaciones y social', () => {
  it('buzón: sin suplantar remitente ni tipos oficiales', async () => {
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Pedido aceptado', type: 'SYSTEM', senderId: 'owner1' }));
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Reserva rechazada' }));
    await assertFails(addDoc(collection(ctx.evil(), 'users/buyer1/messages'), { title: 'Cuenta suspendida', type: 'MODERATION' }));
    await assertFails(addDoc(collection(ctx.evil(), 'users/buyer1/messages'), { title: 'x', senderId: 'owner1' }));
    await assertFails(addDoc(collection(ctx.anon(), 'users/buyer1/messages'), { title: 'spam' }));
    await assertFails(getDocs(collection(ctx.evil(), 'users/buyer1/messages')));
  });
  it('seguidores y novedades', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/owner1/followers/buyer1'), { since: 1 }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/followers/buyer1'), { since: 1 }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/updates/u1'), { title: 'falso' }));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/updates/u1'), { title: 'Nuevo producto' }));
  });
  it('solicitudes de amistad', async () => {
    await assertFails(getDoc(doc(ctx.evil(), 'friend_requests/f1')));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'friend_requests'), where('toUid', '==', 'owner1'), where('status', '==', 'PENDING'))));
    await assertFails(updateDoc(doc(ctx.buyer(), 'friend_requests/f1'), { status: 'ACCEPTED' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'friend_requests/f1'), { status: 'ACCEPTED' }));
    await assertFails(setDoc(doc(ctx.evil(), 'friend_requests/f2'), { fromUid: 'buyer1', toUid: 'owner1', status: 'PENDING' }));
  });
});

describe('Reservas de hotel', () => {
  it('comprador crea y ve las suyas; otros no', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/owner1/booking_requests/b2'), { buyerId: 'buyer1', status: 'PENDING' }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/booking_requests/b3'), { buyerId: 'buyer1', status: 'PENDING' }));
    await assertSucceeds(getDocs(query(collectionGroup(ctx.buyer(), 'booking_requests'), where('buyerId', '==', 'buyer1'))));
    await assertFails(getDocs(collectionGroup(ctx.evil(), 'booking_requests')));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'users/owner1/booking_requests'), where('status', '==', 'PENDING'))));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1/booking_requests/b1'), { status: 'ACCEPTED' }));
  });
});

describe('Reseñas', () => {
  it('no puedes reseñar tu propia tienda', async () => {
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/reviews/r1'), { userId: 'owner1', rating: 5 }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 5 }));
  });
  it('la reseña lleva el uid del autor como id y rating entero 1-5', async () => {
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/otra'), { userId: 'buyer1', rating: 5 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 6 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 0 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 4.5 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: '5' }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/owner1/inventory/p1/reviews/buyer1'), { userId: 'buyer1', rating: 3 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/inventory/p1/reviews/xyz'), { userId: 'buyer1', rating: 3 }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 4 }));
    // Al editar: no puede pasarle la reseña a otro ni poner un rating inválido.
    await assertFails(updateDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { rating: 99 }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'evil' }));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { rating: 2, comment: 'meh' }));
  });
});

describe('Seguridad dic 2026: planes, PII, amigos y buzón', () => {
  it('purchase_token no se puede escribir en users ni settings', async () => {
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { purchase_token: 'tok-123' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1/settings/PRODUCTS'), { purchase_token: 'tok-123' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { verified_plan_tier: 'PRO_15', subscription_tier: 'PRO_15' }));
    // Los campos subscription_* (solo visuales) siguen permitidos para no romper la app anterior.
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1'), { subscription_tier: 'PRO_15', subscription_status: 'ACTIVE' }));
  });
  it('profile: get público, list bloqueado (también por collectionGroup)', async () => {
    await assertSucceeds(getDoc(doc(ctx.unauth(), 'users/owner1/profile/info')));
    await assertFails(getDocs(collection(ctx.evil(), 'users/owner1/profile')));
    await assertFails(getDocs(collectionGroup(ctx.evil(), 'profile')));
    await assertFails(getDocs(collectionGroup(ctx.unauth(), 'profile')));
  });
  it('private/contact solo lo lee y escribe el dueño', async () => {
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/private/contact'), { phone: '+51999', dni: '123' }));
    await assertSucceeds(getDoc(doc(ctx.owner(), 'users/owner1/private/contact')));
    for (const c of [ctx.evil, ctx.buyer, ctx.anon, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'users/owner1/private/contact')));
      await assertFails(setDoc(doc(c(), 'users/owner1/private/contact'), { phone: 'x' }));
    }
  });
  it('friends: sin solicitud aceptada nadie crea fichas; dueño y amigo pueden borrarlas', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'users/owner1/friends/buyer1'), { uid: 'buyer1' });
    });
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/friends/evil'), { uid: 'evil' }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/friends/evil'), { uid: 'evil' }));
    // f1 sigue PENDING: sin solicitud aceptada no se edita la ficha.
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1/friends/buyer1'), { name: 'x' }));
    await assertSucceeds(getDoc(doc(ctx.owner(), 'users/owner1/friends/buyer1')));
    await assertSucceeds(getDoc(doc(ctx.buyer(), 'users/owner1/friends/buyer1')));
    await assertFails(getDoc(doc(ctx.evil(), 'users/owner1/friends/buyer1')));
    await assertFails(deleteDoc(doc(ctx.evil(), 'users/owner1/friends/buyer1')));
    await assertSucceeds(deleteDoc(doc(ctx.buyer(), 'users/owner1/friends/buyer1')));
  });
  it('friends: compatibilidad con la app anterior (lote que acepta y crea las fichas)', async () => {
    const { writeBatch } = require('firebase/firestore');
    const card = (uid) => ({ uid, name: 'X', photoUrl: '', businessTitle: 'Comprador', since: 1 });
    // f1 = buyer1 -> owner1, PENDING. El destinatario acepta y crea ambas fichas en un lote.
    const db = ctx.owner();
    const b = writeBatch(db);
    b.set(doc(db, 'users/owner1/friends/buyer1'), card('buyer1'), { merge: true });
    b.set(doc(db, 'users/buyer1/friends/owner1'), card('owner1'), { merge: true });
    b.set(doc(db, 'friend_requests/f1'), { status: 'ACCEPTED', updatedAt: 2 }, { merge: true });
    // f1 no sigue el formato {from}_{to}: sin ese id no hay amistad que validar.
    await assertFails(b.commit());
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'friend_requests/buyer1_owner1'), { fromUid: 'buyer1', toUid: 'owner1', status: 'PENDING' });
    });
    const db2 = ctx.owner();
    const b2 = writeBatch(db2);
    b2.set(doc(db2, 'users/owner1/friends/buyer1'), card('buyer1'), { merge: true });
    b2.set(doc(db2, 'users/buyer1/friends/owner1'), card('owner1'), { merge: true });
    b2.set(doc(db2, 'friend_requests/buyer1_owner1'), { status: 'ACCEPTED', updatedAt: 2 }, { merge: true });
    await assertSucceeds(b2.commit());
    // Ya aceptada: el remitente también puede reescribir su ficha (merge de la app anterior).
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/buyer1/friends/owner1'), card('owner1'), { merge: true }));
    // Campos extra o uid falso: no.
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1/friends/owner1'), { ...card('owner1'), is_verified: true }, { merge: true }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1/friends/owner1'), card('evil'), { merge: true }));
    // Un tercero no puede escribir fichas de esa amistad.
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/friends/buyer1'), card('buyer1')));
  });
  it('friends: sin solicitud aceptada nadie crea fichas (ni el remitente adelantándose)', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'friend_requests/evil_owner1'), { fromUid: 'evil', toUid: 'owner1', status: 'PENDING' });
    });
    await assertFails(setDoc(doc(ctx.evil(), 'users/evil/friends/owner1'), { uid: 'owner1', name: 'x' }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/friends/evil'), { uid: 'evil', name: 'x' }));
    // El remitente no puede marcar ACCEPTED para colarse.
    const { writeBatch } = require('firebase/firestore');
    const db = ctx.evil();
    const b = writeBatch(db);
    b.set(doc(db, 'users/owner1/friends/evil'), { uid: 'evil', name: 'x' });
    b.set(doc(db, 'friend_requests/evil_owner1'), { status: 'ACCEPTED' }, { merge: true });
    await assertFails(b.commit());
  });
  it('friend_requests: solo nacen PENDING', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'friend_requests/f3'), { fromUid: 'buyer1', toUid: 'evil', status: 'PENDING' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/f4'), { fromUid: 'buyer1', toUid: 'evil', status: 'ACCEPTED' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/f5'), { fromUid: 'buyer1', toUid: 'evil' }));
  });
  it('buzón de otro usuario: tipos, claves y tamaños acotados', async () => {
    const box = () => collection(ctx.buyer(), 'users/owner1/messages');
    await assertSucceeds(addDoc(box(), { title: 'Nuevo mensaje', content: 'hola', type: 'CHAT', senderId: 'buyer1', chatId: 'c1', timestamp: 1 }));
    await assertSucceeds(addDoc(box(), { title: 'Pedido', message: 'nuevo', type: 'order', orderId: 'o1' }));
    await assertFails(addDoc(box(), { title: 'x', type: 'MODERATION' }));
    await assertFails(addDoc(box(), { title: 'x', type: 'SUPPORT' }));
    await assertFails(addDoc(box(), { title: 'x', link: 'https://phish.example' }));
    await assertFails(addDoc(box(), { title: 'x'.repeat(201) }));
    await assertFails(addDoc(box(), { title: 'x', content: 'y'.repeat(4001) }));
    await assertFails(addDoc(box(), { title: 'x', senderId: 'owner1' }));
    // En su propio buzón el dueño escribe lo que quiera.
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/owner1/messages'), { title: 'nota', link: 'x', type: 'MODERATION' }));
  });
  it('colaboradores: comportamiento actual (sin exigir correo verificado)', async () => {
    await assertSucceeds(getDoc(doc(ctx.collab(), 'users/owner1/sales/s1')));
    await assertFails(updateDoc(doc(ctx.collab(), 'users/owner1/collaborators/collab@x.com'), { status: 'ACTIVE' }));
    await assertSucceeds(updateDoc(doc(ctx.collab(), 'users/owner1/collaborators/collab@x.com'), { name: 'Colab 2' }));
    await assertFails(setDoc(doc(ctx.collab(), 'users/owner1/collaborators/otro@x.com'), { email: 'otro@x.com' }));
  });
});

describe('Panel web (SuperAdmin)', () => {
  it('lee users, collectionGroup settings y borra usuarios/tiendas', async () => {
    await assertSucceeds(getDocs(collection(ctx.admin(), 'users')));
    await assertSucceeds(getDocs(collectionGroup(ctx.admin(), 'settings')));
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'users/owner1/settings/PRODUCTS')));
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'users/owner1')));
    await assertSucceeds(getDocs(collection(ctx.admin(), 'orders')));
  });
  it('nadie se agrega a admins', async () => {
    await assertFails(setDoc(doc(ctx.evil(), 'admins/evil'), { role: 'SUPER' }));
  });
});

describe('Secreto de cifrado de copias de chats (users/{uid}/private)', () => {
  it('el dueño crea y lee su secreto', async () => {
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/private/chat_backup_key'), { secret: 'abc', createdAt: 1 }));
    await assertSucceeds(getDoc(doc(ctx.owner(), 'users/owner1/private/chat_backup_key')));
  });
  it('nadie más lo lee ni lo sobrescribe (incluidos colaboradores)', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'users/owner1/private/chat_backup_key'), { secret: 'abc', createdAt: 1 });
    });
    for (const c of [ctx.collab, ctx.buyer, ctx.evil, ctx.anon, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'users/owner1/private/chat_backup_key')));
      await assertFails(setDoc(doc(c(), 'users/owner1/private/chat_backup_key'), { secret: 'hack' }));
    }
  });
});

describe('Índice público de productos del Mercado (marketplace_products)', () => {
  it('cualquiera lo lee (también sin sesión) y consulta por cambios', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'marketplace_products/owner1_inventory_p1'), { nombre: 'Prod', active: true, updatedAt: 10 });
    });
    await assertSucceeds(getDoc(doc(ctx.unauth(), 'marketplace_products/owner1_inventory_p1')));
    await assertSucceeds(getDocs(query(collection(ctx.buyer(), 'marketplace_products'), where('updatedAt', '>', 5))));
  });
  it('ningún cliente lo escribe (ni el dueño del producto)', async () => {
    // El SuperAdmin escribe en todo por la regla general {document=**}, igual que en marketplace_stores.
    for (const c of [ctx.owner, ctx.collab, ctx.buyer, ctx.evil, ctx.unauth]) {
      await assertFails(setDoc(doc(c(), 'marketplace_products/owner1_inventory_p1'), { nombre: 'Falso', active: true }));
    }
  });
});

describe('Directorio de usuarios: sincronización por cambios', () => {
  it('un usuario con sesión consulta solo lo que cambió; sin sesión no', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'user_directory/owner1'), { uid: 'owner1', displayName: 'Dueño', updatedAt: 10 });
    });
    await assertSucceeds(getDocs(query(collection(ctx.buyer(), 'user_directory'), where('updatedAt', '>', 5))));
    await assertFails(getDocs(query(collection(ctx.unauth(), 'user_directory'), where('updatedAt', '>', 5))));
  });

  it('un invitado anónimo abre una ficha por uid, pero no puede recorrer ni copiar el directorio', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'user_directory/owner1'), { uid: 'owner1', displayName: 'Dueño', updatedAt: 10 });
    });
    await assertSucceeds(getDoc(doc(ctx.anon(), 'user_directory/owner1')));
    await assertFails(getDocs(collection(ctx.anon(), 'user_directory')));
    await assertFails(getDocs(query(collection(ctx.anon(), 'user_directory'), where('searchPrefixes', 'array-contains', 'du'))));
    await assertSucceeds(getDocs(collection(ctx.buyer(), 'user_directory')));
  });

  // Registro: syncUserDirectoryOnWrite crea la ficha (con campos de plan) antes de que la app guarde la suya.
  const serverEntry = {
    uid: 'buyer1', displayName: 'Nuevo', nameNormalized: 'nuevo', searchPrefixes: ['n'], username: 'nuevo',
    accountStatus: 'ACTIVE', isVerified: false, isBanned: false, updatedAt: 10,
    publicPlanTier: 'FREE', publicPlanExpiresAt: 0, verificationStatus: 'NONE',
  };
  const clientEntry = {
    uid: 'buyer1', displayName: 'Nuevo Usuario', nameNormalized: 'nuevo usuario', searchPrefixes: ['n', 'nu'],
    businessTitle: 'Comprador', isBusiness: false, allowDirectorySearch: true,
    shareContactWithFriends: false, messagePrivacy: 'EVERYONE_WITH_REQUEST', updatedAt: 20,
  };
  it('el usuario nuevo guarda su ficha aunque el servidor ya la haya creado con campos de plan', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'user_directory/buyer1'), serverEntry);
    });
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'user_directory/buyer1'), clientEntry, { merge: true }));
  });
  it('el usuario no puede escribir sus campos de plan ni de verificación', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'user_directory/buyer1'), serverEntry);
    });
    await assertFails(setDoc(doc(ctx.buyer(), 'user_directory/buyer1'), { publicPlanTier: 'VIP_30', updatedAt: 30 }, { merge: true }));
    await assertFails(setDoc(doc(ctx.buyer(), 'user_directory/buyer1'), { verificationStatus: 'VERIFIED', updatedAt: 30 }, { merge: true }));
    await assertFails(setDoc(doc(ctx.evil(), 'user_directory/evil'), { ...clientEntry, uid: 'evil', publicPlanTier: 'VIP_30' }));
  });
  it('quien pidió no aparecer en el directorio no puede tener ficha visible', async () => {
    await assertFails(setDoc(doc(ctx.buyer(), 'user_directory/buyer1'), { ...clientEntry, allowDirectorySearch: false }));
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'user_directory/buyer1'), serverEntry);
    });
    await assertFails(setDoc(doc(ctx.buyer(), 'user_directory/buyer1'), { allowDirectorySearch: false, updatedAt: 30 }, { merge: true }));
  });
});

describe('Dispositivos para avisos push (users/{uid}/devices)', () => {
  const device = { token: 'tok-123', platform: 'android', appVersion: '5.1', updatedAt: 1 };
  it('el dueño registra, actualiza y borra su dispositivo', async () => {
    const ref = doc(ctx.buyer(), 'users/buyer1/devices/dev1');
    await assertSucceeds(setDoc(ref, device));
    await assertSucceeds(setDoc(ref, { ...device, token: 'tok-456' }));
    await assertSucceeds(getDoc(ref));
    await assertSucceeds(deleteDoc(ref));
  });
  it('nadie más lee ni escribe los tokens de otra cuenta', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'users/buyer1/devices/dev1'), device);
    });
    await assertFails(getDoc(doc(ctx.evil(), 'users/buyer1/devices/dev1')));
    await assertFails(setDoc(doc(ctx.evil(), 'users/buyer1/devices/dev2'), device));
    await assertFails(deleteDoc(doc(ctx.evil(), 'users/buyer1/devices/dev1')));
    await assertFails(getDoc(doc(ctx.unauth(), 'users/buyer1/devices/dev1')));
  });
  it('rechaza invitados, campos extra y tokens vacíos', async () => {
    await assertFails(setDoc(doc(ctx.anon(), 'users/anon1/devices/dev1'), device));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1/devices/dev1'), { ...device, admin: true }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1/devices/dev1'), { ...device, token: '' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1/devices/dev1'), { ...device, platform: 'ios9' }));
  });
});

describe('Sincronización por cambios del negocio (sync_deletions)', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'users/owner1/sync_deletions/sales__s9'), { collection: 'sales', docId: 's9', syncServerAt: 10 });
    });
  });
  it('dueño y colaborador leen los borrados y consultan por cambios', async () => {
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'users/owner1/sync_deletions'), where('syncServerAt', '>', 5))));
    await assertSucceeds(getDocs(query(collection(ctx.collab(), 'users/owner1/sync_deletions'), where('syncServerAt', '>', 5))));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'users/owner1/sales'), where('syncServerAt', '>', 5))));
  });
  it('compradores, revocados y extraños no los leen', async () => {
    for (const c of [ctx.buyer, ctx.revoked, ctx.evil, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'users/owner1/sync_deletions/sales__s9')));
    }
  });
  it('nadie los escribe desde el cliente (solo la función)', async () => {
    for (const c of [ctx.owner, ctx.collab, ctx.buyer]) {
      await assertFails(setDoc(doc(c(), 'users/owner1/sync_deletions/sales__x'), { collection: 'sales', docId: 'x' }));
      await assertFails(deleteDoc(doc(c(), 'users/owner1/sync_deletions/sales__s9')));
    }
  });
});

describe('Créditos IA (ai_wallets, ai_ledger, ai_purchase_tokens)', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'ai_wallets/owner1'), { uid: 'owner1', planCredits: 6, purchasedCredits: 30 });
      await setDoc(doc(db, 'ai_ledger/pack_x'), { uid: 'owner1', type: 'PACK_PURCHASE', amount: 30, createdAt: 1 });
      await setDoc(doc(db, 'ai_purchase_tokens/abc'), { uid: 'owner1', credits: 30 });
    });
  });
  it('el dueño lee su billetera y su historial', async () => {
    await assertSucceeds(getDoc(doc(ctx.owner(), 'ai_wallets/owner1')));
    await assertSucceeds(getDoc(doc(ctx.owner(), 'ai_ledger/pack_x')));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'ai_ledger'), where('uid', '==', 'owner1'))));
  });
  it('nadie más lee la billetera ni el historial ajeno', async () => {
    for (const c of [ctx.buyer, ctx.evil, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'ai_wallets/owner1')));
      await assertFails(getDoc(doc(c(), 'ai_ledger/pack_x')));
    }
    await assertFails(getDocs(collection(ctx.evil(), 'ai_ledger')));
  });
  it('ningún cliente escribe créditos ni ve los tokens de compra', async () => {
    await assertFails(setDoc(doc(ctx.owner(), 'ai_wallets/owner1'), { uid: 'owner1', planCredits: 999, purchasedCredits: 999 }));
    await assertFails(updateDoc(doc(ctx.owner(), 'ai_wallets/owner1'), { purchasedCredits: 999 }));
    await assertFails(setDoc(doc(ctx.owner(), 'ai_ledger/fake'), { uid: 'owner1', type: 'PACK_PURCHASE', amount: 999 }));
    await assertFails(getDoc(doc(ctx.owner(), 'ai_purchase_tokens/abc')));
    await assertFails(setDoc(doc(ctx.owner(), 'ai_purchase_tokens/zzz'), { uid: 'owner1' }));
  });
  it('el plan verificado por el servidor no se puede autoasignar', async () => {
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { verified_plan_tier: 'VIP_30' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { verified_plan_expires_at: 9999999999999 }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { courtesy_ai_welcome: true }));
    // El panel web (SuperAdmin) sí lo escribe al dar cortesías, igual que courtesy_plan_tier.
    await assertSucceeds(updateDoc(doc(ctx.admin(), 'users/owner1'), { courtesy_plan_tier: 'VIP_30', courtesy_ai_welcome: true }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1'), { name: 'Dueño 2' }));
  });
});
