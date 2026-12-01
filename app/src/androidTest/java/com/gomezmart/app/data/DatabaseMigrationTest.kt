package com.gomezmart.app.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifica las migraciones contra los esquemas exportados en `app/schemas/`.
 * Cada vez que se suba la versión de una base, agrega aquí un test desde la versión anterior.
 *
 * Ejecutar con: ./gradlew :app:connectedDebugAndroidTest (requiere dispositivo o emulador).
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {

    @get:Rule
    val appDbHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @get:Rule
    val chatDbHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ChatDatabase::class.java
    )

    @Test
    fun appDatabase_72to73_conservaDatosDeNegocio() {
        val name = "migration-test-app"
        appDbHelper.createDatabase(name, 72).use { db ->
            db.execSQL(
                "INSERT INTO expense_categories (id, name, iconKey, colorHex, isPersonal, businessSystem, " +
                    "monthlyBudget, sortOrder, isCustom, updatedAt, isSynced, isDeleted) " +
                    "VALUES ('cat1', 'Servicios', 'utilities', '#F59E0B', 0, 'PRODUCTS', 100.0, 1, 0, 0, 0, 0)"
            )
        }

        appDbHelper.runMigrationsAndValidate(name, 73, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT name, monthlyBudget FROM expense_categories WHERE id = 'cat1'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals("Servicios", c.getString(0))
                assertEquals(100.0, c.getDouble(1), 0.001)
            }
            // Las tablas de chat heredadas siguen existiendo hasta que ChatDatabaseMigrator las copia.
            db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'local_chats'").use { c ->
                assertEquals(true, c.moveToFirst())
            }
        }
    }

    @Test
    fun appDatabase_73to74_agregaTiposDeHabitacionSinPerderHabitaciones() {
        val name = "migration-test-app-74"
        appDbHelper.createDatabase(name, 73).use { db ->
            db.execSQL(
                "INSERT INTO hotel_rooms (id, number, floor, type, status, baseRate, description, specificDescription, " +
                    "photoUrl, photoPath, lastCleaned, isSynced, isDeleted) " +
                    "VALUES ('r1', '101', 1, 'Simple', 'FREE', 50.0, 'TV, Wi-Fi', NULL, 'https://x/1.jpg', NULL, 0, 1, 0)"
            )
        }

        appDbHelper.runMigrationsAndValidate(name, 74, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT number, baseRate, roomTypeId, hasCustomRate, amenities, extraPhotoPaths FROM hotel_rooms WHERE id = 'r1'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals("101", c.getString(0))
                assertEquals(50.0, c.getDouble(1), 0.001)
                assertEquals(true, c.isNull(2))
                assertEquals(0, c.getInt(3))
                assertEquals("", c.getString(4))
                assertEquals("", c.getString(5))
            }
            db.query("SELECT COUNT(*) FROM hotel_room_types").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun chatDatabase_esquemaActualValido() {
        chatDbHelper.createDatabase("migration-test-chat", 2).close()
        chatDbHelper.runMigrationsAndValidate("migration-test-chat", 2, true, ChatDatabase.MIGRATION_1_2).close()
    }
}
