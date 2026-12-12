const fs = require('fs');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, getDoc, setDoc, updateDoc, deleteDoc, deleteField, collection, query, where, getDocs, collectionGroup, addDoc } = require('firebase/firestore');

const path = require('path');
const RULES = process.env.RULES || path.join(__dirname, '..', 'firestore.moderation.rules');
let env;
const pw = (email, emailVerified = true) => ({ email, email_verified: emailVerified, firebase: { sign_in_provider: 'password' } });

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
    await setDoc(doc(db, 'users/owner1/settings/PRODUCTS'), { business_name: 'Tienda', business_type: 'PRODUCTS', is_online: true, is_verified: false });
    await setDoc(doc(db, 'users/owner1/collaborators/collab@x.com'), { email: 'collab@x.com', status: 'PENDING', role: 'RECEPCIONISTA', roles: ['RECEPCIONISTA'], permissions: { can_view_cash: false }, name: 'Colab' });
    await setDoc(doc(db, 'users/owner1/collaborators/revoked@x.com'), { email: 'revoked@x.com', status: 'REVOKED' });
    // Equipo por cuenta (functions/teamAccess.js): collab1 = administración; rev1 = suspendido
    await setDoc(doc(db, 'users/owner1/team/collab1'), { uid: 'collab1', status: 'ACTIVE', businessTypes: ['PRODUCTS', 'LOANS'], permissions: { 'products.sell': true, 'products.catalog': true, 'loans.manage': true } });
    await setDoc(doc(db, 'users/owner1/team/rev1'), { uid: 'rev1', status: 'SUSPENDED', businessTypes: ['PRODUCTS'], permissions: { 'products.sell': true, 'products.catalog': true } });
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
  it('miembro del equipo con permisos lee y escribe', async () => {
    await assertSucceeds(getDoc(doc(ctx.collab(), 'users/owner1/loan_clients/c1')));
    await assertSucceeds(setDoc(doc(ctx.collab(), 'users/owner1/sales/s3'), { total: 1 }));
    await assertSucceeds(getDocs(collection(ctx.collab(), 'users/owner1/sales')));
  });
  it('miembro suspendido NO accede', async () => {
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
  it('sistema anterior: access_keys y solicitudes ya no se crean; el dueño limpia lo viejo', async () => {
    await assertFails(setDoc(doc(ctx.owner(), 'access_keys/nuevo@x.com'), { ownerId: 'owner1', email: 'nuevo@x.com', role: 'R', businessType: 'HOTEL', businessName: 'X' }));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'access_keys'), where('ownerId', '==', 'owner1'))));
    await assertSucceeds(deleteDoc(doc(ctx.owner(), 'access_keys/collab@x.com')));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/collaborator_requests/buyer1'), { requesterId: 'buyer1', status: 'PENDING' }));
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/collaborator_requests')));
    await assertFails(getDocs(collection(ctx.evil(), 'users/owner1/collaborator_requests')));
  });
  it('sistema anterior: un documento collaborators/{correo} (aun PENDING) ya NO da acceso', async () => {
    const legacy = () => env.authenticatedContext('legacy1', pw('collab@x.com')).firestore();
    await assertFails(getDoc(doc(legacy(), 'users/owner1/sales/s1')));
    await assertFails(getDoc(doc(legacy(), 'users/owner1/collaborators/collab@x.com')));
    await assertFails(updateDoc(doc(legacy(), 'users/owner1/collaborators/collab@x.com'), { status: 'ACTIVE' }));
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
  it('lectura pública del catálogo (solo tiendas publicadas en collectionGroup settings)', async () => {
    await assertSucceeds(getDoc(doc(ctx.unauth(), 'users/owner1/inventory/p1')));
    await assertSucceeds(getDocs(collectionGroup(ctx.anon(), 'inventory')));
    await assertFails(getDocs(collectionGroup(ctx.unauth(), 'settings')));
    await assertSucceeds(getDocs(query(collectionGroup(ctx.unauth(), 'settings'), where('is_online', '==', true))));
  });
  it('solo dueño o miembro con permiso modifican', async () => {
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
  it('nadie cambia total ni productos; comprador solo cancela mientras está PENDING', async () => {
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1'), { totalAmount: 1 }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/o1'), { totalAmount: 999 }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1'), { status: 'DELIVERED' }));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'orders/o1'), { lastMessage: 'hola' }));
    // En un pedido PENDING el comprador sí puede cancelar
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'orders/o_cancel'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 10, items: [] }));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'orders/o_cancel'), { status: 'CANCELLED', cancelledBy: 'BUYER' }));
    // Una vez aceptado por la tienda, el comprador ya NO puede cancelarlo
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'orders/o1'), { status: 'ACCEPTED' }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1'), { status: 'CANCELLED' }));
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
  it('buzón: sin suplantar remitente ni tipos oficiales (senderId obligatorio)', async () => {
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Pedido aceptado', type: 'SYSTEM', senderId: 'owner1' }));
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Reserva rechazada', senderId: 'owner1' }));
    await assertFails(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Sin remitente' }));
    await assertFails(addDoc(collection(ctx.evil(), 'users/buyer1/messages'), { title: 'Cuenta suspendida', type: 'MODERATION', senderId: 'evil' }));
    await assertFails(addDoc(collection(ctx.evil(), 'users/buyer1/messages'), { title: 'x', senderId: 'owner1' }));
    await assertFails(addDoc(collection(ctx.anon(), 'users/buyer1/messages'), { title: 'spam', senderId: 'anon1' }));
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
  it('friend_requests: solo nacen PENDING con id {fromUid}_{toUid}', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'friend_requests/buyer1_evil'), { fromUid: 'buyer1', toUid: 'evil', status: 'PENDING' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/f3'), { fromUid: 'buyer1', toUid: 'evil', status: 'PENDING' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/buyer1_owner1'), { fromUid: 'buyer1', toUid: 'owner1', status: 'ACCEPTED' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/buyer1_owner1'), { fromUid: 'buyer1', toUid: 'owner1' }));
  });
  it('buzón de otro usuario: tipos, claves y tamaños acotados', async () => {
    const box = () => collection(ctx.buyer(), 'users/owner1/messages');
    await assertSucceeds(addDoc(box(), { title: 'Nuevo mensaje', content: 'hola', type: 'CHAT', senderId: 'buyer1', chatId: 'c1', timestamp: 1 }));
    await assertSucceeds(addDoc(box(), { title: 'Pedido', message: 'nuevo', type: 'order', orderId: 'o1', senderId: 'buyer1' }));
    await assertFails(addDoc(box(), { title: 'Pedido', message: 'sin senderId', type: 'order', orderId: 'o1' }));
    await assertFails(addDoc(box(), { title: 'x', type: 'MODERATION', senderId: 'buyer1' }));
    await assertFails(addDoc(box(), { title: 'x', type: 'SUPPORT', senderId: 'buyer1' }));
    await assertFails(addDoc(box(), { title: 'x', link: 'https://phish.example', senderId: 'buyer1' }));
    await assertFails(addDoc(box(), { title: 'x'.repeat(201), senderId: 'buyer1' }));
    await assertFails(addDoc(box(), { title: 'x', content: 'y'.repeat(4001), senderId: 'buyer1' }));
    await assertFails(addDoc(box(), { title: 'x', senderId: 'owner1' }));
    // En su propio buzón el dueño escribe lo que quiera.
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/owner1/messages'), { title: 'nota', link: 'x', type: 'MODERATION' }));
  });
  it('miembro del equipo: no edita la ficha del equipo ni el sistema viejo', async () => {
    await assertSucceeds(getDoc(doc(ctx.collab(), 'users/owner1/sales/s1')));
    await assertFails(updateDoc(doc(ctx.collab(), 'users/owner1/team/collab1'), { 'permissions.cash': true }));
    await assertFails(setDoc(doc(ctx.collab(), 'users/owner1/collaborators/otro@x.com'), { email: 'otro@x.com' }));
  });
});

