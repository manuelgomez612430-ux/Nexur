# GoMezMart: avances con Claude (contexto para Antigravity)
Fecha: 11 dic 2026. Proyecto: `C:\Users\Willyam\StudioProjects\Nexur`, rama `feature/hospedajes-mercado`. Firebase: `naxor-9d571`.

## 1. Estado ahora mismo (leer primero)
- Versión en `app/build.gradle.kts`: **1.5.84 (97)**, cambio **sin commit**. Manuel genera el .aab él mismo; no generarlo.
- Commits locales **sin push**: `3a29b67`, `78bc162` (arreglos de Inventario). Todo lo anterior hasta `4fd3b75` ya está subido.
- **Por probar en el celular:** Chat del negocio (`440b971`, `f57886e`), Rendimiento (`3b5bb55`) e Inventario (`4fd3b75`, `3a29b67`, `78bc162`).
- **Cuando la versión nueva esté publicada en Play:** subir `min_version_code` (hoy 85) a esa versión, activar App Check estricto (`NEXUR_ENFORCE_APP_CHECK`, la app manda token desde la v91) y aplicar `supabase/storage-policies.sql` (incluye `hotel_extras`).
- Regla Firestore que oculta páginas en borrador: lista, pero sin activar.
- AdMob: falta vincular la tienda cuando la app pase a producción (hoy está en prueba cerrada).

## 2. Reglas de Manuel (respetarlas siempre)
- Mejorar el diseño actual, **no rediseñar desde cero**. Usar los **íconos 3D propios** (`res/drawable/ic_gm3d_*.xml`), la cabecera morada curva y la barra Inicio · Mensajes · Productos · Rendimiento · Interfaz.
- Marcos por plan: dorado = Empresarial, azul = PRO. No poner la píldora de plan en la cabecera de la página.
- Todo panel informativo nuevo lleva un botón "Ocultar" visible y una pastilla para volver a mostrarlo (estilo `App.InfoPanelHideButton`, ícono `ic_info_panel_hide`).
- Lo básico es gratis y lo avanzado es para los planes de pago, con vista previa bloqueada.
- La app nunca abre un sistema que el usuario no tenga instalado, y desinstalar un sistema no deja rastro.
- No se permite pagar más que la deuda (validación central en `PaymentGuard`).
- Nexi siempre animado mientras trabaja.
- Play Console y AdMob: solo lectura. Las reglas y migraciones se despliegan con confirmación; las Functions ya probadas se pueden desplegar.

## 3. Lo hecho, por área (commits)
**Caja y deudas (8 dic):** control de caja nuevo `42db4e7`; control de deudas nuevo `2df45ab`; login que mandaba a "Registrar" con mala señal `f8cace0`.

**Mercado (9-10 dic):**
- Anuncio nativo AdMob cada 14-16 productos (máximo 3 por sesión) `091d998`, `17258e4`; unidad real `Marketplace_Native` `3fa0e18`.
- Destacados pagados en todo el Mercado (créditos IA o Play a S/5.90 / S/17.90), con fila, "Ver todos", búsquedas, categorías y métricas: `bb27eb8`, `2360d2c`, `19e15f8`, `ca68f29`, `fa49fea`, `cf749ef`, `17b9850`, `be09cbb`.
- Carga progresiva y filtros `c946d23`; costos de Firestore acotados `9478dcd`, `f6154ff`.

**Planes, IA y seguridad (9 dic):**
- 5 planes con cuotas, RTDN de Play Billing y colaboradores por plan `a8a5571`, `1890ed6`.
- Precios S/19.90 / 29.90 / 89.90 / 179.90 y packs IA 30/90/210 sin bono `af26b1c`, `b1d3436`, `65455ac`.
- Prueba gratis IA de 3 créditos, solo para dueños de negocio `fdf69d9`, `6446ad1`.
- App Check: token de Play Integrity con espera y reintento `e70a592`, `bfc8a42`.

