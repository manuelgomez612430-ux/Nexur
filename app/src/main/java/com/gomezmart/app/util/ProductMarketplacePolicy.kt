package com.gomezmart.app.util

import com.gomezmart.app.data.ProductEntity
import com.google.firebase.firestore.DocumentSnapshot
import com.google.gson.Gson
import java.io.File

/**
 * Fuente única de verdad para:
 * 1. Formatos canónicos de tarjeta de producto (`1:1` Cuadrada y `16:9` Horizontal tipo pantalla).
 * 2. Gestión de galería multi-imagen (1 a 3 fotos por producto).
 * 3. Requisitos ligeros y deterministas para aparecer en el Mercado GoMezMart.
 */
object ProductMarketplacePolicy {

    const val MAX_PRODUCT_IMAGES = 3
    const val MIN_NAME_LENGTH = 3
    const val MIN_DESCRIPTION_LENGTH = 15

    enum class CardFormat(
        val code: String,
        val aspectX: Int,
        val aspectY: Int,
        val constraintRatio: String,
        val outputWidth: Int,
        val outputHeight: Int,
        val label: String,
        val shortBadge: String
    ) {
        SQUARE_1_1(
            code = "1:1",
            aspectX = 1,
            aspectY = 1,
            constraintRatio = "1:1",
            outputWidth = 1080,
            outputHeight = 1080,
            label = "Cuadrada 1:1",
            shortBadge = "1:1"
        ),
        LANDSCAPE_16_9(
            code = "16:9",
            aspectX = 16,
            aspectY = 9,
            constraintRatio = "16:9",
            outputWidth = 1600,
            outputHeight = 900,
            label = "Horizontal 16:9",
            shortBadge = "16:9"
        );

        /** Alto de la imagen respecto a su ancho (1.0 cuadrada, 0.5625 horizontal). */
        val heightRatio: Double get() = aspectY.toDouble() / aspectX.toDouble()

        companion object {
            fun fromCode(raw: String?): CardFormat {
                val clean = raw?.trim()?.uppercase().orEmpty()
                return when (clean) {
                    "16:9", "LANDSCAPE", "HORIZONTAL", "LANDSCAPE_16_9" -> LANDSCAPE_16_9
                    // El formato vertical (3:4) ya no existe: esas fotos se muestran cuadradas,
                    // que recorta mucho menos que pasarlas a 16:9.
                    else -> SQUARE_1_1
                }
            }
        }
    }

    enum class InventoryPublishState {
        PUBLISHED_MARKETPLACE,
        INTERNAL_ONLY,
        INCOMPLETE_FOR_MARKETPLACE
    }

    data class EligibilityResult(
        val hasValidName: Boolean,
        val hasValidPrice: Boolean,
        val hasValidCategory: Boolean,
        val hasValidPhoto: Boolean,
        val publishRequested: Boolean,
        /** Solo se exige en el formulario (productos nuevos o editados); los ya publicados no se ocultan. */
        val hasValidDescription: Boolean = true,
        val descriptionRequired: Boolean = false
    ) {
        val meetsMarketplaceRequirements: Boolean
            get() = hasValidName && hasValidPrice && hasValidCategory && hasValidPhoto && hasValidDescription

        val isPublishedInMarketplace: Boolean
            get() = publishRequested && meetsMarketplaceRequirements

        val publishState: InventoryPublishState
            get() = when {
                !publishRequested -> InventoryPublishState.INTERNAL_ONLY
                meetsMarketplaceRequirements -> InventoryPublishState.PUBLISHED_MARKETPLACE
                else -> InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE
            }

        val missingReasons: List<String>
            get() = buildList {
                if (!hasValidPhoto) add(tr(com.gomezmart.app.R.string.c_agrega_al_menos_1_foto_recortada))
                if (!hasValidName) add(tr(com.gomezmart.app.R.string.c_nombre_claro_min_letras, MIN_NAME_LENGTH))
                if (!hasValidPrice) add("Precio mayor a 0")
                if (!hasValidCategory) add(tr(com.gomezmart.app.R.string.c_elige_una_categoria))
                if (!hasValidDescription) add("Descripción (mín. $MIN_DESCRIPTION_LENGTH letras)")
            }

        val completedCount: Int
            get() = listOf(hasValidPhoto, hasValidName, hasValidPrice, hasValidCategory).count { it } +
                (if (descriptionRequired && hasValidDescription) 1 else 0)

        val totalRequiredCount: Int
            get() = if (descriptionRequired) 5 else 4
    }