describe('Datos personales fuera de la ficha pública (app_config/security.block_public_pii)', () => {
  it('sin el interruptor, la app anterior todavía puede escribirlos (los mueve el servidor)', async () => {
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1'), { email: 'nuevo@x.com' }));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/profile/info'), { name: 'Dueño', phone: '999' }, { merge: true }));
  });
  it('con el interruptor, no se pueden poner ni cambiar en users ni en profile', async () => {
    await env.withSecurityRulesDisabled((c) => setDoc(doc(c.firestore(), 'app_config/security'), { block_public_pii: true }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { email: 'nuevo@x.com' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { address: 'Calle 1' }));
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/profile/info'), { name: 'Dueño', phone: '999' }, { merge: true }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1'), { name: 'Comprador', user_phone: '999' }));
  });
  it('con el interruptor, el resto de la ficha y el borrado de esos campos siguen funcionando', async () => {
    await env.withSecurityRulesDisabled((c) => setDoc(doc(c.firestore(), 'app_config/security'), { block_public_pii: true }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1'), { name: 'Nuevo nombre' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'users/owner1'), { email: deleteField(), phone: deleteField() }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/buyer1'), { name: 'Comprador' }));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/private/contact'), { email: 'nuevo@x.com', phone: '+51999' }));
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

describe('Equipo por cuenta: permisos por colección', () => {
  const as = (uid) => env.authenticatedContext(uid, pw(`${uid}@x.com`)).firestore();
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      const member = (uid, types, perms, status = 'ACTIVE') => setDoc(doc(db, `users/owner1/team/${uid}`), { uid, status, businessTypes: types, permissions: Object.fromEntries(perms.map((p) => [p, true])) });
      await member('clean1', ['HOTEL'], ['hotel.housekeeping', 'hotel.maintenance']);
      await member('desk1', ['HOTEL'], ['hotel.frontdesk', 'hotel.bookings', 'hotel.guests', 'hotel.housekeeping']);
      await member('seller1', ['PRODUCTS'], ['products.sell', 'credit']);
      await member('cobra1', ['LOANS'], ['loans.collect']);
      await member('fin1', ['HOTEL'], ['cash', 'expenses', 'history']);
      await setDoc(doc(db, 'users/owner1/hotel_rooms/r1'), { number: '101', status: 'DIRTY', baseRate: 50 });
      await setDoc(doc(db, 'users/owner1/hotel_clients/g1'), { dni: '777' });
      await setDoc(doc(db, 'users/owner1/hotel_layouts/l1'), { w: 1 });
      await setDoc(doc(db, 'users/owner1/cash_sessions/k1'), { total: 100 });
      await setDoc(doc(db, 'users/owner1/movement_logs/m1'), { action: 'x' });
      await setDoc(doc(db, 'users/owner1/loans/L1'), { amount: 100 });
      await setDoc(doc(db, 'users/owner1/loan_installments/i1'), { paid: false });
      await setDoc(doc(db, 'team_invites/abc'), { ownerUid: 'owner1', status: 'OPEN' });
    });
  });

  it('limpieza cambia solo el estado de la habitación, no el precio; no ve huéspedes ni caja', async () => {
    await assertSucceeds(updateDoc(doc(as('clean1'), 'users/owner1/hotel_rooms/r1'), { status: 'FREE', lastCleaned: 5, syncUpdatedAt: 1 }));
    await assertFails(updateDoc(doc(as('clean1'), 'users/owner1/hotel_rooms/r1'), { baseRate: 1 }));
    await assertFails(deleteDoc(doc(as('clean1'), 'users/owner1/hotel_rooms/r1')));
    await assertFails(getDoc(doc(as('clean1'), 'users/owner1/hotel_clients/g1')));
    await assertFails(getDocs(collection(as('clean1'), 'users/owner1/cash_sessions')));
    await assertSucceeds(setDoc(doc(as('clean1'), 'users/owner1/hotel_maintenance/f1'), { room: '101' }));
    await assertSucceeds(getDoc(doc(as('clean1'), 'users/owner1/hotel_layouts/l1')));
    await assertFails(setDoc(doc(as('clean1'), 'users/owner1/hotel_layouts/l1'), { w: 2 }));
  });

  it('recepción registra huéspedes y reservas pero no toca precios ni caja', async () => {
    await assertSucceeds(setDoc(doc(as('desk1'), 'users/owner1/hotel_clients/g2'), { dni: '888' }));
    await assertSucceeds(setDoc(doc(as('desk1'), 'users/owner1/hotel_bookings/b1'), { room: 'r1' }));
    await assertSucceeds(getDoc(doc(as('desk1'), 'users/owner1/booking_requests/b1')));
    await assertFails(updateDoc(doc(as('desk1'), 'users/owner1/hotel_rooms/r1'), { baseRate: 1 }));
    await assertFails(getDoc(doc(as('desk1'), 'users/owner1/cash_sessions/k1')));
    await assertFails(getDoc(doc(as('desk1'), 'users/owner1/sales/s1')));
  });

  it('historial: todos registran movimientos, solo con permiso se leen', async () => {
    await assertSucceeds(setDoc(doc(as('clean1'), 'users/owner1/movement_logs/m2'), { action: 'limpieza' }));
    await assertFails(getDoc(doc(as('clean1'), 'users/owner1/movement_logs/m1')));
    await assertFails(updateDoc(doc(as('clean1'), 'users/owner1/movement_logs/m1'), { action: 'borrado' }));
    await assertSucceeds(getDocs(collection(as('fin1'), 'users/owner1/movement_logs')));
    await assertSucceeds(getDoc(doc(as('fin1'), 'users/owner1/cash_sessions/k1')));
  });

  it('ventas: descuenta stock pero no cambia precios ni borra productos', async () => {
    await assertSucceeds(updateDoc(doc(as('seller1'), 'users/owner1/inventory/p1'), { stock: 3, timestamp: 9 }));
    await assertFails(updateDoc(doc(as('seller1'), 'users/owner1/inventory/p1'), { precioVenta: 1 }));
    await assertFails(deleteDoc(doc(as('seller1'), 'users/owner1/inventory/p1')));
    await assertSucceeds(setDoc(doc(as('seller1'), 'users/owner1/sales/s9'), { total: 3 }));
    await assertSucceeds(setDoc(doc(as('seller1'), 'users/owner1/debtors/d1'), { name: 'x' }));
    await assertSucceeds(getDoc(doc(as('seller1'), 'orders/o1')));
    await assertFails(getDoc(doc(as('seller1'), 'users/owner1/loans/L1')));
  });

  it('cobranza ve préstamos y cobra cuotas, pero no crea préstamos', async () => {
    await assertSucceeds(getDoc(doc(as('cobra1'), 'users/owner1/loans/L1')));
    await assertSucceeds(updateDoc(doc(as('cobra1'), 'users/owner1/loan_installments/i1'), { paid: true }));
    await assertSucceeds(setDoc(doc(as('cobra1'), 'users/owner1/loan_payments/p1'), { amount: 10 }));
    await assertFails(setDoc(doc(as('cobra1'), 'users/owner1/loans/L2'), { amount: 1 }));
    await assertFails(getDoc(doc(as('cobra1'), 'orders/o1')));
  });

  it('nadie escribe el equipo ni las invitaciones desde la app; cada uno ve solo lo suyo', async () => {
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/team/nuevo'), { status: 'ACTIVE', permissions: { cash: true } }));
    await assertFails(setDoc(doc(ctx.evil(), 'users/owner1/team/evil'), { status: 'ACTIVE' }));
    await assertFails(updateDoc(doc(as('clean1'), 'users/owner1/team/clean1'), { 'permissions.cash': true }));
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/team')));
    await assertSucceeds(getDoc(doc(as('clean1'), 'users/owner1/team/clean1')));
    await assertFails(getDoc(doc(as('clean1'), 'users/owner1/team/desk1')));
    await assertFails(getDocs(collection(as('clean1'), 'users/owner1/team')));
    await assertFails(setDoc(doc(as('clean1'), 'users/clean1/memberships/owner1'), { status: 'ACTIVE' }));
    await assertSucceeds(getDocs(query(collection(ctx.owner(), 'team_invites'), where('ownerUid', '==', 'owner1'))));
    await assertFails(getDocs(query(collection(ctx.evil(), 'team_invites'), where('ownerUid', '==', 'owner1'))));
    await assertFails(setDoc(doc(ctx.owner(), 'team_invites/x'), { ownerUid: 'owner1', status: 'OPEN' }));
  });

  it('invitado anónimo con el mismo uid no usa el acceso del equipo', async () => {
    const anonClean = env.authenticatedContext('clean1', { firebase: { sign_in_provider: 'anonymous' } }).firestore();
    await assertFails(getDoc(doc(anonClean, 'users/owner1/hotel_layouts/l1')));
  });
});

