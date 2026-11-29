# Reglas de Firestore endurecidas · 29 nov 2026

Archivo: `firestore.moderation.rules` (el que despliega `firebase.json`). El original quedó como `firestore.moderation.rules.bak-2026-11-29`.
**No se ha desplegado nada.** Para publicar: `firebase deploy --only firestore:rules`.

## Pruebas (emulador)
`firestore-tests/rules.test.js`: 31 casos por rol (dueño, colaborador, colaborador revocado, comprador, atacante, invitado anónimo, sin sesión, SuperAdmin).
- Reglas nuevas: **31/31 pasan**.
- Reglas anteriores: 21 de 31 fallan, porque esas pruebas demuestran los agujeros.

Ejecutar desde la raíz del proyecto:
```
npm --prefix firestore-tests install
firebase emulators:exec --only firestore --project demo-nexur "npm --prefix firestore-tests test"
```
(El emulador de Firestore necesita Java 11+.)

## Qué cambia
| Zona | Antes | Ahora |
|---|---|---|
| Ventas, gastos, deudores, préstamos, hotel, caja, cuentas… (`users/{uid}/…`) | cualquier usuario con sesión, incluidos invitados anónimos | dueño o colaborador (`users/{dueño}/collaborators/{email}` existe y no está REVOKED/REMOVED/BLOCKED/SUSPENDED) |
| `collaborators` | cualquiera | solo el dueño crea/borra; el colaborador edita su ficha, pero no `status`, `role`, `roles` ni `permissions` |
| `collaborator_requests` | cualquiera | el solicitante crea solo la suya (id = su uid) |
| `access_keys` | cualquiera | solo el dueño (`ownerId == uid`) crea o edita; el colaborador lee y borra las suyas |
| `inventory`, `products`, `hotel_rooms` | cualquiera escribe | lectura pública; solo dueño o colaborador escriben |
| `users/{uid}` | `read: true` | `get: true` (para no romper el modo invitado) y **`list` bloqueado** (solo SuperAdmin puede enumerar) |
| Verificación (`verificationStatus`, `isVerifiedOfficial`, `isVerified`, `is_verified: true`) | el usuario se la podía poner | reservado a SuperAdmin y Cloud Functions |
| `orders` y sus `messages` | cualquiera | comprador, tienda, colaboradores de la tienda y repartidor. Nadie cambia `buyerId`/`storeId`/`items`/`totalAmount`/`deliveryFee`; el comprador solo puede cancelar |
| `direct_chats` | cualquiera | solo `participants`; el canal de anuncios es de solo lectura |
| `friend_requests` | cualquiera | emisor y destinatario; solo el destinatario acepta |
| Buzón `users/{uid}/messages` | cualquiera creaba cualquier aviso | sin suplantar `senderId` y sin tipos oficiales (MODERATION, SUPPORT_REPLY, COURTESY_GIFT, SYSTEM_VERIFICATION…); los invitados no envían |
| `followers` / `followed_stores` / `updates` | cualquiera | cada quien se sigue a sí mismo; novedades solo del negocio |
| `booking_requests` | cualquiera leía todas | el comprador crea y ve las suyas; el hotel las gestiona |
| Reseñas | se podía reseñar la propia tienda | ya no; además los invitados anónimos no reseñan |

El panel web (SuperAdmin en `/admins/`) mantiene el acceso total por la regla maestra; está probado leer `users`, `collectionGroup('settings')` y borrar usuarios y tiendas.

## Riesgos de compatibilidad (probar en la app antes de desplegar)
No pude leer los archivos de `util/`, `network/`, `sync/` y `data/` (la ruta es demasiado profunda para el acceso a carpetas). Revisa especialmente estos flujos:
1. **Seguir tiendas, novedades y amistades** (los escribe código de `util/`/`data/` que no vi). Si al aceptar una amistad la app escribe en `users/{otro}/friends/{yo}`, sigue permitido. Si escribe `followed_stores` de otro usuario, ahora falla.
2. **Colaboradores sin email en su cuenta** (por ejemplo, solo teléfono): no podrán entrar, porque el colaborador se identifica por email.
3. **Registro sin conexión a Cloud Functions**: el plan B que busca teléfonos duplicados con `where('phone'…)` sobre `users` (`RegisterActivity.kt:645`, `ProfileSetupActivity.kt:319`, `AccountSettingsActivity.kt:1188`) ahora falla. Esa búsqueda permitía enumerar usuarios por teléfono; lo correcto es usar solo `claimUserIdentity`.
4. **Avisos de reserva rechazada** (`HotelBookingsActivity.kt:258`) no llevan `senderId`: siguen funcionando, pero conviene agregarlo.
5. **Invitados anónimos** ya no pueden crear pedidos, chats, reseñas ni solicitudes; la app ya les pide iniciar sesión en esos flujos.

## Pendiente (no se resuelve solo con reglas)
- **PII en `users/{uid}`** (email, teléfono, DNI, dirección, fcmToken): sigue legible documento por documento. Fase 2: moverla a `users/{uid}/private/*` y actualizar la app.
- **Plan PRO/VIP** (`subscription_status`, `subscription_tier`, `planTier`): sigue escribible por el cliente, porque `BillingManager` (que no pude leer) probablemente lo sincroniza. Hay que validar la compra en una Cloud Function con la Play Developer API y luego bloquear esos campos.
- **`getAuthorizedUserContact`** (`functions/index.js`): exigir amistad en ambos lados (`&&` en lugar de `||`).
- **`verification_requests/{uid}`** no tiene regla para el cliente (solo SuperAdmin). Si `VerificationRequestHelper` la crea desde la app, hoy ya falla.
- **Colaborador editando la configuración de la tienda**: hoy falla (solo el dueño escribe `settings`), igual que antes.
