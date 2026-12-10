package com.gomezmart.app.featured

import com.gomezmart.app.util.AiCreditsApi
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cloud Functions de Destacados pagados (functions/featured.js): cotizar, pagar con créditos IA,
 * preparar/canjear la compra de Google Play y leer el rendimiento del vendedor.
 */
object FeaturedApi {

    const val KIND_PRODUCT = "PRODUCT"
    const val KIND_PAGE = "PAGE"

    /** Productos INAPP de Google Play (los crea Manuel en Play Console). */
    const val PLAY_PRODUCT_WEEK = "featured_product_week"
    const val PLAY_PRODUCT_MONTH = "featured_product_month"
    const val PLAY_PAGE_WEEK = "featured_page_week"
    const val PLAY_PAGE_MONTH = "featured_page_month"
    val PLAY_PRODUCT_IDS = listOf(PLAY_PRODUCT_WEEK, PLAY_PRODUCT_MONTH, PLAY_PAGE_WEEK, PLAY_PAGE_MONTH)

    /** Precio de referencia si Play aún no respondió (el real viene de ProductDetails). */
    val FALLBACK_PRICES = mapOf(
        PLAY_PRODUCT_WEEK to "S/ 5.00",
        PLAY_PRODUCT_MONTH to "S/ 15.00",
        PLAY_PAGE_WEEK to "S/ 5.00",
        PLAY_PAGE_MONTH to "S/ 15.00"
    )

    fun playProductFor(kind: String, days: Int): String = when {
        kind == KIND_PAGE && days == 30 -> PLAY_PAGE_MONTH
        kind == KIND_PAGE -> PLAY_PAGE_WEEK
        days == 30 -> PLAY_PRODUCT_MONTH
        else -> PLAY_PRODUCT_WEEK
    }

    private fun request(kind: String, businessType: String, targetIds: List<String>, days: Int) = JSONObject()
        .put("kind", kind)
        .put("businessType", businessType)
        .put("targetIds", JSONArray(targetIds))
        .put("days", days)

    suspend fun quote(kind: String, businessType: String, targetIds: List<String>, days: Int) =
        AiCreditsApi.call("quoteFeatured", request(kind, businessType, targetIds, days))

    suspend fun payWithCredits(kind: String, businessType: String, targetIds: List<String>, days: Int, requestId: String) =
        AiCreditsApi.call("purchaseFeaturedWithCredits", request(kind, businessType, targetIds, days).put("requestId", requestId))

    suspend fun prepare(kind: String, businessType: String, targetIds: List<String>, days: Int) =
        AiCreditsApi.call("prepareFeaturedPurchase", request(kind, businessType, targetIds, days))

    suspend fun redeem(purchaseToken: String, productId: String) =
        AiCreditsApi.call("redeemFeaturedPurchase", JSONObject().put("purchaseToken", purchaseToken).put("productId", productId))

    suspend fun myFeatured(businessType: String) =
        AiCreditsApi.call("getMyFeaturedStats", JSONObject().put("businessType", businessType))

    suspend fun businessStats(businessType: String, days: Int) =
        AiCreditsApi.call("getMyBusinessStats", JSONObject().put("businessType", businessType).put("days", days))

    /** Un destacado del vendedor (respuesta de getMyFeaturedStats). */
    data class MyCampaign(
        val id: String,
        val kind: String,
        val targetId: String,
        val name: String,
        val photoUrl: String,
        val status: String,
        val review: String,
        val reviewReason: String,
        val featuredUntil: Long,
        val running: Boolean,
        val impressions: Int,
        val clicks: Int
    )

    fun parseCampaigns(result: JSONObject?): List<MyCampaign> {
        val arr = result?.optJSONArray("campaigns") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            MyCampaign(
                id = o.optString("id"),
                kind = o.optString("kind", KIND_PRODUCT),
                targetId = o.optString("targetId"),
                name = o.optString("targetName"),
                photoUrl = o.optString("targetPhotoUrl"),
                status = o.optString("status"),
                review = o.optString("review"),
                reviewReason = if (o.isNull("reviewReason")) "" else o.optString("reviewReason"),
                featuredUntil = o.optLong("featuredUntil", 0L),
                running = o.optBoolean("running", false),
                impressions = o.optInt("impressions", 0),
                clicks = o.optInt("clicks", 0)
            )
        }
    }

    data class ProductStat(val productKey: String, val name: String, val photoUrl: String, val views: Int, val clicks: Int)

    data class BusinessStats(
        val pageVisits: Int,
        val productViews: Int,
        val productClicks: Int,
        val dailyVisits: List<Int>,
        val products: List<ProductStat>
    )

    fun parseBusinessStats(result: JSONObject?): BusinessStats {
        val totals = result?.optJSONObject("totals")
        val series = result?.optJSONArray("series")
        val daily = (0 until (series?.length() ?: 0)).map { i ->
            val o = series!!.optJSONObject(i)
            (o?.optInt("pageVisits") ?: 0) + (o?.optInt("productViews") ?: 0)
        }
        val arr = result?.optJSONArray("products")
        val products = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
            ProductStat(o.optString("productKey"), o.optString("name"), o.optString("photoUrl"), o.optInt("views"), o.optInt("clicks"))
        }
        return BusinessStats(
            pageVisits = totals?.optInt("pageVisits") ?: 0,
            productViews = totals?.optInt("productViews") ?: 0,
            productClicks = totals?.optInt("productClicks") ?: 0,
            dailyVisits = daily,
            products = products
        )
    }
}
