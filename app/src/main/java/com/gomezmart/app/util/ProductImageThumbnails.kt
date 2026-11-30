package com.gomezmart.app.util

/**
 * Miniaturas de fotos de producto (costos de descarga de Supabase).
 *
 * Las fotos nuevas se suben en dos tamaños, con nombres fijos:
 *  - `..._<hora>_v2.webp`   → foto completa (1080 px), para el detalle.
 *  - `..._<hora>_v2_t.webp` → miniatura (480 px), para las tarjetas.
 * Así la URL de la miniatura se deduce de la de la foto, sin campos nuevos en Firestore ni en el índice.
 * Una foto vieja (sin `_v2`) no tiene miniatura y se sigue mostrando completa. La miniatura solo se sube
 * si la foto completa usa `_v2`, y si aun así fallara, la tarjeta carga la foto completa (ver
 * [ProductCardVisualHelper.loadProductImage]).
 */
object ProductImageThumbnails {

    const val FULL_SUFFIX = "_v2.webp"
    const val THUMB_SUFFIX = "_v2_t.webp"

    /** URL de la miniatura, o null si la foto no tiene (foto vieja, archivo local, data URI…). */
    fun thumbnailUrl(url: String?): String? {
        val clean = url?.trim().orEmpty()
        if (!ProductMarketplacePolicy.isHttpUrl(clean)) return null
        val path = clean.substringBefore('?')
        if (!path.endsWith(FULL_SUFFIX, ignoreCase = true)) return null
        val query = clean.substring(path.length)
        return path.dropLast(FULL_SUFFIX.length) + THUMB_SUFFIX + query
    }

    /** Ruta en el bucket de la miniatura de una ruta de foto completa `_v2`, o null. */
    fun thumbnailPath(fullPath: String): String? =
        if (fullPath.endsWith(FULL_SUFFIX, ignoreCase = true)) fullPath.dropLast(FULL_SUFFIX.length) + THUMB_SUFFIX else null
}
