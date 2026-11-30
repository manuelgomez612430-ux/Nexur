# Plan para reducir costos de Nexur / GoMezMart

**Objetivo:** pagar menos en Firebase, Vertex AI y Supabase sin que el usuario note ningún cambio: los
mismos datos, las mismas funciones y la misma velocidad o más.

**Regla de oro:** cada cambio tiene que ser invisible. Si una optimización obliga a esperar más o
esconde datos, no se hace.

Revisado el 30-11-2026 sobre la rama `fix/plan-estabilidad`.

---

## Diagnóstico: dónde se va el dinero

En una app así, casi todo el gasto suele estar en las **lecturas de Firestore**, que se cobran por
documento leído. Encontré cuatro patrones que crecen sin límite:

| # | Problema | Dónde | Por qué cuesta |
|---|---|---|---|
| 1 | Sincronización que vuelve a bajar todo el historial | `sync/BusinessRealtimeSyncEngine.kt` (25 listeners) | Cada colección (`sales`, `movement_logs`, `inventory`, `loans`…) se escucha **completa, sin filtro**. Los listeners se apagan a los 6 s de mandar la app al fondo. Si pasan más de 30 min, Firestore cobra al volver **todos los documentos de nuevo**. Un negocio con 10 000 ventas y movimientos paga unas 10 000 lecturas cada vez que abre la app, y la cifra sube cada día. |
| 2 | Directorio de usuarios entero en tiempo real | `data/UserDirectoryRepository.kt:59` (lo usan Chats y Buscar usuarios) | Escucha **toda** la colección `user_directory` sin filtro ni límite. Cada usuario que abre Chats lee a todos los usuarios de la app. El costo crece con usuarios × usuarios. |
| 3 | El Mercado lee cientos de documentos cada vez que se abre | `fragment/BuyerMarketplaceFragment.kt` | Lee hasta 200 tiendas, 3 × 150 productos (`collectionGroup`) y **500 reseñas** solo para calcular estrellas, que ya están guardadas en `averageRating` y `reviewCount`. Además tiene respaldos que recorren 40 tiendas × 50 productos y 25 tiendas × todas sus reseñas. Son **unas 1 000 lecturas o más por apertura y por comprador**. |
| 4 | Listeners duplicados | `SyncManager.kt` (51 listeners) | Repite las mismas colecciones que el motor nuevo. Hay que confirmar cuáles siguen activos; si los dos escuchan, se paga doble. |

**Otros gastos menores:**

- IA: el modelo de respaldo `gemini-4-hydrogen` es caro.
- Imágenes: Glide sin caché en disco en `StoreProfileActivity`, así que la misma foto se descarga una
  y otra vez desde Supabase.
- Funciones que se disparan en cada escritura de `users/{uid}`.
- Imágenes viejas de Cloud Functions guardadas en Artifact Registry.

---

## Fase 0: medir antes de tocar (1 día)

1. Consola de Google Cloud → **Facturación → Informes**, agrupado por **SKU**. Ver cuánto se va en
   Firestore Reads, Vertex AI, Cloud Functions, Artifact Registry y Logging.
2. Firebase → Firestore → **Uso**: lecturas por día. Anotarlo como línea base.
3. Crear **alertas de presupuesto** al 50 %, 80 % y 100 % del gasto mensual esperado.
4. Activar **Key Visualizer / Query Insights** de Firestore para confirmar qué consultas leen más.

Con esto sabremos qué fase da más ahorro real y podremos demostrarlo después.

---

## Fase 1: sincronización por cambios (delta sync) ⭐ mayor ahorro

> **Estado (30-11-2026): implementada; queda APAGADA hasta activarla.** El diseño cambió respecto del
> borrador de abajo:
> - **Sin borrado suave:** los borrados siguen siendo reales (el escritorio y las versiones viejas no
>   cambian). La función `onBusinessDocWritten` (functions/businessSync.js) deja cada borrado en
>   `users/{uid}/sync_deletions` y sella `syncServerAt` (hora del servidor) en lo que escriben versiones
>   viejas, el escritorio o el panel. Los registros se borran a los 30 días.
> - **Hora del servidor, no del teléfono:** la app escribe `syncServerAt` con `serverTimestamp()`
>   (`SyncCompatibilityPolicy.buildAdditiveSyncMetadata`) y consulta `syncServerAt > cursor - 5 min`.
> - **Motor:** `listenBusiness` en `BusinessRealtimeSyncEngine`, con cursores por cuenta y colección
>   (`DeltaSyncPlanner` / `DeltaSyncCursorStore`, con tests). Hace carga completa la primera vez, cada
>   25 días, si falla aplicar un lote o tras cerrar sesión o borrar datos. Los cambios de cada colección
>   se aplican en orden y el cursor avanza después de guardar en Room.
>
> **Pasos para activarla:**
> 1. `firebase deploy --only firestore:rules,firestore:indexes,functions` y esperar unas horas (las
>    escrituras nuevas quedan selladas).
> 2. Publicar la versión de la app.
> 3. Encender en `app_config/global` → `feature_flags.delta_sync = true`. Para probar primero, encenderla
>    solo en tu teléfono no es posible con este mecanismo, así que conviene hacerlo un día tranquilo y
>    mirar Crashlytics y las lecturas diarias.
> 4. Para apagarla basta `delta_sync = false`: se vuelve a la carga completa de siempre.

