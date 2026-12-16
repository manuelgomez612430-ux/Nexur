package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.ChatActivity
import com.gomezmart.app.R
import com.gomezmart.app.SearchUsersActivity
import com.gomezmart.app.data.ChatMessage
import com.gomezmart.app.data.FriendProfile
import com.gomezmart.app.network.FcmHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

object SocialShareHelper {

    /**
     * Muestra el BottomSheet principal de Compartir Producto:
     * - Opción 1: Compartir fuera de la app (WhatsApp, redes, link directo para viralizar).
     * - Opción 2: Recomendar a un amigo dentro de GomezMart (chat interno).
     */
    fun showShareProductDialog(
        activity: BaseActivity,
        productId: String,
        productName: String,
        productPrice: Double,
        productCategory: String,
        productPhoto: String?,
        storeId: String,
        storeName: String,
        storeType: String = "PRODUCTS"
    ) {
        val dialog = BottomSheetDialog(activity)
        val sheetView = activity.layoutInflater.inflate(R.layout.dialog_share_product, null)
        dialog.setContentView(sheetView)

        val tvPreview = sheetView.findViewById<TextView>(R.id.tvShareProductPreview)
        val cardExternal = sheetView.findViewById<MaterialCardView>(R.id.cardShareExternal)
        val cardInternal = sheetView.findViewById<MaterialCardView>(R.id.cardShareInternalFriend)

        tvPreview?.text = "$productName • ${CurrencyManager.format(productPrice, "S/")}"

        cardExternal?.setOnClickListener {
            dialog.dismiss()
            shareProductExternal(
                activity = activity,
                productId = productId,
                productName = productName,
                productPrice = productPrice,
                productPhoto = productPhoto,
                storeId = storeId,
                storeName = storeName,
                storeType = storeType
            )
        }

        cardInternal?.setOnClickListener {
            dialog.dismiss()
            shareProductWithFriend(
                activity = activity,
                productId = productId,
                productName = productName,
                productPrice = productPrice,
                productCategory = productCategory,
                productPhoto = productPhoto,
                storeId = storeId,
                storeName = storeName,
                storeType = storeType
            )
        }

        dialog.show()
    }