**Chat (9-10 dic):** ✓✓ fiable, reintentos, push después de entregar: `6c75bf5`, `f56d493`, `efbcc54`, `d24658a`, `a5a1765`. Chat del negocio con pestañas Personal | Negocio y `business_inbox` en el servidor: `440b971`, `f57886e` (v1.5.83).

**Pedidos confiables (10 dic, desplegado):** perfil de comprador con correo verificado (SMS opcional) y nombre real; `placeOrder` en el servidor; carrito con varias tiendas; entrega según la tienda (retiro, delivery local, nacional o global); reputación y "No se presentó". Commits: `298cf0f`, `5769b19`, `c26d86e`, `7f2f6a8`, `a0ddeaa`, `ed5ef7a`, `c72c712`, `8b6740b` (v1.5.82).

**Equipo y colaboradores:** entrada solo con código o QR del dueño; tareas y pagos al personal `1dc7cbe`; el colaborador ve pedidos y reservas `2a3e505`, `12e776e`; se quitó la pantalla vieja "Buscar negocio" `4e73053`.

**Verificación:** 30 días de gracia después de vencer el plan `972c822`.

**Rendimiento (11 dic):** rediseño por sistema (tienda, hospedaje, préstamos). Abre en "Este mes" con comparación; lo avanzado es PRO. Paquete `performance/` (`BasePerformanceFragment`, motores `*PerformanceEngine`, `PerformanceUi`). Commit `3b5bb55`.

**Inventario (11 dic):** resumen del valor, chips por estado, ficha rápida ± con motivo; Reponer, Conteo y PDF son PRO. Paquete `inventory/` (`InventoryInsights`, `StockOps`, `QuickSheet`, `ProSheets`). Commits `4fd3b75`, `3a29b67`, `78bc162`.

## 4. En curso: interfaz más moderna (aprobada por Manuel el 11 dic)
Maqueta: https://claude.ai/artifact/AMvqmUsG7Q9H9Za7xi1dse (6 pantallas). Orden de trabajo:
1. ✅ **HECHO** (`9da5dba`: costo junto al precio con ganancia en vivo, descripción solo en Para Mercado, Estudio IA con Nexi visible). "Redactar con Nexi" ya estaba (`btnGenerateDescriptionAi`). ✅ 3 pasos de "Para Mercado" (`0aae0b2`): barra de pasos + Atrás/Siguiente; paso 1 fotos, Estudio IA, datos, categoría, descripción y tipo; paso 2 detalles del tipo (se salta si el tipo no tiene); paso 3 envío de la tienda (resumen + editor `ProductStoreLogisticsDialog`), "Destacar al publicar" (abre `FeaturedPromoteActivity` con el producto marcado y 7/30 días) y Más detalles con avisar a seguidores. Guardar funciona en cualquier paso. Rápido y edición siguen en una pantalla. Por probar en el celular.
   **Nuevo producto** (`AddProductActivity.kt`, `activity_add_product.xml`, `view/ProductTypeFormController`):
   - Costo junto al precio, con la ganancia en vivo (hoy está escondido y ningún producto de Manuel tiene costo).
   - La descripción solo se pide en "Para Mercado".
   - Estudio IA con Nexi bien visible, más "Redactar con Nexi".
   - En "Para Mercado", 3 pasos: (1) fotos y datos, (2) detalles del tipo, (3) envío, destacar al publicar, avisar a seguidores y Más detalles.