describe('Trabajo en equipo: tareas, actividad y pagos al personal', () => {
  const as = (uid) => env.authenticatedContext(uid, pw(`${uid}@x.com`)).firestore();
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      const member = (uid, perms, status = 'ACTIVE') => setDoc(doc(db, `users/owner1/team/${uid}`), { uid, status, businessTypes: ['HOTEL'], roles: { HOTEL: 'x' }, permissions: Object.fromEntries(perms.map((p) => [p, true])) });
      await member('adm1', ['team.tasks', 'team.activity']);
      await member('maid1', ['hotel.housekeeping']);
      await member('maid2', ['hotel.housekeeping']);
      await member('pay1', ['team.payroll']);
      await member('gone1', ['hotel.housekeeping'], 'SUSPENDED');
      await setDoc(doc(db, 'users/owner1/team_tasks/t1'), { businessType: 'HOTEL', title: 'Limpiar 5', audience: ['maid1', 'gone1'], status: 'PENDING' });
      await setDoc(doc(db, 'users/owner1/team_activity/a1'), { text: 'Venta', at: 1 });
      await setDoc(doc(db, 'users/owner1/team_payroll/maid1'), { memberUid: 'maid1', amount: 1200 });
      await setDoc(doc(db, 'users/owner1/team_payments/p1'), { memberUid: 'maid1', amount: 1200 });
      await setDoc(doc(db, 'users/owner1/team_payments/p2'), { memberUid: 'maid2', amount: 900 });
      await setDoc(doc(db, 'team_timers/x'), { ownerUid: 'owner1', at: 1 });
      await setDoc(doc(db, 'users/owner1/hotel_rooms/r1'), { number: '101', status: 'DIRTY' });
    });
  });

  it('tareas: dueño y coordinación ven todas; cada miembro solo las suyas; nadie escribe', async () => {
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/team_tasks')));
    await assertSucceeds(getDocs(collection(as('adm1'), 'users/owner1/team_tasks')));
    await assertSucceeds(getDocs(query(collection(as('maid1'), 'users/owner1/team_tasks'), where('audience', 'array-contains', 'maid1'))));
    await assertFails(getDocs(collection(as('maid1'), 'users/owner1/team_tasks')));
    await assertFails(getDoc(doc(as('maid2'), 'users/owner1/team_tasks/t1')));
    await assertFails(getDoc(doc(as('gone1'), 'users/owner1/team_tasks/t1')));
    await assertFails(getDoc(doc(ctx.evil(), 'users/owner1/team_tasks/t1')));
    await assertFails(updateDoc(doc(as('maid1'), 'users/owner1/team_tasks/t1'), { status: 'DONE' }));
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/team_tasks/t2'), { title: 'x' }));
  });

  it('actividad: solo dueño y quien tiene permiso', async () => {
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/team_activity')));
    await assertSucceeds(getDocs(collection(as('adm1'), 'users/owner1/team_activity')));
    await assertFails(getDocs(collection(as('maid1'), 'users/owner1/team_activity')));
    await assertFails(setDoc(doc(as('adm1'), 'users/owner1/team_activity/a2'), { text: 'x' }));
  });

  it('pagos al personal: dueño y Finanzas ven todo; cada miembro solo lo suyo; nadie escribe', async () => {
    await assertSucceeds(getDocs(collection(ctx.owner(), 'users/owner1/team_payments')));
    await assertSucceeds(getDocs(collection(as('pay1'), 'users/owner1/team_payments')));
    await assertSucceeds(getDocs(query(collection(as('maid1'), 'users/owner1/team_payments'), where('memberUid', '==', 'maid1'))));
    await assertFails(getDocs(collection(as('maid1'), 'users/owner1/team_payments')));
    await assertFails(getDoc(doc(as('maid1'), 'users/owner1/team_payments/p2')));
    await assertFails(getDocs(collection(as('adm1'), 'users/owner1/team_payments')));
    await assertSucceeds(getDoc(doc(as('maid1'), 'users/owner1/team_payroll/maid1')));
    await assertFails(getDoc(doc(as('maid2'), 'users/owner1/team_payroll/maid1')));
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/team_payments/p3'), { memberUid: 'maid1', amount: 1 }));
    await assertFails(updateDoc(doc(as('pay1'), 'users/owner1/team_payroll/maid1'), { amount: 9999 }));
  });

  it('avisos programados: nadie los lee ni escribe desde la app', async () => {
    await assertFails(getDoc(doc(ctx.owner(), 'team_timers/x')));
    await assertFails(setDoc(doc(ctx.owner(), 'team_timers/y'), { at: 1 }));
  });

  it('limpieza puede marcar la habitación con quién lo hizo (syncActorUid)', async () => {
    await assertSucceeds(updateDoc(doc(as('maid1'), 'users/owner1/hotel_rooms/r1'), { status: 'FREE', lastCleaned: 5, syncActorUid: 'maid1' }));
  });
});

