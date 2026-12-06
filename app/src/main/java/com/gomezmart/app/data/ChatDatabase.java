package com.gomezmart.app.data;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

/**
 * Base de datos dedicada EXCLUSIVAMENTE al historial persistente de chats estilo WhatsApp.
 *
 * Propiedades de diseño:
 * - Aislada completamente de `AppDatabase` (`asistente_comercial_db`), por lo que cualquier
 *   actualización de tablas de negocio (inventario, hotel, préstamos) o `clearSessionData()`
 *   al cerrar sesión JAMÁS borra los chats del usuario.
 * - SIN `fallbackToDestructiveMigration`: toda evolución futura exige migración explícita.
 * - Multicuenta segura: todas las filas están particionadas por `ownerUid`.
 * - Escrita en Java para procesarse correctamente con `annotationProcessor(libs.room.compiler)`.
 */
@Database(
        entities = {LocalChatEntity.class, LocalChatMessageEntity.class},
        version = 3,
        exportSchema = true
)
public abstract class ChatDatabase extends RoomDatabase {
    public abstract ChatDao chatDao();

    private static final String DB_NAME = "gomezmart_chats.db";
    private static volatile ChatDatabase INSTANCE;

    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherPlanTier` TEXT NOT NULL DEFAULT 'FREE'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherPlanExpiresAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherIsVerified` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `replyToMessageId` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `replyToSenderId` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `replyToSenderName` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `replyToMessageText` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `replyToMessageType` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `isForwarded` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `isEdited` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `editedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chat_messages` ADD COLUMN `reactionsJson` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
        }
    };

    public static ChatDatabase getInstance(final Context context) {
        if (INSTANCE == null) {
            synchronized (ChatDatabase.class) {
                if (INSTANCE == null) {
                    INSTANCE = Room.databaseBuilder(
                                    context.getApplicationContext(),
                                    ChatDatabase.class,
                                    DB_NAME
                            )
                            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                            .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                            .build();
                }
            }
        }
        return INSTANCE;
    }
}
