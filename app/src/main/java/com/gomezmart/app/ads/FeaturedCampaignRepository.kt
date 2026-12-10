package com.gomezmart.app.ads

import android.util.Log
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.util.MarketplaceGeoHelper
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Destacados pagados del Mercado (fase 1: los activa el superadmin a mano en Firestore).
 *
 * Colección `featured_campaigns/{id}` (solo la escribe el superadmin; ver firestore.moderation.rules):
 * - `productKey`  id del producto en `marketplace_products` (`{ownerUid}_{coleccion}_{productId}`).
 * - `ownerUid`, `productId` (se sacan de productKey si faltan).
 * - `isFeatured`  interruptor de la campaña.
 * - `featuredUntil` Timestamp de fin.
 * - `featuredCity` ciudad del negocio (para scope CITY).
 * - `featuredScope` "CITY" (por defecto) | "GLOBAL".
 * - `featuredPriority` número; mayor sale primero.
 *
 * Las tarifas viven aparte en `app_config/featured_pricing` (no se leen aquí).
 *
 * Nunca bloquea ni rompe el Mercado: sin internet usa la caché de Firestore y, si no hay nada,
 * devuelve una lista vacía (los espacios se llenan con AdMob).
 */
object FeaturedCampaignRepository {

    private const val TAG = "FeaturedCampaigns"
    private const val COLLECTION = "featured_campaigns"
    private const val QUERY_LIMIT = 100L
    private const val MEMORY_TTL_MS = 10 * 60 * 1000L
    private const val SERVER_TIMEOUT_MS = 6_000L

    const val SCOPE_CITY = "CITY"
    const val SCOPE_GLOBAL = "GLOBAL"
    const val KIND_PRODUCT = "PRODUCT"
    const val KIND_PAGE = "PAGE"

    data class Campaign(
        val id: String,
        val ownerUid: String,
        val productId: String,
        val untilMillis: Long,
        val cityNorm: String,
        val scope: String,
        val priority: Long,
        /** PRODUCT (un producto o tipo de habitación) | PAGE (la página del negocio). */
        val kind: String = KIND_PRODUCT,
        /** PRODUCTS | HOTEL | LOANS (rubro del negocio que paga). */
        val businessType: String = "",
        val targetName: String = "",
        val targetPhotoUrl: String = ""
    )

    @Volatile private var cached: List<Campaign>? = null
    @Volatile private var cachedAt = 0L

    /** Campañas activas (máx. 30). `forceRefresh` = pull-to-refresh: ignora la copia en memoria. */
    suspend fun loadActive(db: FirebaseFirestore, forceRefresh: Boolean = false): List<Campaign> {
        val now = System.currentTimeMillis()
        val mem = cached
        if (!forceRefresh && mem != null && now - cachedAt < MEMORY_TTL_MS) {
            return mem.filter { it.untilMillis > now }
        }
        val query = db.collection(COLLECTION)
            .whereEqualTo("isFeatured", true)
            .whereGreaterThan("featuredUntil", Timestamp.now())
            .orderBy("featuredUntil", Query.Direction.ASCENDING)
            .limit(QUERY_LIMIT)

        val snap = runCatching { withTimeoutOrNull(SERVER_TIMEOUT_MS) { query.get().await() } }
            .onFailure { Log.w(TAG, "Sin destacados del servidor: ${it.message}") }
            .getOrNull()
            ?: runCatching { query.get(Source.CACHE).await() }.getOrNull()
            ?: return mem?.filter { it.untilMillis > now }.orEmpty()

        val list = snap.documents.mapNotNull { doc ->
            runCatching {
                val key = doc.getString("productKey").orEmpty()
                var ownerUid = doc.getString("ownerUid").orEmpty()
                var productId = doc.getString("productId").orEmpty()
                if ((ownerUid.isBlank() || productId.isBlank()) && key.isNotBlank()) {
                    // {ownerUid}_{coleccion}_{productId}: el uid no lleva "_"; la colección es una palabra.
                    val parts = key.split("_", limit = 3)
                    if (parts.size == 3) {
                        if (ownerUid.isBlank()) ownerUid = parts[0]
                        if (productId.isBlank()) productId = parts[2]
                    }
                }
                val kind = doc.getString("kind")?.trim()?.uppercase()?.takeIf { it == KIND_PAGE } ?: KIND_PRODUCT
                if (ownerUid.isBlank()) return@runCatching null
                if (kind == KIND_PRODUCT && productId.isBlank()) return@runCatching null
                Campaign(
                    id = doc.id,
                    ownerUid = ownerUid,
                    productId = productId,
                    untilMillis = doc.getTimestamp("featuredUntil")?.toDate()?.time ?: 0L,
                    cityNorm = MarketplaceGeoHelper.normalizeGeo(doc.getString("featuredCity")),
                    scope = doc.getString("featuredScope")?.trim()?.uppercase()?.takeIf { it == SCOPE_GLOBAL }
                        ?: SCOPE_CITY,
                    priority = doc.getLong("featuredPriority") ?: 0L,
                    kind = kind,
                    businessType = doc.getString("businessType")?.trim()?.uppercase().orEmpty(),
                    targetName = doc.getString("targetName").orEmpty(),
                    targetPhotoUrl = doc.getString("targetPhotoUrl").orEmpty()
                )
            }.getOrNull()
        }
        cached = list
        cachedAt = now
        return list.filter { it.untilMillis > now }
    }