// =========================================================================
// REMEDIACIÓN DE SEGURIDAD (A2, A3, A6, A7, M1, M2, M3, M6, B1)
// =========================================================================

describe('A2 Anti-bypass de moderación vía DELETE + CREATE', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'users/owner1/settings/HOTEL'), { business_name: 'Hotel Baneado', is_online: false, is_banned: true });
      await setDoc(doc(db, 'users/owner1/settings/LOANS'), { business_name: 'Financiera Revocada', is_online: true, verification_revoked: true });
      await setDoc(doc(db, 'users/owner1/profile/banned_doc'), { name: 'Baneado', isBanned: true });
      await setDoc(doc(db, 'users/owner1/inventory/p_hidden'), { nombre: 'Prohibido', is_hidden_by_admin: true });
      await setDoc(doc(db, 'users/owner1/products/pr_banned'), { nombre: 'Baneado', isBanned: true });
      await setDoc(doc(db, 'users/owner1/hotel_rooms/r_hidden'), { number: '999', is_hidden_by_admin: true });
      await setDoc(doc(db, 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 1, comment: 'spam', is_hidden_by_admin: true });
      await setDoc(doc(db, 'users/owner1/inventory/p1/reviews/buyer1'), { userId: 'buyer1', rating: 1, comment: 'spam', is_banned: true });
    });
  });

  it('dueño NO puede borrar settings o profile suspendidos/revocados, pero sí los normales', async () => {
    await assertFails(deleteDoc(doc(ctx.owner(), 'users/owner1/settings/HOTEL')));
    await assertFails(deleteDoc(doc(ctx.owner(), 'users/owner1/settings/LOANS')));
    await assertFails(deleteDoc(doc(ctx.owner(), 'users/owner1/profile/banned_doc')));
    // Documentos sin sanción sí se pueden borrar (flujos legítimos de DeleteData / deleteSingleBusiness)
    await assertSucceeds(deleteDoc(doc(ctx.owner(), 'users/owner1/settings/PRODUCTS')));
    await assertSucceeds(deleteDoc(doc(ctx.owner(), 'users/owner1/profile/info')));
    // SuperAdmin sí puede purgar documentos sancionados
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'users/owner1/settings/HOTEL')));
  });

  it('dueño/colaborador NO pueden borrar catálogo oculto o baneado por admin', async () => {
    await assertFails(deleteDoc(doc(ctx.owner(), 'users/owner1/inventory/p_hidden')));
    await assertFails(deleteDoc(doc(ctx.collab(), 'users/owner1/inventory/p_hidden')));
    await assertFails(deleteDoc(doc(ctx.owner(), 'users/owner1/products/pr_banned')));
    await assertFails(deleteDoc(doc(ctx.owner(), 'users/owner1/hotel_rooms/r_hidden')));
    // Ítem normal sí se puede borrar
    await assertSucceeds(deleteDoc(doc(ctx.owner(), 'users/owner1/inventory/p1')));
    // SuperAdmin sí puede borrar ítems moderados
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'users/owner1/inventory/p_hidden')));
  });

  it('autor NO puede borrar ni editar reseñas ocultadas o baneadas por moderación', async () => {
    await assertFails(deleteDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1')));
    await assertFails(updateDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { comment: 'editado' }));
    await assertFails(deleteDoc(doc(ctx.buyer(), 'users/owner1/inventory/p1/reviews/buyer1')));
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'users/owner1/reviews/buyer1')));
  });
});