**Qué cambia:** en vez de escuchar la colección completa, cada listener pide solo lo que cambió desde
la última vez:

```kotlin
userRef.collection("sales")
    .whereGreaterThan("syncUpdatedAt", lastCursor["sales"])
    .addSnapshotListener { ... }
```

**Pasos:**

1. **Garantizar `syncUpdatedAt` en toda escritura**, desde la app, el escritorio y las funciones. El
   escritorio ya lo escribe; falta auditar la app (`SyncWorker` y los repositorios) y usar
   `FieldValue.serverTimestamp()` para no depender del reloj del teléfono.
2. **Rellenar los documentos antiguos que no tienen `syncUpdatedAt`**, con una función o script de
   una sola vez (`tools/firestore-admin.js` sirve de base).
3. **Borrado suave (tombstones):** hoy se borra de verdad y el listener se entera por
   `DocumentChange.REMOVED`. Con un filtro por fecha, los borrados ya no llegarían. Por eso:
   - Borrar = marcar `isDeleted=true` y actualizar `syncUpdatedAt`. El motor ya entiende
     `remote.isDeleted`.
   - Una función programada borra de verdad los tombstones de más de 90 días.
4. **Guardar un cursor por colección** en Room o DataStore, y reiniciarlo al cerrar sesión o cambiar
   de cuenta.
5. **Primera vez en un dispositivo** (cursor vacío): bajar todo una vez, igual que hoy. Después, solo
   cambios.
6. Aplicar lo mismo al **programa de escritorio** (`escritorio/src`).

**Para el usuario:** nada cambia; los datos siguen apareciendo al instante.

**Ahorro estimado:** del 80 al 95 % de las lecturas de la sincronización de negocios.

**Riesgo:** perder un borrado o un cambio. Se mitiga así:
- tests de `ConflictResolver` con tombstones;
- "sincronización completa" manual en Ajustes como red de seguridad;
- una pasada completa automática cada 30 días.

---

## Fase 2: directorio de usuarios bajo demanda

> **Estado (30-11-2026): implementada con otro enfoque; falta desplegar las funciones.**
> Chats y Buscar usuarios muestran el directorio completo desde Room, así que no se cambió a una
> búsqueda con límite (eso sí se habría notado). En su lugar:
> - `syncUserDirectoryOnWrite` solo escribe `user_directory` (y la identidad de las tiendas) si cambió
>   algo público. Antes reescribía en cada escritura de `users/{uid}`, y cada una la leían todos los
>   teléfonos con Chats abierto. La proyección está en `functions/userDirectory.js`, con tests.
> - La app escucha solo `updatedAt > cursor`. Hace una carga completa con poda cada 3 días, si Room
>   está vacío o al deslizar para refrescar en Buscar usuarios. Las cuentas borradas dentro de la
>   ventana de cambios se quitan al instante.
> - La parte de la app ahorra sola. La de las funciones ahorra al desplegar:
>   `firebase deploy --only functions`.

1. **Buscar usuarios:** reemplazar el listener global por una consulta de prefijo con límite, que se
   lanza mientras se escribe:
   `whereGreaterThanOrEqualTo("searchKey", q).whereLessThan("searchKey", q + "").limit(20)`,
   con una espera (debounce) de 300 ms.
2. **Chats:** escuchar solo los documentos de los contactos con los que hay conversación, con
   `whereIn` en grupos de 30, o leerlos una vez y guardarlos en Room con un tiempo de vida de 24 h.
3. **Función `syncUserDirectoryOnWrite`:** salir temprano si no cambió ningún campo público. Así no
   reescribe `user_directory` cuando solo se actualizó, por ejemplo, la última conexión.

**Para el usuario:** la búsqueda se siente igual o más rápida, porque ya no carga miles de perfiles.

**Ahorro estimado:** el costo pasa de crecer con usuarios² a ser constante por usuario.

---

## Fase 3: Mercado liviano

