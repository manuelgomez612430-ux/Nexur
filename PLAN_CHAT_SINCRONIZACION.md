# Plan: chat, notificaciones y sincronización confiables

Fecha: 2026-11-30 · Rama base: `fix/plan-estabilidad`

Objetivo: que un mensaje llegue en menos de 2 segundos con la app abierta o cerrada, siempre en orden,
que los chats y los datos del hotel coincidan en todos los dispositivos, y que lo que el usuario borra
no vuelva a aparecer ni se le pida recuperarlo.

---

## 1. Diagnóstico: qué causa cada problema

| Síntoma | Causa en el código |
|---|---|
| **Los mensajes tardan en enviarse / se quedan con 1 check** | El push de chat se manda con bloque `notification` + `data` (`functions/index.js`, `onChatInboxMessageCreated`). Con la app en segundo plano, Android muestra la notificación por su cuenta y **no llama a `onMessageReceived`**: el teléfono que recibe no descarga el mensaje ni confirma la entrega hasta que alguien abre la app. El emisor ve 1 check durante minutos. |
| | El buzón (`chat_inbox/{uid}/pending`) solo se escucha mientras una pantalla de chats está abierta (`ChatRelayManager.startInboxRelayListener`, conteo de referencias). Fuera de esas pantallas todo depende del push que, por lo anterior, no llega a la app. |
| | La recepción descarga la imagen **antes** de guardar el mensaje (`processPendingDocuments`): una foto lenta frena todos los textos que vienen detrás. |
| | Solo se guarda **un** `fcmToken` por usuario: si la cuenta está en dos teléfonos (dueño + recepción), solo el último que inició sesión recibe avisos. |
| **Mensajes desordenados** | La hora de cada mensaje es la del reloj del teléfono que lo envía (`System.currentTimeMillis()` en `sendDirectMessage`). Si un teléfono tiene la hora adelantada o atrasada, sus mensajes se intercalan mal con los del otro (la lista se ordena por `timestamp`). |
| | Cada envío se lanza en paralelo (`lifecycleScope.launch` por mensaje en `ChatActivity`): una foto que sube lento llega después de textos escritos más tarde. |
| **Los chats no se sincronizan bien** | Tres caminos procesan el buzón **a la vez** sin un candado común: el listener, el push (`pullPendingInboxNow`) y `ChatRelayPullWorker`. Cada uno lee el chat, suma y guarda (`unreadCount`, último mensaje): cuando coinciden, uno pisa al otro y se pierden contadores o vistas previas. |
| | El listener global de `chat_status` reprocesa **todos** los chats en cada cambio de cualquiera de ellos (`applyChatStatusBatch` recibe `snap.documents`, no solo los cambios): lento y caro con muchos chats. |
| **Borro un chat y Nexi me pide sincronizar** | El aviso de Nexi aparece si la lista de chats está vacía (`BuyerChatsFragment.refreshCloudSyncHintBanner`): borrar los chats propios activa el mismo aviso que una reinstalación. |
| | El borrado solo queda en la base local (`isDeletedLocally`, `deleteChatLocally`). La recuperación desde la nube se ejecuta con `forceFullRecovery = true` e ignora el vaciado (`localSafeCleared = 0`), así que **lo borrado vuelve**, y en otro dispositivo o tras reinstalar reaparece todo. |
| | Si la base de mensajes queda en 0, `runSilentRecoveryIfLocalEmpty` restaura sin preguntar. |
| **Datos del hotel no se sincronizan** | Las habitaciones usan `lastCleaned` (fecha de limpieza) como "fecha de última edición" para resolver conflictos (`attachHotelListeners`). `HotelBookingEntity` y otras no tienen `updatedAt`: entre dos dispositivos gana el que escribió último, aunque su dato sea más viejo. |
| | Al subir, `syncHotelBookingToCloud` marca `isSynced = true` sobre el objeto que se envió y lo guarda entero: si el usuario editó la reserva mientras se subía, esa edición se pierde. |
| | Con `delta_sync` apagado (valor por defecto), cada vez que se abre una pantalla de gestión se vuelven a leer todas las colecciones del hotel completas; y el motor se detiene 6 s después de pasar a segundo plano, así que la recepción no ve lo que cambió en el teléfono del dueño hasta volver a abrir. |

---

## 2. Arquitectura objetivo

Principio: **una sola puerta de entrada y una sola puerta de salida**, en orden y sin repetir trabajo.