describe('A3 Borradores privados en settings y collectionGroup(settings)', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'users/owner1/settings/HOTEL'), { business_name: 'Hotel Borrador', business_type: 'HOTEL', is_online: false });
      await setDoc(doc(db, 'users/owner1/settings/LOANS'), { business_name: 'Financiera Sin Publicar', business_type: 'LOANS' });
    });
  });

  it('público e invitados NO leen borradores ni listan settings sin where(is_online == true)', async () => {
    for (const c of [ctx.unauth, ctx.anon, ctx.buyer]) {
      await assertSucceeds(getDoc(doc(c(), 'users/owner1/settings/PRODUCTS')));
      await assertSucceeds(getDoc(doc(c(), 'users/owner1/settings/no_existe')));
      await assertFails(getDoc(doc(c(), 'users/owner1/settings/HOTEL')));
      await assertFails(getDoc(doc(c(), 'users/owner1/settings/LOANS')));
      await assertFails(getDocs(collection(c(), 'users/owner1/settings')));
      await assertFails(getDocs(collectionGroup(c(), 'settings')));
      await assertSucceeds(getDocs(query(collection(c(), 'users/owner1/settings'), where('is_online', '==', true))));
      await assertSucceeds(getDocs(query(collectionGroup(c(), 'settings'), where('is_online', '==', true))));
    }
  });

  it('dueño, equipo activo y SuperAdmin ven todos los settings incluidos borradores', async () => {
    for (const c of [ctx.owner, ctx.collab, ctx.admin]) {
      await assertSucceeds(getDoc(doc(c(), 'users/owner1/settings/HOTEL')));
      await assertSucceeds(getDocs(collection(c(), 'users/owner1/settings')));
    }
    await assertSucceeds(getDocs(collectionGroup(ctx.admin(), 'settings')));
  });
});

describe('A6 Integridad de orders y cierre de fuga en orders/messages', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'orders/orphan_order/messages/m_orphan'), { senderId: 'buyer1', message: 'secreto huerfano' });
      await setDoc(doc(db, 'orders/o1/messages/m_owner'), { senderId: 'owner1', message: 'mensaje tienda' });
    });
  });

  it('prohíbe borrar pedidos desde cliente (solo SuperAdmin)', async () => {
    await assertFails(deleteDoc(doc(ctx.buyer(), 'orders/o1')));
    await assertFails(deleteDoc(doc(ctx.owner(), 'orders/o1')));
    await assertFails(deleteDoc(doc(ctx.evil(), 'orders/o1')));
    await assertSucceeds(deleteDoc(doc(ctx.admin(), 'orders/o1')));
  });

  it('valida totalAmount/deliveryFee numéricos >= 0 y bloquea escritura cliente de priceCheck', async () => {
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/o_neg'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: -5, items: [] }));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/o_str'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: '10', items: [] }));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/o_fee'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 10, deliveryFee: -1, items: [] }));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/o_pc'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 10, priceCheck: { status: 'OK' } }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'orders/o_ok'), { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 10.5, deliveryFee: 0, items: [] }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1'), { priceCheck: { status: 'OK' } }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/o1'), { priceCheck: { status: 'OK' } }));
  });

  it('orders/messages: bloquea lectura de mensajes huérfanos y restringe edición/borrado al autor', async () => {
    for (const c of [ctx.unauth, ctx.anon, ctx.evil, ctx.buyer]) {
      await assertFails(getDoc(doc(c(), 'orders/orphan_order/messages/m_orphan')));
      await assertFails(getDocs(collection(c(), 'orders/orphan_order/messages')));
    }
    await assertSucceeds(getDoc(doc(ctx.admin(), 'orders/orphan_order/messages/m_orphan')));
    // Límites y autoría en orders/o1/messages
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/o1/messages/m_big'), { senderId: 'buyer1', message: 'a'.repeat(4001) }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/o1/messages/m_owner'), { message: 'alterado' }));
    await assertFails(deleteDoc(doc(ctx.buyer(), 'orders/o1/messages/m_owner')));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'orders/o1/messages/m1'), { message: 'editado por autor', isEdited: true }));
    await assertSucceeds(deleteDoc(doc(ctx.buyer(), 'orders/o1/messages/m1')));
  });
});