2. ✅ **HECHO** (`f2603c8`: "▲/▼ N% vs ayer" en la venta de hoy; panel "Para hoy" con pedidos por enviar (conteo en Firestore: PENDING, ACCEPTED, READY_FOR_PICKUP) y agotados (Room), con Ocultar y pastilla "Para hoy (N)", estado en AppPrefs `home_para_hoy_hidden`; etiquetas ABIERTA/CERRADA en Caja y "N NUEVOS" en Delivery). ✅ `6615401`: número rojo de deudores con cobro vencido o de hoy (Room) y "N visitas esta semana" en la tarjeta de la página (`store_metrics/{uid}_PRODUCTS/days`, máx. 7 lecturas, caché 1 h). Por probar en el celular.
   **Inicio de Tienda** (`fragment_home.xml`, `HomeFragment.kt`): venta comparada con ayer, panel "Para hoy" (pedidos por enviar y agotados) con Ocultar, etiquetas en vivo en Caja, Delivery y Deudores, y visitas de la página.
3. ✅ **HECHO** (`a1a2dcc`). Hospedaje: panel "HOY" (celeste) con "N reservas nuevas por confirmar" (de `booking_requests` PENDING, el mismo aviso de Reservas) y "N salidas hoy" (alojados con salida hasta hoy, Room), Ocultar y pastilla "Hoy (N)" (AppPrefs `home_hotel_hoy_hidden`); las 4 herramientas en una sola fila con ícono arriba. Préstamos: "N cobros · S/ X en total" y hasta 2 nombres con monto (vencidos primero, misma regla que Cobranzas, solo lo que vence hasta hoy); herramientas en cuadrícula 3 x 2. "Clientes" no estaba duplicado en el layout de esta pantalla (revisar dónde lo vio Manuel). Ayudante común: `util/TodayPanel.kt`. Por probar en el celular.
   **Hospedaje** (`fragment_hotel_home.xml`) y **Préstamos** (`fragment_loans_home.xml`): herramientas en un bloque compacto; "¿A quién cobramos hoy?" con los 2 primeros nombres; panel "Hoy".
4. ✅ **HECHO** (`ec84e4f`): el Mercado muestra 4 tarjetas grises con pulso suave mientras carga (reemplazan a "Cargando mercado…") y, si hay caché local, enseña los productos de inmediato. ✅ `ff39185`: Local/Nacional/Global dentro de la hoja del botón de ubicación; la barra `cardMarketScopeBar` quedó oculta.
   **Mercado** (`fragment_buyer_marketplace.xml`): tarjetas grises mientras carga (hoy queda en blanco de 8 a 10 s) y la zona dentro del botón de ubicación.

Errores vistos en el emulador (por arreglar):
- ✅ (`a1a2dcc`) El botón flotante de Nexi tapa "Abrir página", "Cuentas" y "Más detalles": se agregó espacio inferior al contenido en Tienda, Hospedaje, Préstamos y Nuevo producto.
- ✅ en Mercado y Hotel (`ec84e4f`): el contenido pasa por debajo de la barra de estado. Mercado: el velo se vuelve opaco y toma el alto real de la barra. Hotel: velo morado que aparece al desplazar. Inventario queda para el otro trabajo.
- ✅ (`ec84e4f`) "¡Tu sistema ha sido activado!" salía cada vez que se cambiaba de sistema: `DynamicModuleManager` ya no reinicia el aviso cuando el sistema ya estaba activado (vuelve a salir solo tras desinstalar y reinstalar).
- ✅ (`6bf74b0`) El nombre pasaba a "MI TIENDA" al volver de otro sistema: al cambiar de sistema se guardaba el nombre de la lista aunque viniera vacío, y la descarga de ajustes copiaba nombres vacíos de la nube. Ahora solo se guardan nombres válidos (`isMeaningfulBusinessName`).
- ✅ (`d020ab5`) "Clientes" salía dos veces en Préstamos (cuadro de Herramientas y pestaña de abajo): el cuadro ahora es **Simulador** (`dialog/LoanQuickSimulatorSheet.kt`), con el mismo cálculo del alta y "Crear préstamo con estos datos" (extras `SIM_*` en `AddLoanActivity`).
- ✅ (`d020ab5`) Ficha de un producto propio: aviso fijo "👀 Así ven tu producto los clientes…" y botones "✏️ Editar producto" y "⭐ Destacar" (con el producto marcado) en lugar de los de compra; Consultar se oculta. Probado en el emulador.

