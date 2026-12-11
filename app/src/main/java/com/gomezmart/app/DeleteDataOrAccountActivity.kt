package com.gomezmart.app

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CartManager
import com.gomezmart.app.databinding.ActivityDeleteDataOrAccountBinding
import com.gomezmart.app.network.SupabaseManager
import com.gomezmart.app.util.SessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class DeleteDataOrAccountActivity : BaseActivity() {

    private lateinit var binding: ActivityDeleteDataOrAccountBinding
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeleteDataOrAccountBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.toolbarDeleteDataOrAccount, applyTop = true, applyBottom = false)
        binding.toolbarDeleteDataOrAccount.setNavigationOnClickListener { finish() }

        setupClickListeners()
    }

    private fun setupClickListeners() {
        binding.cardOptionDeleteSavedData.setOnClickListener { showDeleteSavedDataConfirmation() }
        binding.btnDeleteSavedDataAction.setOnClickListener { showDeleteSavedDataConfirmation() }

        binding.cardOptionDeleteAccountPermanent.setOnClickListener { showDeleteAccountConfirmation() }
        binding.btnDeleteAccountPermanentAction.setOnClickListener { showDeleteAccountConfirmation() }
    }

    private fun showDeleteSavedDataConfirmation() {
        val currentRole = com.gomezmart.app.util.AccountRoleResolver.readCachedRole(this)
        val roleWarning = if (currentRole.accountRole == com.gomezmart.app.util.AccountRoleResolver.AccountRole.BUSINESS_OWNER) {
            "\n\n⚠️ Cambio de rol de cuenta: Al borrar todos los datos de tus negocios, perderás tu rol público de \"${currentRole.roleLabel}\" y tu cuenta volverá automáticamente a \"Comprador\" en tu perfil, directorio y chats."
        } else {
            ""
        }

        AlertDialog.Builder(this)
            .setTitle("¿Restaurar Cuenta de Cero? 🗑️")
            .setMessage(
                "Se eliminarán de tu teléfono y de la nube todos los productos, configuraciones, inventarios, registros, clientes y movimientos guardados.$roleWarning\n\nTu cuenta quedará como nueva, lista para empezar desde cero."
            )
            .setPositiveButton("Sí, Restaurar Datos") { _, _ ->
                executeDeleteSavedData()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun executeDeleteSavedData() {
        val user = auth.currentUser
        val loading = AlertDialog.Builder(this)
            .setMessage("Restaurando cuenta a su estado original...")
            .setCancelable(false)
            .show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AppDatabase.getDatabase(this@DeleteDataOrAccountActivity).clearAllTables()
                com.gomezmart.app.sync.DeltaSyncCursorStore.clearAll(this@DeleteDataOrAccountActivity)
                CartManager.clear()
                
                // Limpiar todas las preferencias para dejar la cuenta en blanco
                getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("CollabPermissions", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("AiChatPrefs", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("NotificationPrefs", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("HotelPrefs", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("HotelToolsPrefs", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("DocumentPrefs", MODE_PRIVATE).edit().clear().apply()
                
                // Eliminar el último estado de interfaz de la app, pero mantener el login activo
                getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                    .remove("last_active_interface")
                    .remove("business_setup_completed")
                    .remove("user_role") // Para forzar selección de rol (comprador/vendedor)
                    .apply()
                    
                if (user != null && !isGuestUser()) {
                    try {
                        val chatDao = com.gomezmart.app.data.ChatDatabase.getInstance(this@DeleteDataOrAccountActivity).chatDao()
                        chatDao.deleteAllMessagesForOwner(user.uid)
                        chatDao.deleteAllChatsForOwner(user.uid)
                        com.gomezmart.app.util.ChatMediaStorageHelper.deleteAllMediaForOwner(this@DeleteDataOrAccountActivity, user.uid)
                    } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("DeleteData", e, "No se borraron los chats locales del usuario") }
                    val syncManager = SyncManager(this@DeleteDataOrAccountActivity)
                    
                    // Lista completa de todas las colecciones existentes para dejar la cuenta vacía
                    val collectionsToDelete = listOf(
                        "inventory", "products", "sales", "expenses", "logs", "movement_logs",
                        "debtors", "providers", "cash_sessions", 
                        "hotel_bookings", "hotel_rooms", "hotel_clients", "hotel_maintenance", 
                        "hotel_charges", "hotel_payments", "hotel_room_layouts", "hotel_tools", "hotel_layouts",
                        "hotel_extra_products",
                        "loan_clients", "loans", "loan_installments", "loan_payments", "loan_expenses", "loan_budgets",
                        "settings", "profile", "locations", "reviews", "collaborators", "collaborator_requests",
                        "booking_requests", "chats", "messages"
                    )
                    // Fotos del minibar: se ubican leyendo la colección, así que van antes de borrarla.
                    syncManager.deleteHotelExtraPhotosFromCloud(user.uid)
                    runCatching { java.io.File(filesDir, "hotel_extras").deleteRecursively() }
                    collectionsToDelete.forEach { col ->
                        syncManager.deleteCollectionFromCloud(col)
                    }
                    
                    val userId = user.uid
                    // 1. Eliminar llaves de acceso (si tenían colaboradores)
                    try {
                        val accessKeysByOwner = db.collection("access_keys").whereEqualTo("ownerUid", userId).get().await()
                        accessKeysByOwner.documents.forEach { it.reference.delete().await() }
                    } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando access_keys owner: ${e.message}") }

                    // 2. Eliminar chats directos de tiendas
                    try {
                        val chatsSnap = db.collection("direct_chats").whereEqualTo("storeId", userId).get().await()
                        chatsSnap.documents.forEach { it.reference.delete().await() }
                    } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando chats de tienda: ${e.message}") }

                    // 3. Eliminar pedidos públicos que apuntan a esta tienda
                    try {
                        val ordersSnap = db.collection("orders").whereEqualTo("storeId", userId).get().await()
                        ordersSnap.documents.forEach { it.reference.delete().await() }
                    } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando pedidos de tienda: ${e.message}") }

                    // 4. Borrar logotipos y banners de negocio subidos a Supabase (mantiene la foto de perfil personal)
                    val pathsToDelete = listOf(
                        "stores/$userId/logo.jpg",
                        "stores/$userId/banner.jpg"
                    )
                    try {
                        SupabaseManager.deleteFiles(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, pathsToDelete)
                    } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando imagenes Supabase: ${e.message}") }

                    // Resetear de forma atómica el rol canónico y la identidad pública a Comprador
                    com.gomezmart.app.util.AccountRoleResolver.resetRoleToBuyer(
                        context = this@DeleteDataOrAccountActivity,
                        db = db,
                        uid = user.uid
                    )
                }
            } catch (e: Exception) {
                Log.e("DeleteDataOrAccount", "Error al borrar datos: ${e.message}")
            }

            withContext(Dispatchers.Main) {
                loading.dismiss()
                Toast.makeText(this@DeleteDataOrAccountActivity, "Cuenta restaurada a su estado original ✅", Toast.LENGTH_LONG).show()
                
                // Reiniciar la app desde SplashActivity para que redirija como si fuera la primera vez
                val intent = Intent(this@DeleteDataOrAccountActivity, SplashActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                finish()
            }
        }
    }

    private fun showDeleteAccountConfirmation() {
        if (isGuestUser()) {
            AlertDialog.Builder(this)
                .setTitle("¿Borrar Datos Locales? 🗑️")
                .setMessage("Se eliminarán de la memoria de tu dispositivo todos los datos guardados en Modo Invitado. Esta acción no se puede deshacer.")
                .setPositiveButton("Sí, Borrar Datos") { _, _ ->
                    executeDeleteSavedData()
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("¿Eliminar Cuenta Definitivamente? ⚠️")
            .setMessage("Esta acción es IRREVERSIBLE. Se borrarán permanentemente:\n\n" +
                    "• Tu perfil de usuario y configuraciones.\n" +
                    "• Todos tus negocios, productos e inventario.\n" +
                    "• Todas las fotos subidas a la nube de Supabase.\n" +
                    "• Tus conversaciones, chats y mensajes.\n" +
                    "• Tus ubicaciones registradas e historial.\n\n" +
                    "¿Estás seguro de que deseas continuar?")
            .setPositiveButton("Sí, Eliminar Cuenta") { _, _ ->
                confirmFinalAccountDeletion()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmFinalAccountDeletion() {
        val lastSignInMs = auth.currentUser?.metadata?.lastSignInTimestamp ?: 0L
        val isStaleSession = lastSignInMs <= 0L || (System.currentTimeMillis() - lastSignInMs) > 10L * 60L * 1000L
        if (isStaleSession) {
            val input = android.widget.EditText(this).apply {
                hint = "Escribe ELIMINAR"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            }
            val container = android.widget.FrameLayout(this).apply {
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }
            AlertDialog.Builder(this)
                .setTitle("Confirmación Reforzada 🗑️")
                .setMessage(
                    "Tu último inicio de sesión supera los 10 minutos. Por seguridad, escribe ELIMINAR para confirmar el borrado definitivo e irrecuperable de tu cuenta."
                )
                .setView(container)
                .setPositiveButton("Confirmar y Borrar") { _, _ ->
                    if (input.text.toString().trim().equals("ELIMINAR", ignoreCase = true)) {
                        executeFullAccountDeletion()
                    } else {
                        Toast.makeText(this, "Debes escribir ELIMINAR para confirmar.", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Confirmación Final 🗑️")
            .setMessage("Por seguridad, presiona 'Confirmar' para iniciar el borrado total e irrecuperable de tu cuenta.")
            .setPositiveButton("Confirmar y Borrar") { _, _ ->
                executeFullAccountDeletion()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun executeFullAccountDeletion() {
        val user = auth.currentUser
        if (user == null) {
            finish()
            return
        }

        val userId = user.uid
        val userEmail = user.email?.lowercase() ?: ""

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Borrando Cuenta y Tienda ⏳")
            .setMessage("Eliminando perfiles, tiendas, catálogo del mercado, inventarios, chats e imágenes. Por favor no cierres la app...")
            .setCancelable(false)
            .create()

        progressDialog.show()

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // 1. Borrar imágenes y copia de seguridad de chats en Supabase antes de revocar la sesión
                    try {
                        com.gomezmart.app.util.ChatBackupManager.deleteCloudBackup(this@DeleteDataOrAccountActivity)
                    } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando copia de chats en la nube: ${e.message}") }
                    val pathsToDelete = listOf(
                        "profiles/$userId/profile.jpg",
                        "profiles/$userId/profile_v2.jpg",
                        "stores/$userId/logo.jpg",
                        "stores/$userId/banner.jpg"
                    )
                    try {
                        SupabaseManager.deleteFiles(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, pathsToDelete)
                    } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando imagenes Supabase: ${e.message}") }
                    // Fotos del minibar: se ubican leyendo la colección, antes de que el servidor la borre.
                    SyncManager(this@DeleteDataOrAccountActivity).deleteHotelExtraPhotosFromCloud(userId)
                    runCatching { java.io.File(filesDir, "hotel_extras").deleteRecursively() }

                    // 2. Ejecutar borrado atómico server-side (Cloud Function `deleteMyAccount` con Admin SDK):
                    //    libera @username, identity_claims, purga user_directory/{uid}, escribe Tombstone
                    //    en chat_status, borra subcolecciones y elimina la cuenta de Firebase Auth.
                    val serverDelete = com.gomezmart.app.util.IdentityGovernanceClient.deleteMyAccount()
                    if (serverDelete.isFailure) {
                        Log.w("DeleteAccount", "Fallback cliente tras fallo server delete: ${serverDelete.exceptionOrNull()?.message}")
                        val syncManager = SyncManager(this@DeleteDataOrAccountActivity)
                        val collections = listOf(
                            "inventory", "products", "sales", "expenses", "logs", "movement_logs",
                            "debtors", "providers", "cash_sessions", "hotel_bookings", "hotel_rooms", "hotel_clients",
                            "hotel_maintenance", "hotel_charges", "hotel_payments", "hotel_room_layouts",
                            "hotel_tools", "hotel_layouts", "hotel_extra_products", "loan_clients", "loans", "loan_installments",
                            "loan_payments", "loan_expenses", "loan_budgets", "settings", "profile",
                            "locations", "reviews", "collaborators", "collaborator_requests",
                            "booking_requests", "chats", "messages"
                        )
                        collections.forEach { col -> syncManager.deleteCollectionFromCloud(col) }

                        if (userEmail.isNotEmpty()) {
                            try {
                                val accessKeysByEmail = db.collection("access_keys").whereEqualTo("email", userEmail).get().await()
                                accessKeysByEmail.documents.forEach { it.reference.delete().await() }
                            } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando access_keys email: ${e.message}") }
                        }
                        try {
                            val accessKeysByOwner = db.collection("access_keys").whereEqualTo("ownerUid", userId).get().await()
                            accessKeysByOwner.documents.forEach { it.reference.delete().await() }
                        } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando access_keys owner: ${e.message}") }

                        try {
                            val accessKeysByUid = db.collection("access_keys").whereEqualTo("uid", userId).get().await()
                            accessKeysByUid.documents.forEach { it.reference.delete().await() }
                        } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando access_keys uid: ${e.message}") }

                        try {
                            val chatsSnap = db.collection("direct_chats").whereEqualTo("storeId", userId).get().await()
                            chatsSnap.documents.forEach { it.reference.delete().await() }
                        } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando chats de tienda: ${e.message}") }

                        try {
                            val ordersSnap = db.collection("orders").whereEqualTo("storeId", userId).get().await()
                            ordersSnap.documents.forEach { it.reference.delete().await() }
                        } catch (e: Exception) { Log.e("DeleteAccount", "Error borrando pedidos de tienda: ${e.message}") }

                        try {
                            db.collection("users").document(userId).delete().await()
                        } catch (e: Exception) { Log.w("DeleteAccount", "users delete bloqueado por reglas: ${e.message}") }

                        try {
                            user.delete().await()
                        } catch (authEx: Exception) {
                            Log.e("DeleteAccount", "Auth user delete fallback: ${authEx.message}")
                            auth.signOut()
                        }
                    } else {
                        try { auth.signOut() } catch (_: Exception) {}
                    }

                    // 3. Limpiar base de datos local, historial de chats del usuario eliminado y preferencias
                    try {
                        val chatDao = com.gomezmart.app.data.ChatDatabase.getInstance(this@DeleteDataOrAccountActivity).chatDao()
                        chatDao.deleteAllMessagesForOwner(userId)
                        chatDao.deleteAllChatsForOwner(userId)
                        com.gomezmart.app.util.ChatMediaStorageHelper.deleteAllMediaForOwner(this@DeleteDataOrAccountActivity, userId)
                    } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("DeleteData", e, "No se borraron los chats locales del usuario") }
                    AppDatabase.getDatabase(this@DeleteDataOrAccountActivity).clearAllTables()
                    com.gomezmart.app.sync.DeltaSyncCursorStore.clearAll(this@DeleteDataOrAccountActivity)
                    try {
                        java.io.File(noBackupFilesDir, "db_backups").deleteRecursively()
                    } catch (_: Exception) {}
                }

                progressDialog.dismiss()
                // La cuenta ya no existe: sale de "Cambiar de cuenta" (el servidor ya borró sus llaves).
                com.gomezmart.app.accountswitch.AccountSwitcher.removeLocalOnly(this@DeleteDataOrAccountActivity, userId)
                SessionManager.signOutCompletely(this@DeleteDataOrAccountActivity)

                Toast.makeText(this@DeleteDataOrAccountActivity, "Tu cuenta, tienda y productos han sido eliminados por completo del mercado ✅", Toast.LENGTH_LONG).show()

                val intent = Intent(this@DeleteDataOrAccountActivity, LoginActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                finish()
            } catch (e: Exception) {
                progressDialog.dismiss()
                Toast.makeText(this@DeleteDataOrAccountActivity, "Error al eliminar cuenta: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