describe('A7 Anti-spam/suplantación en users/messages y direct_chats/messages', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'users/buyer1/blocked_users/evil'), { blockedAt: 1 });
      await setDoc(doc(db, 'direct_chats/c1/messages/dm1'), { senderId: 'buyer1', message: 'hola' });
      await setDoc(doc(db, 'direct_chats/c1/messages/dm2'), { senderId: 'owner1', message: 'qué tal' });
    });
  });

  it('usuario bloqueado NO puede escribir en buzón, chat_inbox ni friend_requests de quien lo bloqueó', async () => {
    await assertFails(addDoc(collection(ctx.evil(), 'users/buyer1/messages'), { title: 'hola', type: 'CHAT', senderId: 'evil' }));
    await assertFails(setDoc(doc(ctx.evil(), 'chat_inbox/buyer1/pending/m_blk'), { id: 'm_blk', senderId: 'evil', message: 'hola' }));
    await assertFails(setDoc(doc(ctx.evil(), 'friend_requests/evil_buyer1'), { fromUid: 'evil', toUid: 'buyer1', status: 'PENDING' }));
  });

  it('SYSTEM valida orderId/storeId si vienen; colaborador activo mantiene reporte de avería sin tipo', async () => {
    await assertFails(addDoc(collection(ctx.evil(), 'users/owner1/messages'), { title: 'Falso', type: 'SYSTEM', senderId: 'evil', orderId: 'o1' }));
    await assertFails(addDoc(collection(ctx.evil(), 'users/buyer1/messages'), { title: 'Falso', type: 'SYSTEM', senderId: 'evil', storeId: 'owner1' }));
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Reserva cancelada', type: 'SYSTEM', senderId: 'owner1', storeId: 'owner1', roomId: 'r1' }));
    await assertSucceeds(addDoc(collection(ctx.owner(), 'users/buyer1/messages'), { title: 'Pedido aceptado', type: 'SYSTEM', senderId: 'owner1', orderId: 'o1' }));
    // Colaborador activo reporta avería sin type/senderId (HotelMaintenanceActivity)
    await assertSucceeds(addDoc(collection(ctx.collab(), 'users/owner1/messages'), { title: 'Reporte de Avería', content: 'Foco quemado', senderName: 'Colab', roomId: 'r1' }));
    // Un tercero que NO es del equipo NO puede omitir senderId
    await assertFails(addDoc(collection(ctx.buyer(), 'users/owner1/messages'), { title: 'Sin senderId', content: 'hola' }));
  });

  it('direct_chats/messages: create exige senderId y cotas; update/delete solo del autor', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm3'), { senderId: 'buyer1', message: 'nuevo' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm_spoof'), { senderId: 'owner1', message: 'falso' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm_big'), { senderId: 'buyer1', message: 'x'.repeat(4001) }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm2'), { message: 'hack' }));
    await assertFails(deleteDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm2')));
    await assertSucceeds(updateDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm1'), { message: 'editado', isEdited: true }));
    await assertSucceeds(deleteDoc(doc(ctx.buyer(), 'direct_chats/c1/messages/dm1')));
  });
});

describe('M1 Blindaje de colecciones críticas sin wildcard global y SuperAdmin verificado', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      const db = c.firestore();
      await setDoc(doc(db, 'admin_audit_logs/log1'), { action: 'TEST', actorAdminUid: 'admin1', timestamp: 1 });
      await setDoc(doc(db, 'ai_wallets/owner1'), { uid: 'owner1', planCredits: 6, purchasedCredits: 10 });
      await setDoc(doc(db, 'ai_ledger/tx1'), { uid: 'owner1', amount: 10 });
      await setDoc(doc(db, 'ai_purchase_tokens/tok1'), { uid: 'owner1' });
      await setDoc(doc(db, 'ai_sub_tokens/sub1'), { uid: 'owner1' });
      await setDoc(doc(db, 'order_price_checks/o1'), { status: 'OK' });
    });
  });

  it('ni siquiera SuperAdmin puede escribir desde cliente en admins, audit_logs ni colecciones financieras IA', async () => {
    await assertSucceeds(getDoc(doc(ctx.admin(), 'admins/admin1')));
    await assertSucceeds(getDoc(doc(ctx.admin(), 'admin_audit_logs/log1')));
    await assertSucceeds(getDoc(doc(ctx.admin(), 'ai_wallets/owner1')));
    await assertSucceeds(getDoc(doc(ctx.admin(), 'ai_ledger/tx1')));
    await assertFails(setDoc(doc(ctx.admin(), 'admins/evil'), { role: 'SUPER' }));
    await assertFails(deleteDoc(doc(ctx.admin(), 'admins/admin1')));
    await assertFails(setDoc(doc(ctx.admin(), 'admin_audit_logs/fake'), { action: 'FAKE' }));
    await assertFails(deleteDoc(doc(ctx.admin(), 'admin_audit_logs/log1')));
    await assertFails(updateDoc(doc(ctx.admin(), 'ai_wallets/owner1'), { purchasedCredits: 9999 }));
    await assertFails(setDoc(doc(ctx.admin(), 'ai_ledger/fake'), { uid: 'owner1', amount: 999 }));
    await assertFails(setDoc(doc(ctx.admin(), 'ai_purchase_tokens/x'), { uid: 'owner1' }));
    await assertFails(setDoc(doc(ctx.admin(), 'ai_sub_tokens/x'), { uid: 'owner1' }));
    await assertFails(setDoc(doc(ctx.admin(), 'order_price_checks/o1'), { status: 'OK' }));
  });

  it('SuperAdmin SIN email_verified o anónimo NO tiene privilegios', async () => {
    const unverifiedAdmin = () => env.authenticatedContext('admin1', pw('admin@x.com', false)).firestore();
    const anonAdmin = () => env.authenticatedContext('admin1', { firebase: { sign_in_provider: 'anonymous' } }).firestore();
    for (const c of [unverifiedAdmin, anonAdmin]) {
      await assertFails(getDocs(collection(c(), 'users')));
      await assertFails(getDoc(doc(c(), 'admin_audit_logs/log1')));
      await assertFails(updateDoc(doc(c(), 'users/owner1'), { courtesy_plan_tier: 'VIP_30' }));
    }
  });
});

