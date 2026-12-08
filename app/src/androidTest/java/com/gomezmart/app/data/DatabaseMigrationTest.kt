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
    fun appDatabase_76to77_agregaUpdatedAtAEntidadesHotelSinPerderDatos() {
        val name = "migration-test-app-77"
        appDbHelper.createDatabase(name, 76).use { db ->
            db.execSQL(
                "INSERT INTO hotel_rooms (id, number, floor, type, status, baseRate, description, specificDescription, " +
                    "photoUrl, photoPath, lastCleaned, isSynced, isDeleted, roomTypeId, hasCustomRate, amenities, extraPhotoPaths, extraPhotoUrls) " +
                    "VALUES ('r1', '201', 2, 'Doble', 'FREE', 80.0, NULL, NULL, NULL, NULL, 1700000100000, 1, 0, NULL, 0, '', '', '')"
            )
            db.execSQL(
                "INSERT INTO hotel_bookings (id, roomId, guestName, guestDoc, guestPhone, guestOrigin, guestNationality, " +
                    "guestSex, guestAge, guestBirthDate, checkInDate, checkOutDate, arrivalTime, deposit, initialNightsPaid, " +
                    "totalAmount, status, notes, timestamp, isSynced, isDeleted) " +
                    "VALUES ('b1', 'r1', 'Ana', '12345678', '999', NULL, 'NACIONAL', NULL, NULL, NULL, 1000, 2000, NULL, 0.0, 1, 80.0, 'CHECKED_IN', NULL, 1700000200000, 1, 0)"
            )
            db.execSQL(
                "INSERT INTO hotel_tools (id, code, name, registrationDate, maxUsageMonths, maxUsageDays, expiryDate, category, status, isSynced, isDeleted) " +
                    "VALUES ('t1', 'T01', 'Llave', 1700000300000, 0, 30, 0, NULL, 'ACTIVE', 1, 0)"
            )
        }

        appDbHelper.runMigrationsAndValidate(name, 77, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT updatedAt FROM hotel_rooms WHERE id = 'r1'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals(1700000100000L, c.getLong(0))
            }
            db.query("SELECT updatedAt FROM hotel_bookings WHERE id = 'b1'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals(1700000200000L, c.getLong(0))
            }
            db.query("SELECT updatedAt FROM hotel_tools WHERE id = 't1'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals(1700000300000L, c.getLong(0))
            }
        }
    }

    @Test
    fun appDatabase_77to78_productosViejosQuedanComoGenericos() {
        val name = "migration-test-app-78"
        appDbHelper.createDatabase(name, 77).use { db ->
            db.execSQL(
                "INSERT INTO products (id, codigo, nombre, categoria, stock, precioCosto, precioVenta, timestamp, expirationDate, " +
                    "photoPath, photoUrl, extraPhotoPaths, extraPhotoUrls, cardAspectRatio, publishToMarketplace, marketplaceEligible, " +
                    "aiEnhanced, location, descripcion, isSynced, isDeleted) " +
                    "VALUES ('p1', '', 'Polo', 'Ropa', 5, 10.0, 25.0, 1700000000000, 0, NULL, NULL, '', '', '1:1', 1, 0, 0, '', 'Polo de algodón', 1, 0)"
            )
        }

        appDbHelper.runMigrationsAndValidate(name, 78, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT nombre, precioVenta, productType, productAttributes FROM products WHERE id = 'p1'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals("Polo", c.getString(0))
                assertEquals(25.0, c.getDouble(1), 0.001)
                assertEquals("", c.getString(2))
                assertEquals("", c.getString(3))
            }
        }
    }

    @Test
    fun appDatabase_78to79_cierresDeCajaAntiguosSeConservan() {
        val name = "migration-test-app-79"
        appDbHelper.createDatabase(name, 78).use { db ->
            db.execSQL(
                "INSERT INTO cash_sessions (id, startTime, endTime, initialAmount, totalSales, totalExpenses, actualAmount, note, isOpen, isSynced, isDeleted) " +
                    "VALUES (7, 1700000000000, 1700030000000, 50.0, 320.0, 20.0, 348.5, NULL, 0, 1, 0)"
            )
        }

        appDbHelper.runMigrationsAndValidate(name, 79, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT initialAmount, actualAmount, movementsJson, expectedCash, ticketCount FROM cash_sessions WHERE id = 7").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals(50.0, c.getDouble(0), 0.001)
                assertEquals(348.5, c.getDouble(1), 0.001)
                assertEquals("", c.getString(2))
                assertEquals(true, c.isNull(3))
                assertEquals(0, c.getInt(4))
            }
        }
    }

    @Test
    fun chatDatabase_esquemaActualValido() {
        chatDbHelper.createDatabase("migration-test-chat", 2).close()
        chatDbHelper.runMigrationsAndValidate("migration-test-chat", 2, true, ChatDatabase.MIGRATION_1_2).close()
    }
}