```
ENVÍO                                         RECEPCIÓN
─────                                         ─────────
UI ──► Room (PENDING, seq local) ──►          push data-only ─┐
        Cola de salida (1 por chat, FIFO)     listener abierto ├──► Procesador único (Mutex)
        ──► Firestore chat_inbox/{otro}       WorkManager ─────┘    ├─ guarda texto YA
        ──► SENT ✓                                                  ├─ imagen en 2º plano
                                                                    ├─ ACK entrega ✓✓
Cloud Function onCreate ──► push data-only a TODOS los dispositivos └─ notificación propia
```

### 2.1 Envío ordenado y rápido
1. **Cola de salida única por chat.** `sendDirectMessage` solo guarda en Room (estado `PENDING`) y avisa
   a una cola (`ChatOutbox`) que entrega los mensajes de un chat **uno detrás de otro** (un `Mutex` por
   `chatId`). La pantalla ya no lanza un envío en paralelo por mensaje.
2. **Las fotos no bloquean.** Si un mensaje lleva foto, la cola sube la foto y entrega ese mensaje; los textos
   siguientes esperan su turno (así se conserva el orden en que se escribieron). La burbuja de la foto muestra
   el progreso.
3. **Quitar trabajo del camino del envío:** la migración de base de datos se hace una sola vez al iniciar la app,
   no en cada mensaje.
4. **Idempotencia:** el `messageId` (UUID) ya es la clave del documento; reintentar nunca duplica.

### 2.2 Orden correcto entre dos teléfonos
1. **Hora corregida.** Al iniciar sesión se calcula la diferencia entre el reloj del teléfono y el del servidor
   (escritura de `serverTimestamp()` en `users/{uid}/private/clock` y comparación). Cada mensaje guarda
   `sentAt = hora local + diferencia`. Así un teléfono con la hora mal no desordena la conversación.
2. **Número de secuencia por remitente** (`seq`, creciente por chat y por remitente). El orden en pantalla
   pasa a ser `(sentAt, senderId, seq)`: dos mensajes del mismo remitente nunca se invierten.
3. Migración: los mensajes antiguos sin `seq` siguen ordenándose por `timestamp` (compatible).

### 2.3 Recepción confiable (app abierta o cerrada)
1. **Push solo de datos** (`data` sin bloque `notification`, prioridad alta). Así **siempre** se ejecuta
   `onMessageReceived`, que descarga el mensaje, confirma la entrega (✓✓) y crea la notificación.
   Las versiones viejas de la app ya saben mostrar la notificación desde `data`, así que el cambio en el
   servidor no las rompe.
2. **Procesador único** (`InboxProcessor`) con un `Mutex` global por usuario: listener, push y WorkManager
   llaman al mismo procesador; nunca procesan dos lotes a la vez. Las actualizaciones del chat (no leídos,
   último mensaje) se hacen en una transacción de Room.
3. **Texto primero, imagen después:** se guarda el mensaje con la miniatura/URL temporal y la descarga de la
   foto va a un `Worker` aparte que actualiza la burbuja al terminar.
4. **Listener del buzón activo toda la sesión** mientras la app está en primer plano (no solo en pantallas de
   chat), y `chat_status` aplicando solo `documentChanges`.

### 2.4 Notificaciones profesionales
1. **Varios dispositivos por cuenta:** `users/{uid}/devices/{deviceId}` con `{token, platform, updatedAt}`.
   La función envía a todos con `sendEach` y borra los tokens que FCM marca como inválidos.
2. **Una notificación por chat** (estilo conversación, `MessagingStyle`): varios mensajes del mismo contacto se
   agrupan; se cancela al abrir el chat o leerlo en otro dispositivo.
3. **Respeta chats silenciados y bloqueados** también en el servidor (no se envía push a quien silenció).
4. **Respuesta rápida desde la notificación** pasa por la misma cola de salida (`DirectReplyReceiver`).

### 2.5 Borrar significa borrar
1. **Marca de borrado sincronizada** (*tombstone*): al borrar o vaciar un chat se guarda
   `users/{uid}/private/chat_prefs.deleted[chatId] = deletedAt` (y en la copia de seguridad).
2. **Toda recuperación respeta la marca:** se descartan los mensajes con `timestamp <= deletedAt`, también
   con `forceFullRecovery`. Un mensaje **nuevo** posterior vuelve a abrir el chat (como WhatsApp).
3. **El aviso de Nexi solo aparece cuando corresponde:** primera vez en este dispositivo (reinstalación o
   teléfono nuevo) **y** existe historial en la nube. Nunca porque la lista esté vacía tras borrar.
   Se elimina la restauración silenciosa automática cuando la base queda en 0 por borrado del usuario.