describe('M2 Solicitudes de verificación oficial (verification_requests)', () => {
  const validReq = {
    uid: 'owner1',
    userName: 'Dueño',
    userEmail: 'owner@x.com',
    userPhotoUrl: '',
    planTier: 'PRO_15',
    requestScope: 'STORE',
    businessType: 'PRODUCTS',
    businessName: 'Tienda',
    documentId: '12345678',
    notes: 'RUC activo',
    status: 'PENDING',
    rejectionReason: '',
    createdAt: 100,
    updatedAt: 100,
  };

  it('dueño crea PENDING, lee, cancela y reenvía; no puede auto-aprobarse ni alterar REVOKED', async () => {
    await assertSucceeds(setDoc(doc(ctx.owner(), 'verification_requests/owner1'), validReq));
    await assertSucceeds(getDoc(doc(ctx.owner(), 'verification_requests/owner1')));
    await assertFails(getDoc(doc(ctx.evil(), 'verification_requests/owner1')));
    // No puede auto-aprobarse
    await assertFails(updateDoc(doc(ctx.owner(), 'verification_requests/owner1'), { status: 'APPROVED', updatedAt: 101 }));
    // Sí puede cancelar solicitud PENDING
    await assertSucceeds(setDoc(doc(ctx.owner(), 'verification_requests/owner1'), { status: 'CANCELLED', updatedAt: 102 }, { merge: true }));
    // Puede volver a enviar como PENDING tras CANCELLED
    await assertSucceeds(setDoc(doc(ctx.owner(), 'verification_requests/owner1'), { ...validReq, updatedAt: 103 }, { merge: true }));
    // SuperAdmin aprueba o revoca; tras REVOKED el dueño NO puede reenviar
    await assertSucceeds(updateDoc(doc(ctx.admin(), 'verification_requests/owner1'), { status: 'REVOKED', updatedAt: 104 }));
    await assertFails(setDoc(doc(ctx.owner(), 'verification_requests/owner1'), { ...validReq, updatedAt: 105 }, { merge: true }));
    // No puede crear para otro uid ni inyectar campos extra ni textos enormes
    await assertFails(setDoc(doc(ctx.evil(), 'verification_requests/owner1'), { ...validReq, uid: 'owner1' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'verification_requests/buyer1'), { ...validReq, uid: 'buyer1', status: 'APPROVED' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'verification_requests/buyer1'), { ...validReq, uid: 'buyer1', notes: 'x'.repeat(1001) }));
    await assertFails(setDoc(doc(ctx.buyer(), 'verification_requests/buyer1'), { ...validReq, uid: 'buyer1', extra: true }));
  });
});

describe('M3 myEmail verificado y campos reservados ampliados', () => {
  it('access_keys exige email_verified para coincidencia por correo', async () => {
    const unverifiedCollab = () => env.authenticatedContext('legacy1', pw('collab@x.com', false)).firestore();
    const verifiedCollab = () => env.authenticatedContext('legacy1', pw('collab@x.com', true)).firestore();
    await assertFails(getDoc(doc(unverifiedCollab(), 'access_keys/collab@x.com')));
    await assertFails(deleteDoc(doc(unverifiedCollab(), 'access_keys/collab@x.com')));
    await assertSucceeds(getDoc(doc(verifiedCollab(), 'access_keys/collab@x.com')));
  });

  it('reservedAuthorityFields bloquea isBanned, verifiedScope y publicPlanTier en users y settings', async () => {
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { isBanned: false }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { publicPlanTier: 'VIP_30' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1'), { verifiedScope: 'STORE' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'users/owner1/settings/PRODUCTS'), { isBanned: false }));
  });
});

describe('M6 y B1 Esquema, cotas y transiciones (chats, social, reservas, nexi_usage)', () => {
  it('friend_requests impide que el emisor reactive una solicitud REJECTED', async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'friend_requests/buyer1_owner1'), { fromUid: 'buyer1', toUid: 'owner1', status: 'REJECTED' });
    });
    await assertFails(updateDoc(doc(ctx.buyer(), 'friend_requests/buyer1_owner1'), { status: 'PENDING', updatedAt: 2 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/buyer1_evil'), { fromUid: 'buyer1', toUid: 'evil', status: 'PENDING', note: 'n'.repeat(401) }));
    await assertFails(setDoc(doc(ctx.buyer(), 'friend_requests/buyer1_evil'), { fromUid: 'buyer1', toUid: 'evil', status: 'PENDING', evilField: 1 }));
  });

  it('chat_inbox/pending y chat_status rechazan claves extra y textos excesivos', async () => {
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'chat_inbox/owner1/pending/m1'), { id: 'm1', senderId: 'buyer1', message: 'hola', messageType: 'TEXT', timestamp: 1 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'chat_inbox/owner1/pending/m2'), { id: 'm2', senderId: 'buyer1', message: 'hola', unknownKey: 1 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'chat_inbox/owner1/pending/m3'), { id: 'm3', senderId: 'buyer1', message: 'hola', senderName: 'a'.repeat(121) }));
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'chat_status/buyer1_owner1'), { participants: ['buyer1', 'owner1'], requestStatus: 'ACCEPTED', lastMessageAt: 10 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'chat_status/buyer1_evil'), { participants: ['buyer1', 'evil'], deletedParticipants: { evil: 1 } }));
    await assertFails(setDoc(doc(ctx.buyer(), 'chat_status/buyer1_evil'), { participants: ['buyer1', 'evil'], hack: true }));
  });

  it('reviews, booking_requests, followers y nexi_usage validan claves y tamaños', async () => {
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 5, comment: 'a'.repeat(2001) }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/reviews/buyer1'), { userId: 'buyer1', rating: 5, extra: true }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/booking_requests/b_bad'), { buyerId: 'buyer1', status: 'PENDING', guestName: 'x'.repeat(121) }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/booking_requests/b_bad2'), { buyerId: 'buyer1', status: 'PENDING', extra: 1 }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/followers/buyer1'), { uid: 'buyer1', name: 'x'.repeat(121) }));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/owner1/followers/buyer1'), { uid: 'buyer1', extra: 1 }));
    await assertSucceeds(setDoc(doc(ctx.owner(), 'users/owner1/nexi_usage/2026-12-05'), { uid: 'owner1', date: '2026-12-05', usedToday: 1, limit: 10, tier: 'PRO_15' }));
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/nexi_usage/2026-12-05'), { uid: 'owner1', usedToday: -1 }));
    await assertFails(setDoc(doc(ctx.owner(), 'users/owner1/nexi_usage/2026-12-05'), { uid: 'owner1', extra: true }));
    await assertFails(setDoc(doc(ctx.anon(), 'users/anon1/nexi_usage/2026-12-05'), { uid: 'anon1', usedToday: 1 }));
  });
});