## 5. Pendientes de producto
Ficha de confianza (reseñas con fotos, ventas, tiempo de entrega, devoluciones); traducir el resto de pantallas (es/en); SUNAT (próximamente); Nexi atendiendo clientes en el chat del negocio.

## 6. Estrategia para gastar menos tokens (pendiente)
- **Un hilo por pantalla o tarea**, y cerrarlo al terminar. Los hilos largos vuelven a leer todo.
- **Mapa del proyecto** en `docs/MAPA_CODIGO.md`: qué archivo hace qué (pantalla → Activity/Fragment → layout → Functions). Así no hay que explorar la carpeta cada vez.
- **Pedir cambios concretos**: "en AddProductActivity, mover el costo junto al precio" gasta mucho menos que "revisa la app".
- **Partir los archivos gigantes**: `StoreProfileActivity.kt` (335 KB), `BuyerMarketplaceFragment.kt` (212 KB), `ChatActivity.kt` (197 KB), `LoanDetailsActivity.kt` (111 KB). Leerlos cuesta muchísimo; separarlos en secciones baja el gasto en cada cambio.
- **Probar solo lo que cambió** (pruebas del módulo tocado), no la suite completa.
- **Capturas de pantalla en vez de descripciones** cuando el cambio es visual.
- **Maquetas solo para pantallas nuevas.** Para mejoras pequeñas, hacer el cambio directo y probarlo en el celular.
- Mantener al día este archivo y la memoria del proyecto, para que el siguiente hilo empiece sin preguntar.

## 7. Seguridad: 4 puntos (12 dic 2026, rama `claude/seguridad-4-puntos`)
Todo está en el código; **nada está aplicado en producción** (cada paso espera el sí de Manuel).
1. **Fotos en Supabase.** Chats (`chat_images`), fotos en tránsito (`temp_chat_media`), respaldos (`chat_backups`) y capturas de errores (`reports`) se suben al bucket privado `gomezmart-privado` con enlace firmado (`network/PrivateStorageRouting.kt`). Si el bucket aún no existe, la app sigue usando el público, sin romper nada. El catálogo sigue público. SQL listo: `supabase/migrations/20261212_storage_seguro.sql` (crea el bucket privado y cierra la subida con la clave anon) y su vuelta atrás `..._rollback.sql`. Antes de ejecutarlo: `min_version_code` ≥ 86.
2. **Recordatorios.** `ReminderScheduler` programa `ReminderWorker` todos los días a las 8:00 (hora del teléfono) desde `GomezmartApplication`; una sola tanda por día; el resumen de la mañana sale en la corrida de 5 a 11. Llega con la próxima versión de la app.
3. **App Check.** Todas las funciones onCall usan `setGlobalOptions(httpGuards.appCheckGlobalOptions())`; `resolveApproximateLocation` también lo revisa y la app ya le manda la cabecera. Hoy solo se vigila. Ver cuántas llamadas llegan sin token: Logs Explorer, `jsonPayload.message="APP_CHECK_NOT_VERIFIED"` (onRequest) y `labels."firebase-log-type"="callable-request-verification"` (onCall). Exigirlo: subir `min_version_code`, poner `NEXUR_ENFORCE_APP_CHECK=true` en `functions/.env.naxor-9d571` y desplegar functions.
4. **Datos personales.** La app ya los escribe solo en `private/contact` y `moveUserPiiToPrivate` limpia lo que mande una versión vieja. Falta en producción: (a) correr `node tools/migrar-datos-personales.js` (simulación) y luego con `--write` para las fichas antiguas; (b) desplegar reglas; (c) cuando la versión mínima ya no escriba PII en la ficha, crear `app_config/security` con `block_public_pii: true` (las reglas rechazan desde ahí correo/teléfono/DNI/dirección en `users/{uid}` y `profile/*`).
