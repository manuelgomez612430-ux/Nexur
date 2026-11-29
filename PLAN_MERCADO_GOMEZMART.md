# Plan Mercado GoMezMart: instrucciones para la sesión de Claude Code

Trabaja directamente en esta carpeta (C:\Users\Willyam\StudioProjects\Nexur), sin git worktree. Manuel ya autorizó ejecutar el plan completo (fases 1 a 4) a tu criterio, sin pedir confirmación entre fases.

**Prohibido:** git commit, push y desplegar a Firebase (functions o reglas).

**Estilo de trabajo:**
- Avisa a Manuel solo cuando algo esté listo para probar. Dale una lista corta, de 3 a 5 cosas concretas que probar en el emulador.
- Mensajes cortos y en español.

**Proyecto:**
- Android con Kotlin y XML, ViewBinding, corrutinas y Flow, Room, Firebase y Supabase.
- Jetpack reciente. Tiene que compilar en Android Studio.
- Código robusto y anti-crasheos:
  - Red y disco en Dispatchers.IO; UI en Main.
  - Parseos dentro de try/catch.
  - Usar lifecycleScope o viewLifecycleOwner.
  - DiffUtil en las listas y Glide con placeholders.

**Compilar:**
- JAVA_HOME apuntando al JBR de Android Studio (no hay java en el PATH).
- Después de cada fase: `gradlew.bat :app:compileDebugKotlin` y `gradlew.bat :app:testDebugUnitTest`.
- Si algo falla, re-ejecuta solo lo que falló.

## Decisiones tomadas
- Segundo formato de tarjeta: vertical **3:4**, junto a la cuadrada 1:1.
- Requisitos para aparecer en el Mercado: `publishToMarketplace == true`, nombre (trim) de 3 o más letras, `precioVenta > 0`, categoría no vacía y al menos 1 foto.
- Productos antiguos (legacy, sin el campo `publishToMarketplace`): basta con nombre de 3 o más letras, precio > 0 y foto.

## Estado verificado (29-11-2026)
- Compila. `ProductMarketplacePolicyTest` pasa (6 de 6 pruebas).
- `ProductEntity` (tabla `products`) ya tiene las 6 columnas.
- `AppDatabase` está en la versión 72 y `MIGRATION_71_72` coincide con la entidad.
- `MarketplaceProduct`, `ProductMarketplacePolicy`, `ProductPhotoSyncHelper`, `ProductAiPhotoStudioClient/Sheet` y `QuickBatchProductBottomSheet` ya existen.
- `functions/index.js` ya tiene `generateProductStudioPhotos` con:
  - validación del ID token;
  - rate limit;
  - cupo diario guardado en `ai_usage`;
  - `hasTrustedPaidPlan`;
  - la bandera `product_ai_studio_pro_only`.

## FASE 1: correcciones pendientes
- **A.** `ProductMarketplacePolicy.isFirestoreProductEligibleForMarketplace`: el comodín "categoría vacía = General" solo vale para productos legacy. Si `publishToMarketplace == true`, exige una categoría real.
- **B.** `BuyerMarketplaceFragment` (cerca de la línea 1477): al construir `MarketplaceProduct`, rellena `photoUrls` (con `extractPhotoUrlsFromDocument`), `cardAspectRatio`, `publishToMarketplace`, `marketplaceEligible` y `aiEnhanced`.
- **C.** `ProductMarketplacePolicyTest`: añade los casos de precio 0, nombre corto, categoría vacía, legacy sin categoría, 3 fotos y JSON malformado en `extraPhotoUrls`.
- **D.** `ProductPhotoSyncHelper.uploadPendingPhotosForProduct`:
  - Alinea los slots por índice. Al cambiar la portada (photoUrl=null), la foto extra 1 no debe pasar a ser la portada.
  - Sube la foto nueva y borra de Supabase la URL reemplazada.
  - Usa una extensión de archivo coherente con WebP.
- **E.** `BusinessRealtimeSyncEngine` (cerca de la línea 436): al bajar los datos remotos, conserva `photoPath` y `extraPhotoPaths` locales si las URLs no cambiaron, y descarta las rutas que no existen en este dispositivo.
- **Extra:** si Supabase falla, no guardes un data URI en base64 como photoUrl en Firestore. Deja la foto pendiente y reintenta.

## FASE 2: flujo de creación
Archivos: AddProductActivity y activity_add_product.xml. Reutiliza lo que ya exista: QuickBatchProductBottomSheet y bottom_sheet_marketplace_scope.

**Selector de 2 modos arriba:**
- **⚡ Rápido (solo inventario):**
  - Campos: Nombre, Precio de venta, Stock (por defecto 1) y Categoría, con chips de categorías recientes y dictado por voz.
  - Acordeón "Más detalles" con costo/ganancia, código de barras, ubicación, vencimiento y descripción.
  - Guarda con `publishToMarketplace=false` y no exige foto.