> **Estado (30-11-2026): implementada; falta desplegar.**
> - Funciones nuevas en `functions/marketplaceProducts.js` (índice `marketplace_products`, estrellas
>   calculadas en el servidor y limpieza diaria de lápidas). App: `util/MarketplaceProductIndex.kt` y
>   `BuyerMarketplaceFragment`.
> - Al reabrir el Mercado antes de 10 minutos se usa solo la caché. Sin índice, la app sigue con la
>   carga antigua, así que el usuario no nota nada.
>
> **Pasos para activarla:**
> 1. `firebase deploy --only firestore:rules,firestore:indexes,functions`
> 2. `node tools/backfill-marketplace-products.js` (simulación) y luego el mismo comando con `--write`.
> 3. Publicar la versión de la app. Las versiones viejas siguen funcionando igual.

1. **Estrellas:** usar `averageRating` y `reviewCount` del documento de la tienda, que ya existen.
   Una función `onDocumentCreated` en `reviews` mantiene esos totales al día. Se elimina la lectura
   de 500 reseñas y el respaldo por tienda.
2. **Productos:** crear el índice `marketplace_products`, mantenido por funciones como ya se hace con
   `marketplace_stores` en `functions/marketplaceIndex.js`. Solo guardaría productos que cumplen
   `ProductMarketplacePolicy` y los campos de la tarjeta. Las consultas:
   - van **paginadas** (24 por página, con más al hacer scroll);
   - reemplazan los 3 `collectionGroup(...).limit(150)` y el respaldo de 40 tiendas × 50 productos.
3. **Tiendas:** quitar el respaldo a `collectionGroup("settings")` cuando `marketplace_stores`
   responde.
4. **Caché con tiempo de vida:** mostrar al instante lo que hay en caché (`Source.CACHE`, como ya se
   hace) y pedir al servidor solo si pasaron más de 5 a 10 minutos o el usuario desliza para
   refrescar.

**Para el usuario:** el Mercado abre más rápido. El scroll infinito sustituye a la carga de golpe.

**Ahorro estimado:** de unas 1 000 lecturas por apertura a unas 30.

---

## Fase 4: limpiar listeners duplicados y apagados

1. Revisar qué métodos `startRealtime*Sync` de `SyncManager.kt` se siguen llamando. Borrar los que
   duplican `BusinessRealtimeSyncEngine`.
2. Asegurar que cada listener de pantalla (`StoreProfileActivity` con 11, `ProductDetailActivity` con
   8, `BuyerChatsFragment` con 16) se quite en `onStop` o `onDestroyView`. Si la pantalla no necesita
   tiempo real, cambiarlo por un `get()`.

---

## Fase 5: IA más barata con la misma calidad

> **Estado (30-11-2026): hecho lo que no cambia la experiencia.**
> - Nexi: como máximo 2 intentos cobrables (respuesta tardía, vacía o mal formada) antes del proxy;
>   antes eran hasta 6.
> - Escáner de boletas: si el modelo responde bien pero no hay un total legible, ya no se reintenta con
>   otros 5 modelos enviando la imagen otra vez. Máximo 2 intentos cobrables.
> - Proxy `nexiAiProxy`: solo acepta modelos flash o flash-lite (antes cualquier `gemini-*`, también
>   los caros). Si piden otro, usa los por defecto sin fallar.
> - Ya estaba hecho: el dictado de gastos se interpreta en el teléfono, sin IA.
> - No se hizo: cachear respuestas (los mensajes llevan los datos del negocio y casi nunca se repiten),
>   ni bajar el Estudio IA a 2 variantes (sí se notaría).

1. **Nexi y el lector de gastos:** dejar `gemini-3.5-flash-lite` como modelo único por defecto, que
   ya es el primero de la lista. Usar `gemini-4-hydrogen` solo si flash-lite falla dos veces, o solo
   para planes de pago, controlado por Remote Config (`AppRemoteConfigGuard`).
2. **`ExpenseSmartParser`:** intentar primero el análisis local con expresiones regulares (monto,
   fecha, categoría) y llamar a la IA solo si no se entiende el texto.
3. **Respuestas repetidas:** cachear en el servidor (`ai_cache/{hash}`, 24 h) las preguntas idénticas
   y frecuentes de Nexi.
4. Ajustar `maxOutputTokens` a lo que realmente se muestra.
5. **Estudio IA:** ya tiene límite (6 al día, solo Empresarial). Opcional: generar 2 variantes en vez
   de 3, con un ahorro del 33 %.

---

## Fase 6: imágenes y almacenamiento