    fun evaluateForMarketplace(
        nombre: String?,
        categoria: String?,
        precioVenta: Double,
        hasValidPhoto: Boolean,
        publishToMarketplace: Boolean,
        descripcion: String? = null,
        requireDescription: Boolean = false
    ): EligibilityResult {
        val cleanName = nombre?.trim().orEmpty()
        val cleanCat = categoria?.trim().orEmpty()
        return EligibilityResult(
            hasValidName = cleanName.length >= MIN_NAME_LENGTH,
            hasValidPrice = precioVenta > 0.0 && precioVenta.isFinite(),
            hasValidCategory = cleanCat.isNotEmpty(),
            hasValidPhoto = hasValidPhoto,
            publishRequested = publishToMarketplace,
            hasValidDescription = !requireDescription || isValidDescription(descripcion),
            descriptionRequired = requireDescription
        )
    }

    /** Descripción útil para el Mercado: al menos [MIN_DESCRIPTION_LENGTH] letras. */
    fun isValidDescription(raw: String?): Boolean =
        raw?.trim().orEmpty().count { it.isLetterOrDigit() } >= MIN_DESCRIPTION_LENGTH

    /**
     * `requireDescription` solo desde el formulario de producto: así los productos ya publicados
     * sin descripción no desaparecen del Mercado al sincronizar.
     */
    fun evaluateEntity(product: ProductEntity, requireDescription: Boolean = false): EligibilityResult {
        val hasPhoto = hasAnyValidPhoto(
            primaryUrl = product.photoUrl,
            extraUrlsRaw = product.extraPhotoUrls,
            primaryPath = product.photoPath,
            extraPathsRaw = product.extraPhotoPaths
        )
        return evaluateForMarketplace(
            nombre = product.nombre,
            categoria = product.categoria,
            precioVenta = product.precioVenta,
            hasValidPhoto = hasPhoto,
            publishToMarketplace = product.publishToMarketplace,
            descripcion = product.descripcion,
            requireDescription = requireDescription
        )
    }

    /**
     * Evalúa si un documento de Firestore `users/{uid}/inventory/{productId}` debe mostrarse
     * públicamente en el Mercado GoMezMart o en la vitrina pública de la tienda.
     *
     * Regla retrocompatible:
     * - Si `isDeleted == true` -> oculto.
     * - Si `publishToMarketplace == false` -> producto interno, oculto en el Mercado.
     * - Si `publishToMarketplace == true` o ausente (producto legacy) -> exige nombre >= 3,
     *   precio > 0 y al menos 1 URL de foto válida.
     * - Solo los productos legacy (campo ausente) pueden tener categoría vacía (se toma "General").
     *   Si `publishToMarketplace == true`, se exige una categoría real.
     */
    fun isFirestoreProductEligibleForMarketplace(
        name: String?,
        category: String?,
        price: Double,
        photoUrls: List<String>,
        publishToMarketplaceField: Boolean?,
        isDeleted: Boolean
    ): Boolean {
        if (isDeleted) return false
        if (publishToMarketplaceField == false) return false
        val cleanCategory = category?.trim().orEmpty()
        val effectiveCategory = when {
            cleanCategory.isNotEmpty() -> cleanCategory
            publishToMarketplaceField == null -> "General" // legacy
            else -> ""
        }
        val hasRemotePhoto = photoUrls.any { isValidRemoteImageUrl(it) }
        return evaluateForMarketplace(
            nombre = name,
            categoria = effectiveCategory,
            precioVenta = price,
            hasValidPhoto = hasRemotePhoto,
            publishToMarketplace = true
        ).isPublishedInMarketplace
    }