- **🌐 Para Mercado:**
  - Arriba, el gestor de 1 a 3 fotos y el selector de formato 1:1 / 3:4.
  - Barra de requisitos en vivo: ✓Foto ✓Nombre ✓Precio ✓Categoría.
  - Si guarda sin cumplir los requisitos, el producto se guarda igual como 📦 Solo interno y se le muestra qué le falta.

**Barra inferior fija:**
- "+ Guardar y otro": guarda en segundo plano y muestra "✓ Guardado (N agregados)". Limpia nombre, precio, fotos y códigos, mantiene categoría y modo, y pone el foco en Nombre.
- "Guardar producto": guarda y vuelve al inventario.

**Botón + del inventario:** "➕ Agregar producto" y "⚡ Carga rápida múltiple" (sheet con filas de Nombre, Precio y Stock).

**Edición de un producto existente:** recortar o reemplazar la foto, hasta 3 fotos, cambiar el formato y activar o desactivar el Mercado.

**Gestor de 3 slots** (Portada*, opcional, opcional):
- Vista previa en la proporción elegida.
- Marcar portada y reordenar.
- Volver a recortar. Si la foto es una URL remota, descárgala a caché, como hace StoreProfileActivity.
- Eliminar.

**Recorte obligatorio con CanHub** (ver cómo lo usa StoreEditorActivity):
- Tanto la cámara como la galería abren CropImageContract.
- `fixAspectRatio` fijado al formato del producto, Guidelines.ON, rotar y voltear.
- Salida de 1080x1080 (1:1) o 1080x1440 (3:4).

## FASE 3: Estudio Fotográfico IA (app)
Termina ProductAiPhotoStudioClient y ProductAiPhotoStudioSheet:
- Envía la imagen en base64, a 1024 px como máximo, con el ID token.
- Muestra la animación de Nexi mientras genera (entre 6 y 12 segundos).
- Presenta las 3 variantes con checkboxes, permite compararlas con el original, regenerar o descartar.
- Al confirmar, ajusta las fotos al `cardAspectRatio`, cárgalas en los slots y marca `aiEnhanced=true`.

Respuestas de error, con mensajes amables:
- 401: sesión inválida.
- 403 `PRO_REQUIRED`: ofrecer Pro (upsell) y dejar el recorte manual.
- 429 `DAILY_LIMIT`: límite diario alcanzado.
- 5xx: error del servidor.

Añade un botón "✨ Estudio IA" en el gestor de fotos. No despliegues la función; avisa si hace falta desplegarla para probar.

## FASE 4: visualización
- **ProductCardVisualHelper** (helper compartido): proporciones y escalado. Las fotos legacy sin recortar van con fitCenter sobre un fondo #F8FAFC.
- **Mercado (BuyerMarketplaceFragment):**
  - StaggeredGridLayoutManager(2, VERTICAL) con GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS y un ItemDecoration de 10dp.
  - `item_marketplace_grid_product.xml` pasa a ConstraintLayout con layout_constraintDimensionRatio 1:1 o 3:4 (en lugar de los 156dp fijos).
  - Organizador que intercala cuadradas y verticales y equilibra las columnas.
  - Pill "1/3" cuando hay varias fotos. Precio protagonista y título de 2 líneas como máximo.
  - Filtrar con ProductMarketplacePolicy para mostrar solo productos elegibles.
- **Tienda:**
  - `item_storefront_product_card.xml` (136dp) e `item_catalog_product.xml` (140dp) pasan a usar dimensionRatio.
  - El público ve solo productos elegibles (StoreProfileActivity, StorefrontShowcaseAdapter, StoreProductsAdapter).
  - En modo dueño, banner "Tienes X productos solo en inventario".
- **Detalle (ProductDetailActivity):**
  - ViewPager2 con 1 a 3 fotos, altura según el formato del producto, indicador 1/3 y puntos.
  - Al tocar una foto se abre StoreFullScreenGalleryDialog con zoom.
- **Inventario (ProductAdapter, item_producto.xml):**
  - Miniatura 1:1.
  - Badge: 🌐 En Mercado (verde), 📦 Solo interno (gris) o ⚠️ Falta foto (ámbar).
  - Filtro: Todos · En Mercado · Solo internos · Por completar.

## Notas de seguridad (solo informar, no tocar sin preguntar)
- BillingManager escribe `subscription_tier` desde el cliente y ninguna función verifica la compra con Google Play.
- `hasTrustedPaidPlan` solo acepta `courtesy_plan_tier` y `verified_plan_*`. Si se activa `product_ai_studio_pro_only`, los suscriptores de Play recibirán PRO_REQUIRED hasta que exista una función que verifique el `purchaseToken` y escriba `verified_plan_*`.