> **Estado (30-11-2026): hecha.**
> - Miniaturas: las fotos nuevas se suben también a 480 px (`..._v2_t.webp`, unos 10-20 KB contra
>   50-65 KB). Las tarjetas del Mercado, de la tienda, de favoritos, del historial, del carrito y de
>   vistos recientemente cargan la miniatura; el detalle usa la foto completa. La URL se deduce del
>   nombre (`ProductImageThumbnails`), sin campos nuevos. Las fotos viejas se ven igual que antes, y
>   si una miniatura falla se carga la foto completa. Al borrar o reemplazar una foto se borra también
>   su miniatura.
> - `GlideHelper.loadImageWithProgressBar` descargaba dos veces cada imagen remota (la "vista previa"
>   pedía la misma URL completa). Ahora la vista previa solo se usa con archivos locales.
> - El punto 1 de abajo no aplicaba: los `DiskCacheStrategy.NONE` de `StoreProfileActivity` son de
>   archivos locales o base64, que no se descargan; las URLs remotas ya usaban caché.
> - Costo: el almacenamiento en Supabase crece ~25 % por foto nueva (la miniatura), a cambio de unas 3
>   veces menos descarga en las listas, que es lo que más se repite.

1. Quitar `DiskCacheStrategy.NONE` en `StoreProfileActivity`. Para que una foto actualizada no se vea
   vieja, versionar la URL (`?v=updatedAt`) o usar `signature(ObjectKey(updatedAt))`.
2. **Miniaturas:** subir también una versión de 320 px para tarjetas y listas, y dejar la de
   1080 px solo para el detalle. Baja mucho la transferencia (egress) de Supabase.
3. Seguir comprimiendo en WebP, como ya se hace.

---

## Fase 7: infraestructura (costos invisibles)

> **Estado (30-11-2026):**
> - Hecho: `maxInstances` en las funciones HTTP (`nexiAiProxy` 20, `generateProductStudioPhotos` 10,
>   `resolveApproximateLocation` 20, `nexiHotelAgent` 3).
> - Hecho: `nexiHotelAgent` exige sesión. Antes bastaba una cabecera que cualquiera puede copiar para
>   gastar la clave de Gemini, y la app ya no lo usa.
> - Pendiente (lo ejecuta el dueño del proyecto): limpieza de imágenes de funciones con
>   `firebase functions:artifacts:setpolicy --days 7`.
> - Logs: las funciones escriben poco (8 `console.log`), no vale la pena tocarlas.
> - App Check obligatorio: se activa en la consola de Firebase, pero antes hay que revisar en
>   App Check → Métricas que casi todo el tráfico sea "verificado". Si no, se cortaría a usuarios
>   reales.

1. **Artifact Registry:** poner una política de limpieza que guarde solo las últimas 2 imágenes de
   cada función. Cada `firebase deploy` acumula imágenes que se cobran por mes.
2. **Cloud Logging:** bajar los `console.log` de las funciones de alto tráfico (como
   `sendPushNotificationOnNewMessage`) y poner la retención en 7 a 30 días.
3. **Functions:** confirmar que ninguna tiene `minInstances > 0` (hoy ninguna lo tiene), y fijar
   `maxInstances` en las de IA para cortar abusos.
4. **App Check en modo obligatorio** en Firestore, Functions y Storage, para que nadie fuera de la
   app consuma la cuota.

---

## Orden recomendado

| Orden | Fase | Esfuerzo | Ahorro esperado | Riesgo |
|---|---|---|---|---|
| 1 | 0. Medir y crear alertas | 1 día | — (protege) | Ninguno |
| 2 | 7. Artifact Registry, logs, maxInstances | 1 día | Bajo o medio | Muy bajo |
| 3 | 3. Mercado liviano | 3–4 días | **Alto** | Bajo |
| 4 | 2. Directorio bajo demanda | 2 días | **Alto** al crecer | Bajo |
| 5 | 1. Delta sync + tombstones | 5–7 días | **Muy alto** | Medio (con tests) |
| 6 | 4. Listeners duplicados | 1–2 días | Medio | Bajo |
| 7 | 5. IA | 1–2 días | Medio | Bajo |
| 8 | 6. Imágenes | 1–2 días | Medio (Supabase) | Bajo |

El Mercado y el directorio van antes que la sincronización por cambios porque son más simples y no
tocan datos del negocio. La sincronización por cambios es el ahorro mayor, pero necesita tests de
migración y de conflictos antes de salir.

## Cómo comprobar que el usuario no nota nada

- Tests unitarios del motor de sincronización: alta, edición, borrado offline y conflicto, con y sin
  cursor.
- Probar con dos teléfonos y el escritorio a la vez: un cambio en uno aparece en los otros.
- Publicar con **Remote Config** (bandera `delta_sync_enabled`) a un 10 %, luego al 50 % y luego al
  100 %, mirando Crashlytics y las lecturas por día.
- Comparar las lecturas diarias con la línea base de la Fase 0.