    fun extractPhotoUrlsFromDocument(doc: DocumentSnapshot): List<String> {
        val primary = doc.getString("photoUrl")
        val extraRaw = doc.getString("extraPhotoUrls")
        val listField = (doc.get("photoUrls") as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .orEmpty()
        return collectAllPhotoUrls(primary, extraRaw, listField)
    }

    fun isDocumentEligibleForPublicMarketplace(
        doc: DocumentSnapshot,
        isHotelOrLoan: Boolean = false
    ): Boolean {
        if (doc.getBoolean("isDeleted") == true) return false
        if (isHotelOrLoan) return true

        val name = doc.getString("nombre")
            ?: doc.getString("name")
            ?: doc.getString("title")
        val category = doc.getString("categoria") ?: doc.getString("type")
        val price = doc.getDouble("precioVenta")
            ?: doc.getDouble("precio")
            ?: doc.getDouble("price")
            ?: 0.0
        val publishField = doc.getBoolean("publishToMarketplace")
        val urls = extractPhotoUrlsFromDocument(doc)

        return isFirestoreProductEligibleForMarketplace(
            name = name,
            category = category,
            price = price,
            photoUrls = urls,
            publishToMarketplaceField = publishField,
            isDeleted = false
        )
    }

    private val gson = Gson()
    // Se decodifica como arreglo (no con TypeToken): no depende de firmas genéricas que R8 puede
    // borrar. En la 1.5.65 ese TypeToken rompía esta clase entera en release (fotos sin subir).
    private fun parseJsonStringArray(json: String): List<String?> =
        gson.fromJson(json, Array<String?>::class.java)?.toList().orEmpty()

    fun encodeImageList(items: List<String>): String {
        val clean = items
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PRODUCT_IMAGES)
        if (clean.isEmpty()) return ""
        return gson.toJson(clean)
    }