describe('Pedidos confiables (perfil de comprador, NO_SHOW)', () => {
  const seed = (fn) => env.withSecurityRulesDisabled((c) => fn(c.firestore()));

  it('el perfil de comprador lo lee el dueño pero solo lo escribe el servidor', async () => {
    await seed((db) => setDoc(doc(db, 'users/buyer1/private/buyer'), { phoneVerified: true, delivered: 3 }));
    await assertSucceeds(getDoc(doc(ctx.buyer(), 'users/buyer1/private/buyer')));
    await assertFails(getDoc(doc(ctx.evil(), 'users/buyer1/private/buyer')));
    await assertFails(setDoc(doc(ctx.buyer(), 'users/buyer1/private/buyer'), { phoneVerified: true }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'users/buyer1/private/buyer'), { delivered: 99 }));
    await assertFails(deleteDoc(doc(ctx.buyer(), 'users/buyer1/private/buyer')));
    // La bóveda de contacto sigue siendo del dueño.
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'users/buyer1/private/contact'), { phone: '+51999' }));
  });

  it('índices de celular/DNI y eventos de reputación: sin acceso desde la app', async () => {
    await assertFails(getDoc(doc(ctx.buyer(), 'buyer_phone_index/abc')));
    await assertFails(setDoc(doc(ctx.buyer(), 'buyer_phone_index/abc'), { uid: 'buyer1' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'buyer_dni_index/abc'), { uid: 'buyer1' }));
    await assertFails(setDoc(doc(ctx.owner(), 'buyer_trust_events/o1'), { countedStatus: 'DELIVERED' }));
  });

  it('versión vieja de la app sigue creando pedidos, pero no puede fingirse verificada', async () => {
    const base = { buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 5, items: [] };
    await assertSucceeds(setDoc(doc(ctx.buyer(), 'orders/legacy1'), base));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/fake1'), { ...base, placedVia: 'server' }));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/fake2'), { ...base, buyerVerified: true }));
    await assertFails(setDoc(doc(ctx.buyer(), 'orders/fake3'), { ...base, buyerStats: { delivered: 50 } }));
  });

  it('nadie cambia los datos del comprador ni los campos del servidor', async () => {
    await seed((db) => setDoc(doc(db, 'orders/v1'), {
      buyerId: 'buyer1', storeId: 'owner1', status: 'PENDING', totalAmount: 5, items: [],
      buyerName: 'Ana Pérez', buyerPhone: '+51999', placedVia: 'server', buyerVerified: true,
      buyerStats: { delivered: 0, noShow: 0 }, deliveryAddress: 'Av. Lima 1',
    }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/v1'), { buyerName: 'Otro' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/v1'), { buyerPhone: '' }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/v1'), { buyerStats: { delivered: 9 } }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/v1'), { buyerUnverified: false }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/v1'), { deliveryAddress: 'otra' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'orders/v1'), { status: 'ACCEPTED' }));
  });

  it('NO_SHOW: solo el negocio, su equipo o el repartidor, desde Aceptado/Listo/En camino; es final', async () => {
    const o = (status, extra = {}) => ({ buyerId: 'buyer1', storeId: 'owner1', status, totalAmount: 5, items: [], deliveryPersonId: 'rider1', ...extra });
    await seed(async (db) => {
      await setDoc(doc(db, 'orders/n1'), o('PENDING'));
      await setDoc(doc(db, 'orders/n2'), o('ACCEPTED'));
      await setDoc(doc(db, 'orders/n3'), o('READY_FOR_PICKUP'));
      await setDoc(doc(db, 'orders/n4'), o('EN_ROUTE'));
      await setDoc(doc(db, 'orders/n5'), o('NO_SHOW'));
    });
    const rider = () => env.authenticatedContext('rider1', pw('rider@x.com')).firestore();
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/n1'), { status: 'NO_SHOW' }));
    await assertFails(updateDoc(doc(ctx.buyer(), 'orders/n2'), { status: 'NO_SHOW' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'orders/n2'), { status: 'NO_SHOW' }));
    await assertSucceeds(updateDoc(doc(ctx.collab(), 'orders/n3'), { status: 'NO_SHOW' }));
    await assertSucceeds(updateDoc(doc(rider(), 'orders/n4'), { status: 'NO_SHOW' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/n5'), { status: 'ACCEPTED' }));
    await assertFails(updateDoc(doc(ctx.owner(), 'orders/n5'), { status: 'DELIVERED' }));
    await assertSucceeds(updateDoc(doc(ctx.owner(), 'orders/n5'), { lastMessage: 'ok' }));
  });
});

describe('Cambiar de cuenta (account_switch_keys)', () => {
  beforeEach(async () => {
    await env.withSecurityRulesDisabled(async (c) => {
      await setDoc(doc(c.firestore(), 'account_switch_keys/k1'), { uid: 'owner1', secretHash: 'abc', createdAt: 1 });
    });
  });
  it('nadie lee ni escribe las llaves desde la app, ni el dueño', async () => {
    for (const c of [ctx.owner, ctx.buyer, ctx.evil, ctx.anon, ctx.unauth]) {
      await assertFails(getDoc(doc(c(), 'account_switch_keys/k1')));
      await assertFails(setDoc(doc(c(), 'account_switch_keys/k2'), { uid: 'owner1', secretHash: 'x' }));
      await assertFails(deleteDoc(doc(c(), 'account_switch_keys/k1')));
    }
    await assertFails(getDocs(query(collection(ctx.owner(), 'account_switch_keys'), where('uid', '==', 'owner1'))));
  });
});