    /** Producto destacado y la campaña que lo paga (para métricas). */
    data class FeaturedPick(val campaignId: String, val product: MarketplaceProduct)

    /**
     * Productos destacados para el comprador, en el orden en que deben salir:
     * mayor prioridad primero y, entre empates, al azar (rotación justa entre negocios).
     *
     * Se descartan los que no estén en el catálogo cargado (inactivos, despublicados, tienda oculta),
     * los hospedajes, los que no tienen stock y los de otra ciudad (salvo GLOBAL). Sin repetidos.
     */
    fun resolveForBuyer(
        campaigns: List<Campaign>,
        catalog: List<MarketplaceProduct>,
        buyerCity: String,
        /** La fila Destacados sí muestra tipos de habitación; la grilla intercalada no. */
        allowLodging: Boolean = false
    ): List<FeaturedPick> {
        if (campaigns.isEmpty() || catalog.isEmpty()) return emptyList()
        val buyerNorm = MarketplaceGeoHelper.normalizeGeo(buyerCity)
        val byKey = HashMap<String, MarketplaceProduct>(catalog.size)
        for (p in catalog) byKey.putIfAbsent("${p.storeId}|${p.id}", p)

        return campaigns
            .filter { it.kind == KIND_PRODUCT }
            .filter { it.scope == SCOPE_GLOBAL || cityMatches(it.cityNorm, buyerNorm) }
            .shuffled()
            .sortedByDescending { it.priority }
            .mapNotNull { c -> byKey["${c.ownerUid}|${c.productId}"]?.let { FeaturedPick(c.id, it) } }
            .filter { (_, p) ->
                val lodging = p.storeType == "HOTEL" || p.roomTypeId.isNotBlank()
                (allowLodging || !lodging) && (lodging || p.stock != 0) && p.marketplaceEligible
            }
            .distinctBy { "${it.product.storeId}|${it.product.id}" }
    }

    /**
     * Páginas destacadas (campañas PAGE) de la zona del comprador, al azar entre iguales.
     * Solo las de negocios que el Mercado ya muestra (`visibleStoreKeys` = "uid|RUBRO"),
     * así una tienda oculta o de otra zona nunca aparece.
     */
    fun resolvePagesForBuyer(
        campaigns: List<Campaign>,
        visibleStoreKeys: Set<String>,
        buyerCity: String
    ): List<Campaign> {
        val buyerNorm = MarketplaceGeoHelper.normalizeGeo(buyerCity)
        return campaigns
            .filter { it.kind == KIND_PAGE }
            .filter { it.scope == SCOPE_GLOBAL || cityMatches(it.cityNorm, buyerNorm) }
            .filter { "${it.ownerUid}|${it.businessType}" in visibleStoreKeys }
            .shuffled()
            .sortedByDescending { it.priority }
            .distinctBy { "${it.ownerUid}|${it.businessType}" }
    }

    private fun cityMatches(campaignCity: String, buyerCity: String): Boolean {
        if (campaignCity.length < 3 || buyerCity.length < 3) return false
        return campaignCity == buyerCity || campaignCity.contains(buyerCity) || buyerCity.contains(campaignCity)
    }
}