    fun decodeImageList(raw: String?): List<String> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("[")) {
            return runCatching {
                val parsed: List<String> = parseJsonStringArray(trimmed).filterNotNull()
                parsed.orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(MAX_PRODUCT_IMAGES)
            }.getOrDefault(emptyList())
        }
        return trimmed.split("|", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PRODUCT_IMAGES)
    }

    fun collectAllPhotoUrls(
        primaryUrl: String?,
        extraUrlsRaw: String?,
        firestorePhotoUrls: List<String> = emptyList()
    ): List<String> {
        val combined = LinkedHashSet<String>()
        primaryUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { combined.add(it) }
        decodeImageList(extraUrlsRaw).forEach { combined.add(it) }
        firestorePhotoUrls.map { it.trim() }.filter { it.isNotEmpty() }.forEach { combined.add(it) }
        return combined.take(MAX_PRODUCT_IMAGES)
    }

    // ---------------------------------------------------------------------
    // SLOTS ALINEADOS POR ÍNDICE (portada = 0, extras = 1..2)
    // ---------------------------------------------------------------------

    /**
     * Un slot de foto: ruta local (puede estar vacía) + URL remota (vacía = pendiente de subir).
     * Slot 0 = (photoPath, photoUrl); slot i = (extraPhotoPaths[i-1], extraPhotoUrls[i-1]).
     */
    data class PhotoSlot(val path: String = "", val url: String = "") {
        val isEmpty: Boolean get() = path.isBlank() && url.isBlank()
        val hasRemoteUrl: Boolean get() = isHttpUrl(url)
    }

    fun isHttpUrl(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        return clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true)
    }

    /** Decodifica conservando posiciones vacías (necesario para alinear rutas y URLs). */
    fun decodeSlotList(raw: String?): List<String> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("[")) {
            return runCatching {
                val parsed: List<String?> = parseJsonStringArray(trimmed)
                parsed.orEmpty().map { it?.trim().orEmpty() }.take(MAX_PRODUCT_IMAGES - 1)
            }.getOrDefault(emptyList())
        }
        return trimmed.split("|", "\n").map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_PRODUCT_IMAGES - 1)
    }

    /** Codifica conservando posiciones vacías. Devuelve "" si todas están vacías. */
    fun encodeSlotList(items: List<String>): String {
        val clean = items.take(MAX_PRODUCT_IMAGES - 1).map { it.trim() }
        if (clean.all { it.isEmpty() }) return ""
        return gson.toJson(clean)
    }

    fun readSlots(
        photoPath: String?,
        photoUrl: String?,
        extraPathsRaw: String?,
        extraUrlsRaw: String?
    ): List<PhotoSlot> {
        val paths = listOf(photoPath?.trim().orEmpty()) + decodeSlotList(extraPathsRaw)
        val urls = listOf(photoUrl?.trim().orEmpty()) + decodeSlotList(extraUrlsRaw)
        val size = maxOf(paths.size, urls.size).coerceAtMost(MAX_PRODUCT_IMAGES)
        return (0 until size)
            .map { i -> PhotoSlot(paths.getOrNull(i).orEmpty(), urls.getOrNull(i).orEmpty()) }
            .filterNot { it.isEmpty }
    }

    /**
     * Fotos que existen solo en este teléfono: archivo local presente y sin URL remota.
     * Se pierden si se desinstala la app o se borran sus datos antes de subirlas.
     */
    fun countPendingLocalPhotos(slots: List<PhotoSlot>, fileExists: (String) -> Boolean): Int =
        slots.count { slot ->
            val path = slot.path.trim()
            !slot.hasRemoteUrl &&
                path.isNotEmpty() &&
                !isHttpUrl(path) &&
                !path.startsWith("content://", ignoreCase = true) &&
                fileExists(path.removePrefix("file://"))
        }

    fun readSlots(product: ProductEntity): List<PhotoSlot> =
        readSlots(product.photoPath, product.photoUrl, product.extraPhotoPaths, product.extraPhotoUrls)

    /** Escribe los slots (compactados, máx. 3) en la entidad manteniendo la alineación ruta↔URL. */
    fun writeSlots(product: ProductEntity, slots: List<PhotoSlot>) {
        val clean = slots.filterNot { it.isEmpty }.take(MAX_PRODUCT_IMAGES)
        val first = clean.firstOrNull()
        product.photoPath = first?.path?.takeIf { it.isNotBlank() }
        product.photoUrl = first?.url?.takeIf { it.isNotBlank() }
        val extras = clean.drop(1)
        product.extraPhotoPaths = encodeSlotList(extras.map { it.path })
        product.extraPhotoUrls = encodeSlotList(extras.map { it.url })
    }

    /**
     * Fusiona los slots que llegan del servidor con los locales de este dispositivo:
     * - Si la URL remota de un slot coincide con una URL local, se conserva la ruta local (si existe aquí).
     * - Las rutas remotas (de otro dispositivo) solo se aceptan si existen en este dispositivo.
     * - Slots remotos sin URL ni ruta válida aquí se descartan.
     */
    fun mergeRemoteSlotsWithLocal(
        remoteSlots: List<PhotoSlot>,
        localSlots: List<PhotoSlot>,
        pathExists: (String) -> Boolean
    ): List<PhotoSlot> {
        val localPathByUrl = localSlots
            .filter { it.url.isNotBlank() && it.path.isNotBlank() }
            .associate { it.url.trim() to it.path }
        return remoteSlots.mapNotNull { remote ->
            val url = remote.url.trim()
            val keptPath = when {
                url.isNotEmpty() && localPathByUrl[url]?.let(pathExists) == true -> localPathByUrl.getValue(url)
                remote.path.isNotBlank() && !isHttpUrl(remote.path) && pathExists(remote.path) -> remote.path
                remote.path.isNotBlank() && isHttpUrl(remote.path) -> remote.path
                else -> ""
            }
            PhotoSlot(path = keptPath, url = url).takeUnless { it.isEmpty }
        }.take(MAX_PRODUCT_IMAGES)
    }

    fun localPathExists(path: String): Boolean {
        val clean = path.trim()
        if (clean.isEmpty()) return false
        if (clean.startsWith("content://", ignoreCase = true)) return true
        return runCatching { File(clean.removePrefix("file://")).exists() }.getOrDefault(false)
    }

    fun collectAllPhotoPaths(
        primaryPath: String?,
        extraPathsRaw: String?
    ): List<String> {
        val combined = LinkedHashSet<String>()
        primaryPath?.trim()?.takeIf { it.isNotEmpty() }?.let { combined.add(it) }
        decodeImageList(extraPathsRaw).forEach { combined.add(it) }
        return combined.take(MAX_PRODUCT_IMAGES)
    }

    fun hasAnyValidPhoto(
        primaryUrl: String?,
        extraUrlsRaw: String?,
        primaryPath: String?,
        extraPathsRaw: String?
    ): Boolean {
        if (collectAllPhotoUrls(primaryUrl, extraUrlsRaw).any { isValidRemoteImageUrl(it) }) {
            return true
        }
        return collectAllPhotoPaths(primaryPath, extraPathsRaw).any { path ->
            path.startsWith("http://", ignoreCase = true) ||
                path.startsWith("https://", ignoreCase = true) ||
                path.startsWith("data:image/", ignoreCase = true) ||
                path.startsWith("content://", ignoreCase = true) ||
                path.startsWith("file://", ignoreCase = true) ||
                File(path).exists()
        }
    }

    fun isValidRemoteImageUrl(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return clean.startsWith("https://", ignoreCase = true) ||
            clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("data:image/", ignoreCase = true)
    }
}
