package com.gomezmart.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Migración única e idempotente de chats heredados en `AppDatabase` (`asistente_comercial_db`)
 * hacia la base de datos dedicada `ChatDatabase` (`gomezmart_chats.db`).
 */
object ChatDatabaseMigrator {
    private const val TAG = "ChatDatabaseMigrator"
    private const val META_PREFS = "ChatDbMetaPrefs"
    private const val KEY_MIGRATED_FROM_APP_DB = "migrated_from_app_db_v1"
    private val migrationMutex = Mutex()

    suspend fun migrateFromLegacyAppDatabaseIfNeeded(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val meta = appCtx.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        if (meta.getBoolean(KEY_MIGRATED_FROM_APP_DB, false)) return@withContext

        migrationMutex.withLock {
            if (meta.getBoolean(KEY_MIGRATED_FROM_APP_DB, false)) return@withLock
            try {
                val legacyDao = AppDatabase.getDatabase(appCtx).chatDao()
                val newDao = ChatDatabase.getInstance(appCtx).chatDao()

                val legacyChats = legacyDao.getAllChatsRaw()
                val legacyMessages = legacyDao.getAllMessagesRaw()

                if (legacyChats.isNotEmpty()) {
                    val mergedChats = legacyChats.map { legacy ->
                        val existing = newDao.getChat(legacy.ownerUid, legacy.chatId)
                        if (existing != null && existing.updatedAt >= legacy.updatedAt) {
                            existing.copy(
                                lastReadByMeAt = maxOf(existing.lastReadByMeAt, legacy.lastReadByMeAt)
                            )
                        } else {
                            legacy
                        }
                    }
                    newDao.upsertChats(mergedChats)
                }

                if (legacyMessages.isNotEmpty()) {
                    newDao.upsertMessages(legacyMessages)
                }

                meta.edit().putBoolean(KEY_MIGRATED_FROM_APP_DB, true).apply()
                Log.d(
                    TAG,
                    "Migración legacy AppDatabase -> ChatDatabase completada: ${legacyChats.size} chats, ${legacyMessages.size} mensajes"
                )
            } catch (e: Exception) {
                Log.w(TAG, "Error migrando chats desde AppDatabase: ${e.message}")
            }
        }
    }
}