4. Opción explícita en Ajustes de chat: "Recuperar chats borrados" (por si el usuario se arrepiente).

### 2.6 Hotel: sincronización entre dueño y recepción
1. **`updatedAt` real en todas las entidades del hotel** (habitaciones, reservas, clientes, cargos, pagos,
   mantenimiento, herramientas), que se actualiza en cada edición. La resolución de conflictos usa ese campo
   (dejar de usar `lastCleaned`).
2. **Marcar como sincronizado sin pisar ediciones:** `UPDATE … SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt`.
   Si cambió mientras subía, queda pendiente y se vuelve a subir.
3. **Cola de subida persistente** (la misma idea que el chat): en vez de lanzar un `syncScope.launch` por
   cambio, se encolan y un `Worker` los sube en orden con reintentos.
4. **Activar `delta_sync`** de forma gradual (ya existe la bandera y el motor): primero en cuentas de prueba,
   luego al 100 %. Reduce lecturas y acelera la apertura.
5. **Mantener el listener del hotel mientras la app está abierta** en cualquier pantalla del negocio, y un
   push de datos `business_sync` cuando otro dispositivo cambia algo, para que la recepción se entere sin abrir.

---

## 3. Fases de trabajo (en orden de impacto)

Cada fase se puede publicar sola y se puede revertir sola.

| Fase | Qué incluye | Resultado visible | Esfuerzo |
|---|---|---|---|
| **1. Push y entrega** | Push solo de datos; tokens por dispositivo; procesador único con Mutex; texto antes que imagen | Los mensajes llegan y marcan ✓✓ con la app cerrada; se acaban los contadores perdidos | 2–3 días |
| **2. Borrado respetado** | Tombstone sincronizado; recuperación que lo respeta; nuevo criterio del aviso de Nexi | Borrar no vuelve a pedir sincronizar ni resucita chats | 1–2 días |
| **3. Orden y cola de salida** | Cola FIFO por chat; hora corregida; `seq`; migración de orden | Mensajes siempre en el orden escrito, en ambos teléfonos | 2–3 días |
| **4. Notificaciones agrupadas** | `MessagingStyle` por chat, cancelar al leer, silenciados en servidor | Una notificación limpia por conversación | 1–2 días |
| **5. Hotel** | `updatedAt` + migración Room; marcado seguro; cola de subida; `delta_sync` gradual; push `business_sync` | Dueño y recepción ven lo mismo en segundos | 3–4 días |
| **6. Limpieza** | Quitar caminos duplicados (`pullPendingInboxNow` en varios sitios, `direct_chats` heredado), métricas | Menos código y menos lecturas | 1–2 días |

---

## 4. Cómo se verifica

- **Pruebas unitarias** (JVM): orden `(sentAt, senderId, seq)`, fusión de mensajes, tombstone vs. recuperación,
  resolución de conflictos del hotel por `updatedAt`, procesador único con lotes concurrentes.
- **Pruebas de reglas** (`firestore-tests`): `devices`, `private/chat_prefs`, `private/clock`.
- **Prueba manual con 2 teléfonos** (lista fija en cada fase):
  1. A envía 10 mensajes rápidos + 1 foto en medio con B con la app cerrada → B recibe en orden, A ve ✓✓ en < 5 s.
  2. Teléfono B con la hora adelantada 10 min → el orden sigue correcto.
  3. B borra el chat → no reaparece, no hay aviso de Nexi; A escribe de nuevo → el chat vuelve solo con lo nuevo.
  4. Misma cuenta en 2 teléfonos → ambos reciben la notificación; leer en uno la quita del otro.
  5. Hotel: la recepción hace check-in sin conexión, el dueño edita la misma habitación → al reconectar gana la
     edición más reciente y ninguna se pierde sin aviso.
- **Métricas** (Analytics/Crashlytics): tiempo envío → ✓✓, mensajes que quedan en `PENDING` > 1 min,
  errores del procesador, lecturas de Firestore por sesión.

## 5. Riesgos y compatibilidad

- **Versiones viejas de la app:** el push solo de datos funciona con ellas (ya leen `data`). Los campos nuevos
  (`seq`, `sentAt`) son opcionales: las versiones viejas los ignoran y siguen usando `timestamp`.
- **Cambio de esquema de Room** (hotel `updatedAt`, mensajes `seq`/`sentAt`): migraciones explícitas con prueba de
  migración, sin borrar datos.
- **Costo:** la fase 1 y `delta_sync` reducen lecturas; los tokens por dispositivo agregan escrituras mínimas.
- **Despliegue:** funciones y reglas primero (compatibles con la app actual), luego la versión de la app.
