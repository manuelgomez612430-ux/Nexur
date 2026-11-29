package com.gomezmart.app.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Garantiza que no haya huecos en la cadena de migraciones de AppDatabase.
 * Desde la v48 ya no hay borrado destructivo, así que un hueco haría fallar la app al abrir la base.
 */
class AppDatabaseMigrationChainTest {

    /** Versión más alta exportada en app/schemas/ (los tests corren con el módulo app como directorio). */
    private val latestSchemaVersion = File("schemas/com.gomezmart.app.data.AppDatabase")
        .listFiles { f -> f.extension == "json" }!!
        .maxOf { it.nameWithoutExtension.toInt() }

    @Test
    fun dbVersionConstant_matchesLatestExportedSchema() {
        assertEquals(latestSchemaVersion, AppDatabase.DB_VERSION)
    }

    @Test
    fun migrations_areContiguousFrom48ToCurrentVersion() {
        val migrations = AppDatabase.ALL_MIGRATIONS
        assertEquals(48, migrations.first().startVersion)
        assertEquals(latestSchemaVersion, migrations.last().endVersion)
        migrations.forEach { assertEquals(it.startVersion + 1, it.endVersion) }
        migrations.toList().zipWithNext().forEach { (a, b) ->
            assertEquals("Hueco entre ${a.endVersion} y ${b.startVersion}", a.endVersion, b.startVersion)
        }
    }

    @Test
    fun destructiveFallback_onlyCoversVersionsWithoutMigration() {
        val destructive = AppDatabase.legacyVersionsWithoutMigration().toList()
        assertEquals((1..47).toList(), destructive)
        val migratable = AppDatabase.ALL_MIGRATIONS.map { it.startVersion }
        assertTrue(destructive.none { it in migratable })
    }
}
