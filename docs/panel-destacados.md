# Prompt para el panel web: sección "Destacados pagados"

Copia todo lo que está debajo de la línea y pégalo en la IA que trabaja en el panel (SuperAdmin).

---

Agrega al panel de SuperAdmin de GoMezMart una sección nueva llamada **"Destacados pagados"**, en el menú junto a la moderación del Mercado. Usa el mismo estilo, los mismos componentes y la misma forma de llamar a Cloud Functions que ya usa el panel (Firebase `httpsCallable`, región `us-central1`, proyecto `naxor-9d571`). No leas ni escribas `featured_campaigns` directo en Firestore: todo va por las dos funciones de abajo, que ya están desplegadas y solo aceptan SuperAdmin.

## Qué es

Cualquier negocio (tienda, hotel o préstamos) puede pagar desde la app para salir en la fila "⭐ Destacados" de **todo el Mercado** (no solo de su ciudad; la fila muestra hasta 12 a la vez y rota al azar):
- **Producto** (`kind: "PRODUCT"`): un producto o un tipo de habitación.
- **Página** (`kind: "PAGE"`): la página completa del negocio.

Pagan 7 o 30 días con créditos IA (2 créditos por 7 días, 8 por 30) o con Google Play (S/5.90 por 7 días y S/17.90 por 30 días; tras el 15 % de Google quedan ≈ S/5 y ≈ S/15). La campaña sale al instante (`review: "PENDING"`); el panel la revisa después. Si la quitas, el sistema devuelve los créditos y avisa al dueño con el motivo.

## Funciones

### 1. `adminListFeaturedCampaigns`

Entrada (todo opcional):
```json
{ "review": "PENDING" | "APPROVED" | "REJECTED", "status": "ACTIVE" | "REMOVED" | "EXPIRED", "limit": 100 }
```
`limit` va de 1 a 300 (por defecto 100). Respuesta: `{ campaigns: [...] }`, ordenadas de la más nueva a la más antigua. Cada campaña trae:

| Campo | Qué es |
|---|---|
| `id` | id de la campaña (`PRODUCT_{productKey}` o `PAGE_{uid}_{RUBRO}`) |
| `ownerUid` | dueño del negocio |
| `kind` | `PRODUCT` o `PAGE` |
| `businessType` | `PRODUCTS`, `HOTEL` o `LOANS` |
| `targetId`, `targetName`, `targetPhotoUrl` | qué se destaca (nombre y foto) |
| `storeName`, `city`, `zoneKey` | negocio y ciudad del negocio (solo informativo: el destacado sale en todo el Mercado) |
| `status` | `ACTIVE`, `REMOVED` o `EXPIRED` |
| `review` | `PENDING`, `APPROVED` o `REJECTED` |
| `reviewReason`, `removedReason` | motivo del panel / por qué se quitó |
| `paidWith` | `CREDITS`, `PLAY`, `MIXED` (ambos) o `ADMIN` (creada a mano) |
| `paidDays`, `purchasesCount` | días pagados en total y cuántas compras (las extensiones suman) |
| `creditsPaid` | `{ plan, reward, purchased }` créditos aún devolvibles |
| `playOrders` | lista de pedidos de Google Play (`orderId`, `productId`, `days`, `at`) |
| `manualPlayRefundNeeded` | `true` si se quitó y tenía pagos por Google Play: hay que reembolsar a mano en Play Console |
| `startsAt`, `featuredUntil`, `createdAt` | fechas en milisegundos |
| `impressions`, `clicks` | vistas y clics en el Mercado |

### 2. `adminReviewFeaturedCampaign`

Entrada:
```json
{ "id": "<id de la campaña>", "decision": "APPROVE" | "REJECT", "reason": "texto" }
```
- `REJECT` exige `reason` de 5 a 300 caracteres. Quita el destacado al instante, devuelve los créditos a la billetera del dueño, le envía un mensaje y una notificación con el motivo y marca `manualPlayRefundNeeded` si hubo pagos por Google Play.
- `APPROVE` marca la campaña como revisada. Si estaba quitada por rechazo y aún le queda tiempo, vuelve a mostrarse.
- Respuesta: `{ ok, id, decision, refunded, manualPlayRefundNeeded?, wallet? }`.
- Errores llegan como `HttpsError` con mensaje en español (`invalid-argument`, `not-found`, `permission-denied`): muéstralos tal cual.
- Cada decisión queda en `admin_audit_logs` (`APPROVE_FEATURED` / `REJECT_FEATURED`) automáticamente.

## Pantalla

1. **Filtros arriba**: pestañas o chips "Por revisar" (`review: PENDING`, la vista por defecto), "Activos" (`status: ACTIVE`), "Quitados" (`status: REMOVED`), "Vencidos" (`status: EXPIRED`) y "Todos". Un buscador local por nombre, negocio o ciudad sobre lo ya cargado.
2. **Contadores** arriba: cuántas por revisar, activas y con reembolso de Play pendiente.
3. **Lista / tabla** con: foto, nombre, tipo (Producto / Página) y rubro (Tienda / Hotel / Préstamos), negocio, ciudad, estado y revisión con colores, cómo pagó (créditos o Google Play), días y "vence el …", vistas, clics y CTR (`clicks / impressions`).
4. **Detalle** al tocar una fila: todos los campos, los pedidos de Google Play y botones:
   - **Aprobar** (verde): llama `APPROVE` sin pedir motivo.
   - **Quitar** (rojo): abre un diálogo que exige motivo (mínimo 5 caracteres, con ejemplos: "Foto engañosa", "Producto prohibido", "Precio falso") y advierte "Se devolverán los créditos y se avisará al dueño". Llama `REJECT`.
5. **Aviso de Google Play**: si `manualPlayRefundNeeded` es `true`, muestra una franja ámbar "Reembolsar en Play Console" con los `orderId` y un botón para copiarlos. El panel no reembolsa Play solo.
6. Tras aprobar o quitar, recarga la lista y muestra un toast con el resultado (ej. "Quitado. Se devolvieron 8 créditos.").
7. Botón "Actualizar" y estado vacío amable ("No hay destacados por revisar").

## Reglas

- No cambies las funciones ni las reglas de Firestore; solo consúmelas.
- Textos en español, fechas en hora de Lima.
- No muestres el `ownerUid` completo en la tabla (solo en el detalle, con botón copiar).