    /**
     * Comparte el producto hacia cualquier app externa (WhatsApp, Telegram, Facebook, copiar link).
     * Adjunta la foto real del producto y genera el enlace universal directo con precio y tienda.
     */
    fun shareProductExternal(
        activity: Context,
        productId: String,
        productName: String,
        productPrice: Double,
        productPhoto: String?,
        storeId: String,
        storeName: String,
        storeType: String = "PRODUCTS"
    ) {
        val encName = try { java.net.URLEncoder.encode(productName, "UTF-8") } catch (e: Exception) { "" }
        val encStore = try { java.net.URLEncoder.encode(storeName, "UTF-8") } catch (e: Exception) { "" }
        val encPhoto = if (!productPhoto.isNullOrEmpty() && (productPhoto.startsWith("http://") || productPhoto.startsWith("https://"))) {
            try { java.net.URLEncoder.encode(productPhoto, "UTF-8") } catch (e: Exception) { "" }
        } else ""

        val deepLink = buildString {
            append("https://gomezmart.app/producto?id=$productId&store=$storeId&type=$storeType")
            if (encName.isNotEmpty()) append("&name=$encName")
            if (productPrice > 0) append("&price=$productPrice")
            if (encStore.isNotEmpty()) append("&sname=$encStore")
            if (encPhoto.isNotEmpty()) append("&photo=$encPhoto")
        }
        val priceFormatted = CurrencyManager.format(productPrice, activity)

        val shareMessage = buildString {
            append("¡Mira este producto en GoMezMart! 🛍️✨\n\n")
            append("🏷️ $productName\n")
            append("💰 Precio: $priceFormatted\n")
            if (storeName.isNotBlank() && storeName != "Tienda") {
                append("🏪 Tienda: $storeName\n")
            }
            append("\n👉 Toca aquí para ver el producto en GoMezMart:\n")
            append(deepLink)
            append("\n\n📲 ¿Aún no tienes la app? Descárgala gratis en Google Play:\n")
            append("https://play.google.com/store/apps/details?id=com.naxor.app")
        }

        Toast.makeText(activity, tr(R.string.c_preparando_imagen_y_enlace), Toast.LENGTH_SHORT).show()

        CoroutineScope(Dispatchers.IO).launch {
            var imageUri: Uri? = null
            try {
                if (!productPhoto.isNullOrEmpty()) {
                    val downloadedFile = when {
                        productPhoto.startsWith("https://", ignoreCase = true) -> {
                            Glide.with(activity)
                                .downloadOnly()
                                .load(productPhoto)
                                .submit()
                                .get()
                        }
                        productPhoto.startsWith("data:image/") && productPhoto.contains(",") -> {
                            val bytes = android.util.Base64.decode(productPhoto.substringAfter(","), android.util.Base64.DEFAULT)
                            val shareCacheDir = File(activity.cacheDir, "share_images").apply { mkdirs() }
                            val tempFile = File(shareCacheDir, "share_temp_${System.currentTimeMillis()}.jpg")
                            tempFile.writeBytes(bytes)
                            tempFile
                        }
                        else -> resolveSafeLocalShareImage(activity, productPhoto, allowStoreLiveLogo = false)
                    }

                    if (downloadedFile != null && downloadedFile.exists()) {
                        val shareCacheDir = File(activity.cacheDir, "share_images").apply { mkdirs() }
                        val cachedImage = File(shareCacheDir, "share_prod_${System.currentTimeMillis()}.jpg")
                        downloadedFile.copyTo(cachedImage, overwrite = true)
                        imageUri = FileProvider.getUriForFile(
                            activity,
                            "${activity.packageName}.provider",
                            cachedImage
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w("SocialShareHelper", "No se pudo preparar la imagen para compartir: ${e.message}")
            }

            withContext(Dispatchers.Main) {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    if (imageUri != null) {
                        type = "image/*"
                        putExtra(Intent.EXTRA_STREAM, imageUri)
                        putExtra(Intent.EXTRA_TEXT, shareMessage)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } else {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareMessage)
                    }
                    putExtra(Intent.EXTRA_SUBJECT, "$productName en GoMezMart")
                }

                val chooser = Intent.createChooser(sendIntent, tr(R.string.c_compartir_producto_mediante)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(chooser)
            }
        }
    }

    /**
     * Comparte el perfil completo de una tienda (catálogo, fotos y ubicación) hacia WhatsApp u otras apps.
     */
    fun shareStoreExternal(
        activity: Context,
        storeId: String,
        storeName: String,
        storeLogo: String?,
        storeType: String = "PRODUCTS",
        storeAddress: String? = null
    ) {
        val encName = try { java.net.URLEncoder.encode(storeName, "UTF-8") } catch (e: Exception) { "" }
        val encLogo = if (!storeLogo.isNullOrEmpty() && (storeLogo.startsWith("http://") || storeLogo.startsWith("https://"))) {
            try { java.net.URLEncoder.encode(storeLogo, "UTF-8") } catch (e: Exception) { "" }
        } else ""

        val deepLink = buildString {
            append("https://gomezmart.app/tienda?id=$storeId&type=$storeType")
            if (encName.isNotEmpty()) append("&name=$encName")
            if (encLogo.isNotEmpty()) append("&logo=$encLogo")
        }

        val shareMessage = buildString {
            append("¡Conoce la tienda \"$storeName\" en GoMezMart! 🏪✨\n\n")
            if (!storeAddress.isNullOrBlank() && storeAddress != "Sin dirección") {
                append("📍 Ubicación: $storeAddress\n")
            }
            append("Explora todo su catálogo de productos y haz tus pedidos al instante.\n\n")
            append("👉 Toca aquí para ver la tienda en GoMezMart:\n")
            append(deepLink)
            append("\n\n📲 ¿Aún no tienes la app? Descárgala gratis en Google Play:\n")
            append("https://play.google.com/store/apps/details?id=com.naxor.app")
        }

        Toast.makeText(activity, tr(R.string.c_preparando_enlace_de_la_tienda), Toast.LENGTH_SHORT).show()

        CoroutineScope(Dispatchers.IO).launch {
            var imageUri: Uri? = null
            try {
                if (!storeLogo.isNullOrEmpty()) {
                    val downloadedFile = when {
                        storeLogo.startsWith("https://", ignoreCase = true) -> {
                            Glide.with(activity).downloadOnly().load(storeLogo).submit().get()
                        }
                        storeLogo.startsWith("data:image/") && storeLogo.contains(",") -> {
                            val bytes = android.util.Base64.decode(storeLogo.substringAfter(","), android.util.Base64.DEFAULT)
                            val shareCacheDir = File(activity.cacheDir, "share_images").apply { mkdirs() }
                            val tempFile = File(shareCacheDir, "share_logo_${System.currentTimeMillis()}.jpg")
                            tempFile.writeBytes(bytes)
                            tempFile
                        }
                        else -> resolveSafeLocalShareImage(activity, storeLogo, allowStoreLiveLogo = true)
                    }

                    if (downloadedFile != null && downloadedFile.exists()) {
                        val shareCacheDir = File(activity.cacheDir, "share_images").apply { mkdirs() }
                        val cachedImage = File(shareCacheDir, "share_store_${System.currentTimeMillis()}.jpg")
                        downloadedFile.copyTo(cachedImage, overwrite = true)
                        imageUri = FileProvider.getUriForFile(
                            activity,
                            "${activity.packageName}.provider",
                            cachedImage
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w("SocialShareHelper", "No se pudo preparar el logo de la tienda: ${e.message}")
            }

            withContext(Dispatchers.Main) {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    if (imageUri != null) {
                        type = "image/*"
                        putExtra(Intent.EXTRA_STREAM, imageUri)
                        putExtra(Intent.EXTRA_TEXT, shareMessage)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } else {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareMessage)
                    }
                    putExtra(Intent.EXTRA_SUBJECT, "Tienda $storeName en GoMezMart")
                }

                val chooser = Intent.createChooser(sendIntent, tr(R.string.c_compartir_tienda_mediante)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(chooser)
            }
        }
    }

    fun shareProductWithFriend(
        activity: BaseActivity,
        productId: String,
        productName: String,
        productPrice: Double,
        productCategory: String,
        productPhoto: String?,
        storeId: String,
        storeName: String,
        storeType: String = "PRODUCTS"
    ) {
        if (activity.requireLoginForGuest("recomendar productos a tus amigos")) return
        val auth = FirebaseAuth.getInstance()
        val myUid = auth.currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()

        val loading = AlertDialog.Builder(activity)
            .setMessage(tr(R.string.c_cargando_tu_lista_de_amigos))
            .setCancelable(false)
            .show()

        activity.lifecycleScope.launch {
            try {
                val snap = db.collection("users").document(myUid)
                    .collection("friends").get().await()
                loading.dismiss()

                val friends = snap.documents.mapNotNull { doc ->
                    val name = doc.getString("name") ?: return@mapNotNull null
                    FriendProfile(
                        uid = doc.id,
                        name = name,
                        photoUrl = doc.getString("photoUrl"),
                        businessTitle = doc.getString("businessTitle")
                    )
                }.sortedBy { it.name.lowercase() }

                if (friends.isEmpty()) {
                    AlertDialog.Builder(activity)
                        .setTitle(tr(R.string.c_aun_no_tienes_amigos_en_gomezmart))
                        .setMessage(tr(R.string.c_conecta_con_personas_en_la_comunidad))
                        .setPositiveButton(tr(R.string.c_buscar_en_comunidad)) { _, _ ->
                            activity.startActivity(Intent(activity, SearchUsersActivity::class.java))
                        }
                        .setNeutralButton(tr(R.string.c_compartir_por_whatsapp)) { _, _ ->
                            shareProductExternal(
                                activity = activity,
                                productId = productId,
                                productName = productName,
                                productPrice = productPrice,
                                productPhoto = productPhoto,
                                storeId = storeId,
                                storeName = storeName,
                                storeType = storeType
                            )
                        }
                        .setNegativeButton(tr(R.string.c_cerrar), null)
                        .show()
                    return@launch
                }

                val labels = friends.map { f ->
                    val role = f.businessTitle?.takeIf { it.isNotBlank() && it != "Comprador" } ?: "Amigo"
                    "🤝 ${f.name} ($role)"
                }.toTypedArray()

                AlertDialog.Builder(activity)
                    .setTitle(tr(R.string.c_recomendar_a, productName))
                    .setItems(labels) { _, which ->
                        val friend = friends[which]
                        sendRecommendationToFriend(
                            activity = activity,
                            db = db,
                            myUid = myUid,
                            friend = friend,
                            productId = productId,
                            productName = productName,
                            productPrice = productPrice,
                            productCategory = productCategory,
                            productPhoto = productPhoto,
                            storeId = storeId,
                            storeName = storeName,
                            storeType = storeType
                        )
                    }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            } catch (e: Exception) {
                loading.dismiss()
                Toast.makeText(activity, tr(R.string.c_no_se_pudo_cargar_tus_amigos), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sendRecommendationToFriend(
        activity: BaseActivity,
        db: FirebaseFirestore,
        myUid: String,
        friend: FriendProfile,
        productId: String,
        productName: String,
        productPrice: Double,
        productCategory: String,
        productPhoto: String?,
        storeId: String,
        storeName: String,
        storeType: String
    ) {
        val chatId = ChatRelayManager.buildDirectChatId(myUid, friend.uid)
        val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val myName = UserNameGenerator.getOrGenerateName(
            activity,
            prefs.getString("user_full_name", FirebaseAuth.getInstance().currentUser?.displayName),
            myUid
        )

        activity.lifecycleScope.launch {
            try {
                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ChatRelayManager.sendDirectMessage(
                        context = activity,
                        chatId = chatId,
                        otherUid = friend.uid,
                        otherName = friend.name,
                        otherPhoto = friend.photoUrl ?: "",
                        otherTitle = friend.businessTitle ?: "Comprador",
                        messageText = productName,
                        messageType = "PRODUCT_CARD",
                        productId = productId,
                        productPhoto = productPhoto ?: "",
                        productPrice = productPrice,
                        productCategory = productCategory,
                        productStoreId = storeId,
                        productStoreName = storeName,
                        productStoreType = storeType,
                        customPushTitle = "$myName te recomendó un producto 🛍️",
                        customPushBody = productName,
                        pushType = "chat"
                    )
                }
                if (res.isFailure) {
                    throw res.exceptionOrNull() ?: IllegalStateException("Error enviando recomendación")
                }

                AlertDialog.Builder(activity)
                    .setTitle(tr(R.string.c_recomendacion_enviada))
                    .setMessage(tr(R.string.c_se_compartio_en_tu_chat_con, productName, friend.name))
                    .setPositiveButton(tr(R.string.c_ir_al_chat_2)) { _, _ ->
                        val intent = Intent(activity, ChatActivity::class.java).apply {
                            putExtra("ORDER_ID", chatId)
                            putExtra("OTHER_USER_ID", friend.uid)
                            putExtra("OTHER_USER_NAME", friend.name)
                            putExtra("OTHER_USER_PHOTO", friend.photoUrl ?: "")
                            putExtra("OTHER_USER_TITLE", friend.businessTitle ?: "Comprador")
                            putExtra("IS_DIRECT", true)
                        }
                        activity.startActivityWithFade(intent)
                    }
                    .setNegativeButton(tr(R.string.c_seguir_aqui), null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(activity, tr(R.string.c_error_al_recomendar_producto, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Valida que una ruta local pasada para compartir apunte únicamente a una imagen
     * dentro de subdirectorios públicos/seguros de la app (evita exfiltración de bases
     * de datos, SharedPreferences o backups internos vía Intent/deep link).
     */
    internal fun resolveSafeLocalShareImage(
        context: Context,
        rawPath: String,
        allowStoreLiveLogo: Boolean
    ): File? {
        val cleaned = rawPath.trim().removePrefix("file://")
        if (cleaned.isBlank() || cleaned.startsWith("content://", ignoreCase = true)) return null
        return try {
            val candidate = File(cleaned).canonicalFile
            if (!candidate.exists() || !candidate.isFile) return null
            val ext = candidate.extension.lowercase()
            if (ext !in setOf("jpg", "jpeg", "png", "webp")) return null

            val allowedDirs = listOfNotNull(
                File(context.filesDir, "product_photos"),
                File(context.filesDir, "camera_captures"),
                File(context.filesDir, "crop_temp"),
                File(context.cacheDir, "share_images"),
                File(context.cacheDir, "images"),
                context.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)
            ).mapNotNull { dir -> runCatching { dir.canonicalPath }.getOrNull() }

            val candidatePath = candidate.canonicalPath
            val inAllowedSubdir = allowedDirs.any { base ->
                candidatePath.startsWith(base + File.separator)
            }
            if (inAllowedSubdir) return candidate

            if (allowStoreLiveLogo) {
                val filesRoot = context.filesDir.canonicalPath
                val isDirectLogoInFilesDir = candidate.parentFile?.canonicalPath == filesRoot &&
                    Regex("^([a-z0-9_]+_)?logo(_live)?\\.png$", RegexOption.IGNORE_CASE)
                        .matches(candidate.name)
                if (isDirectLogoInFilesDir) return candidate
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
