package com.gomezmart.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Migración única e idempotente de los chats heredados que vivían en `AppDatabase`
 * (`asistente_comercial_db`) hacia la base dedicada `ChatDatabase` (`gomezmart_chats.db`).
 *
 * Desde la versión 73 de `AppDatabase` las tablas `local_chats` y `local_chat_messages` ya no
 * forman parte de su esquema: siguen existiendo físicamente solo hasta que este migrador las
 * copia a `ChatDatabase` y luego las elimina. Por eso se leen con SQL directo y se copian
 * columna a columna (solo las columnas que existen en ambos lados), sin depender de entidades.
 */
object ChatDatabaseMigrator {
    private const val TAG = "ChatDatabaseMigrator"
    private const val META_PREFS = "ChatDbMetaPrefs"
    private const val KEY_MIGRATED_FROM_APP_DB = "migrated_from_app_db_v1"
    private const val KEY_LEGACY_TABLES_DROPPED = "legacy_chat_tables_dropped_v2"
    private const val TABLE_CHATS = "local_chats"
    private const val TABLE_MESSAGES = "local_chat_messages"
    private val migrationMutex = Mutex()

    suspend fun migrateFromLegacyAppDatabaseIfNeeded(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val meta = appCtx.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        if (meta.getBoolean(KEY_LEGACY_TABLES_DROPPED, false)) return@withContext

        migrationMutex.withLock {
            if (meta.getBoolean(KEY_LEGACY_TABLES_DROPPED, false)) return@withLock
            try {
                val legacyDb = AppDatabase.getDatabase(appCtx).openHelper.writableDatabase
                val chatDb = ChatDatabase.getInstance(appCtx).openHelper.writableDatabase

                // Si la copia ya se hizo con la versión anterior del migrador, solo falta limpiar.
                if (!meta.getBoolean(KEY_MIGRATED_FROM_APP_DB, false)) {
                    val chats = if (tableExists(legacyDb, TABLE_CHATS)) copyChats(legacyDb, chatDb) else 0
                    val messages = if (tableExists(legacyDb, TABLE_MESSAGES)) copyMessages(legacyDb, chatDb) else 0
                    meta.edit().putBoolean(KEY_MIGRATED_FROM_APP_DB, true).apply()
                    Log.d(TAG, "Chats heredados copiados a ChatDatabase: $chats chats, $messages mensajes")
                }

                legacyDb.execSQL("DROP TABLE IF EXISTS `$TABLE_MESSAGES`")
                legacyDb.execSQL("DROP TABLE IF EXISTS `$TABLE_CHATS`")
                meta.edit().putBoolean(KEY_LEGACY_TABLES_DROPPED, true).apply()
            } catch (e: Exception) {
                // No se marca como hecho: se reintentará en el próximo arranque.
                Log.w(TAG, "Error migrando chats desde AppDatabase: ${e.message}", e)
                runCatching {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e)
                }
            }
        }
    }

    /** Copia los chats; si ChatDatabase ya tiene una versión igual o más nueva, solo fusiona `lastReadByMeAt`. */
    private fun copyChats(legacy: SupportSQLiteDatabase, target: SupportSQLiteDatabase): Int {
        val columns = commonColumns(legacy, target, TABLE_CHATS)
        if (columns.isEmpty()) return 0
        var copied = 0
        target.beginTransaction()
        try {
            legacy.query("SELECT ${columns.joinToString { "`$it`" }} FROM `$TABLE_CHATS`").use { cursor ->
                while (cursor.moveToNext()) {
                    val values = cursor.toContentValues(columns)
                    val ownerUid = values.getAsString("ownerUid").orEmpty()
                    val chatId = values.getAsString("chatId").orEmpty()
                    val legacyUpdatedAt = values.getAsLong("updatedAt") ?: 0L
                    val legacyLastRead = values.getAsLong("lastReadByMeAt") ?: 0L

                    val existingUpdatedAt = target.query(
                        "SELECT updatedAt FROM `$TABLE_CHATS` WHERE ownerUid = ? AND chatId = ?",
                        arrayOf(ownerUid, chatId)
                    ).use { if (it.moveToFirst()) it.getLong(0) else null }

                    if (existingUpdatedAt != null && existingUpdatedAt >= legacyUpdatedAt) {
                        target.execSQL(
                            "UPDATE `$TABLE_CHATS` SET lastReadByMeAt = MAX(lastReadByMeAt, ?) WHERE ownerUid = ? AND chatId = ?",
                            arrayOf<Any>(legacyLastRead, ownerUid, chatId)
                        )
                    } else {
                        target.insert(TABLE_CHATS, SQLiteDatabase.CONFLICT_REPLACE, values)
                        copied++
                    }
                }
            }
            target.setTransactionSuccessful()
        } finally {
            target.endTransaction()
        }
        return copied
    }

    private fun copyMessages(legacy: SupportSQLiteDatabase, target: SupportSQLiteDatabase): Int {
        val columns = commonColumns(legacy, target, TABLE_MESSAGES)
        if (columns.isEmpty()) return 0
        var copied = 0
        target.beginTransaction()
        try {
            legacy.query("SELECT ${columns.joinToString { "`$it`" }} FROM `$TABLE_MESSAGES`").use { cursor ->
                while (cursor.moveToNext()) {
                    target.insert(TABLE_MESSAGES, SQLiteDatabase.CONFLICT_REPLACE, cursor.toContentValues(columns))
                    copied++
                }
            }
            target.setTransactionSuccessful()
        } finally {
            target.endTransaction()
        }
        return copied
    }

    private fun tableExists(db: SupportSQLiteDatabase, table: String): Boolean =
        db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table))
            .use { it.moveToFirst() }

    private fun columnsOf(db: SupportSQLiteDatabase, table: String): List<String> =
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            buildList { while (cursor.moveToNext()) add(cursor.getString(nameIndex)) }
        }

    private fun commonColumns(legacy: SupportSQLiteDatabase, target: SupportSQLiteDatabase, table: String): List<String> {
        val targetColumns = columnsOf(target, table).toSet()
        return columnsOf(legacy, table).filter { it in targetColumns }
    }

    private fun Cursor.toContentValues(columns: List<String>): ContentValues {
        val values = ContentValues(columns.size)
        columns.forEachIndexed { i, column ->
            when (getType(i)) {
                Cursor.FIELD_TYPE_NULL -> values.putNull(column)
                Cursor.FIELD_TYPE_INTEGER -> values.put(column, getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> values.put(column, getDouble(i))
                Cursor.FIELD_TYPE_BLOB -> values.put(column, getBlob(i))
                else -> values.put(column, getString(i))
            }
        }
        return values
    }
}
