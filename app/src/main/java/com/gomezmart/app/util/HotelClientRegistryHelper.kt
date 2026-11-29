package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelClientEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.UUID

/**
 * Helper centralizado para el Registro de Clientes del hotel:
 * - Normalización de nombres/documentos (insensible a tildes y mayúsculas)
 * - Auto-guardado y sincronización automática con Firebase al alquilar habitación
 * - Importación automática de huéspedes históricos desde hotel_bookings
 * - Detección inteligente por DNI o Nombre (incluyendo manejo de homónimos)
 */
object HotelClientRegistryHelper {

    fun normalizeText(input: String?): String {
        if (input.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(input.trim(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    fun normalizeDoc(doc: String?): String {
        return doc?.trim()?.replace(Regex("\\s+"), "")?.uppercase() ?: ""
    }

    fun normalizeNationality(raw: String?): String {
        return if (raw.equals("FOREIGNER", ignoreCase = true) || raw.equals("EXTRANJERO", ignoreCase = true)) {
            "FOREIGNER"
        } else {
            "NATIONAL"
        }
    }

    /**
     * Guarda o actualiza un cliente automáticamente al realizar un Check-In / alquiler de habitación,
     * y lo sube de inmediato a Firebase Firestore vía [SyncManager].
     */
    suspend fun upsertClientFromStay(
        context: Context,
        name: String,
        doc: String,
        nationality: String,
        phone: String = "",
        origin: String = "",
        notes: String = "",
        visitTimestamp: Long = System.currentTimeMillis(),
        matchedClientId: String? = null
    ): HotelClientEntity = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.hotelDao()
        val cleanName = name.trim()
        val cleanDoc = normalizeDoc(doc)
        val cleanPhone = phone.trim()
        val cleanOrigin = origin.trim()
        val cleanNotes = notes.trim()
        val normNat = normalizeNationality(nationality)
        val now = System.currentTimeMillis()

        // 1. Buscar si ya existe por ID confirmado o por DNI/Documento
        var existing: HotelClientEntity? = if (!matchedClientId.isNullOrBlank()) {
            dao.getClientById(matchedClientId)?.takeIf { !it.isDeleted }
        } else null

        if (existing == null && cleanDoc.isNotEmpty()) {
            existing = dao.getClientByDoc(cleanDoc)
        }

        // Si no tiene DNI y no vino matchedClientId, buscamos coincidencia exacta por nombre sin DNI
        if (existing == null && cleanDoc.isEmpty() && cleanName.isNotEmpty()) {
            val normTarget = normalizeText(cleanName)
            existing = dao.getAllClientsOnce().firstOrNull {
                normalizeDoc(it.doc).isEmpty() && normalizeText(it.name) == normTarget
            }
        }

        val saved = if (existing != null) {
            existing.copy(
                name = if (cleanName.isNotEmpty()) cleanName else existing.name,
                doc = if (cleanDoc.isNotEmpty()) cleanDoc else existing.doc,
                nationality = normNat,
                phone = if (cleanPhone.isNotEmpty()) cleanPhone else existing.phone,
                origin = if (cleanOrigin.isNotEmpty()) cleanOrigin else existing.origin,
                notes = if (cleanNotes.isNotEmpty()) cleanNotes else existing.notes,
                totalVisits = (existing.totalVisits + 1).coerceAtLeast(1),
                lastVisitTimestamp = maxOf(existing.lastVisitTimestamp, visitTimestamp),
                updatedAt = now,
                isSynced = false,
                isDeleted = false
            )
        } else {
            HotelClientEntity(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                doc = cleanDoc,
                nationality = normNat,
                phone = cleanPhone,
                origin = cleanOrigin,
                notes = cleanNotes,
                totalVisits = 1,
                lastVisitTimestamp = visitTimestamp,
                createdAt = now,
                updatedAt = now,
                isSynced = false,
                isDeleted = false
            )
        }

        dao.insertClient(saved)
        SyncManager(context.applicationContext).syncHotelClientToCloud(saved)
        saved
    }

    /**
     * Importa automáticamente huéspedes que ya estaban en `hotel_bookings` hacia `hotel_clients`
     * si aún no tienen ficha en el directorio, subiéndolos a Firebase para respaldo completo.
     */
    suspend fun syncLegacyBookingsToClients(context: Context) = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.hotelDao()
        val bookings = dao.getAllBookingsOnce().filter {
            it.status != "CANCELLED" && it.guestName.isNotBlank()
        }
        if (bookings.isEmpty()) return@withContext

        val existingClients = dao.getAllClientsOnce()
        val byDoc = existingClients
            .filter { normalizeDoc(it.doc).isNotEmpty() }
            .associateBy { normalizeDoc(it.doc) }
            .toMutableMap()
        val byNameNoDoc = existingClients
            .filter { normalizeDoc(it.doc).isEmpty() }
            .associateBy { normalizeText(it.name) }
            .toMutableMap()

        // Agrupar bookings por clave de cliente (DNI si tiene, sino nombre normalizado)
        val grouped = bookings.groupBy { b ->
            val d = normalizeDoc(b.guestDoc)
            if (d.isNotEmpty()) "DOC:$d" else "NAME:${normalizeText(b.guestName)}"
        }

        val syncManager = SyncManager(context.applicationContext)
        val toInsert = mutableListOf<HotelClientEntity>()

        for ((_, group) in grouped) {
            val sorted = group.sortedByDescending { it.timestamp }
            val latest = sorted.first()
            val cleanDoc = normalizeDoc(latest.guestDoc)
            val normName = normalizeText(latest.guestName)

            val alreadyExists = if (cleanDoc.isNotEmpty()) {
                byDoc.containsKey(cleanDoc)
            } else {
                byNameNoDoc.containsKey(normName)
            }
            if (alreadyExists) continue

            val latestPhone = sorted.firstOrNull { it.guestPhone.isNotBlank() }?.guestPhone?.trim() ?: ""
            val latestOrigin = sorted.firstOrNull { !it.guestOrigin.isNullOrBlank() }?.guestOrigin?.trim() ?: ""
            val latestNotes = sorted.firstOrNull { !it.notes.isNullOrBlank() }?.notes?.trim() ?: ""
            val latestVisit = sorted.maxOf { maxOf(it.checkInDate, it.timestamp) }
            val earliest = sorted.minOf { it.timestamp }

            val newClient = HotelClientEntity(
                id = UUID.randomUUID().toString(),
                name = latest.guestName.trim(),
                doc = cleanDoc,
                nationality = normalizeNationality(latest.guestNationality),
                phone = latestPhone,
                origin = latestOrigin,
                notes = latestNotes,
                totalVisits = sorted.size,
                lastVisitTimestamp = latestVisit,
                createdAt = earliest,
                updatedAt = System.currentTimeMillis(),
                isSynced = false,
                isDeleted = false
            )
            toInsert.add(newClient)
            if (cleanDoc.isNotEmpty()) byDoc[cleanDoc] = newClient else byNameNoDoc[normName] = newClient
        }

        if (toInsert.isNotEmpty()) {
            dao.insertClients(toInsert)
            toInsert.forEach { syncManager.syncHotelClientToCloud(it) }
        }
    }

    /**
     * Busca coincidencia exacta por documento (DNI / RUC / Pasaporte) primero en `hotel_clients`
     * y como respaldo en `hotel_bookings`.
     */
    suspend fun findClientByDoc(context: Context, doc: String): HotelClientEntity? = withContext(Dispatchers.IO) {
        val cleanDoc = normalizeDoc(doc)
        if (cleanDoc.isEmpty()) return@withContext null

        val dao = AppDatabase.getDatabase(context).hotelDao()
        val fromClients = dao.getClientByDoc(cleanDoc)
        if (fromClients != null) return@withContext fromClients

        val bookings = dao.getBookingsByGuestDoc(cleanDoc)
        if (bookings.isEmpty()) return@withContext null
        val latest = bookings.first()
        HotelClientEntity(
            id = "",
            name = latest.guestName.trim(),
            doc = cleanDoc,
            nationality = normalizeNationality(latest.guestNationality),
            phone = bookings.firstOrNull { it.guestPhone.isNotBlank() }?.guestPhone?.trim() ?: "",
            origin = bookings.firstOrNull { !it.guestOrigin.isNullOrBlank() }?.guestOrigin?.trim() ?: "",
            notes = bookings.firstOrNull { !it.notes.isNullOrBlank() }?.notes?.trim() ?: "",
            totalVisits = bookings.size,
            lastVisitTimestamp = bookings.maxOf { maxOf(it.checkInDate, it.timestamp) }
        )
    }

    /**
     * Busca clientes cuyo nombre coincida con el texto escrito (insensible a tildes/mayúsculas).
     * Devuelve una lista deduplicada para permitir al usuario confirmar o elegir entre homónimos.
     */
    suspend fun findClientsByName(context: Context, rawQuery: String, limit: Int = 8): List<HotelClientEntity> =
        withContext(Dispatchers.IO) {
            val queryNorm = normalizeText(rawQuery)
            if (queryNorm.length < 3) return@withContext emptyList()
            val tokens = queryNorm.split(" ").filter { it.isNotBlank() }

            val dao = AppDatabase.getDatabase(context).hotelDao()
            val allClients = dao.getAllClientsOnce()
            val matches = mutableListOf<HotelClientEntity>()
            val seenKeys = mutableSetOf<String>()

            // 1. Buscar en directorio oficial hotel_clients
            for (c in allClients) {
                val cNorm = normalizeText(c.name)
                if (tokens.all { cNorm.contains(it) }) {
                    val key = normalizeDoc(c.doc).takeIf { it.isNotEmpty() } ?: "ID:${c.id}"
                    if (seenKeys.add(key)) {
                        matches.add(c)
                    }
                }
            }

            // 2. Complementar con bookings históricos que aún no estén en hotel_clients
            val legacyBookings = dao.getAllBookingsOnce().filter {
                it.status != "CANCELLED" && it.guestName.isNotBlank()
            }
            val legacyGrouped = legacyBookings
                .filter { b ->
                    val bNorm = normalizeText(b.guestName)
                    tokens.all { bNorm.contains(it) }
                }
                .groupBy { b ->
                    val d = normalizeDoc(b.guestDoc)
                    if (d.isNotEmpty()) d else "NAME:${normalizeText(b.guestName)}"
                }

            for ((key, group) in legacyGrouped) {
                if (key in seenKeys) continue
                val sorted = group.sortedByDescending { it.timestamp }
                val latest = sorted.first()
                val cleanDoc = normalizeDoc(latest.guestDoc)
                val sameNameAlreadyIn = matches.any {
                    normalizeDoc(it.doc).isEmpty() && cleanDoc.isEmpty() && normalizeText(it.name) == normalizeText(latest.guestName)
                }
                if (sameNameAlreadyIn) continue

                seenKeys.add(key)
                matches.add(
                    HotelClientEntity(
                        id = "",
                        name = latest.guestName.trim(),
                        doc = cleanDoc,
                        nationality = normalizeNationality(latest.guestNationality),
                        phone = sorted.firstOrNull { it.guestPhone.isNotBlank() }?.guestPhone?.trim() ?: "",
                        origin = sorted.firstOrNull { !it.guestOrigin.isNullOrBlank() }?.guestOrigin?.trim() ?: "",
                        notes = sorted.firstOrNull { !it.notes.isNullOrBlank() }?.notes?.trim() ?: "",
                        totalVisits = sorted.size,
                        lastVisitTimestamp = sorted.maxOf { maxOf(it.checkInDate, it.timestamp) }
                    )
                )
            }

            // Ordenar priorizando coincidencia exacta primero, luego más visitas / visita más reciente
            matches.sortedWith(
                compareByDescending<HotelClientEntity> { normalizeText(it.name) == queryNorm }
                    .thenByDescending { normalizeText(it.name).startsWith(queryNorm) }
                    .thenByDescending { it.lastVisitTimestamp }
                    .thenByDescending { it.totalVisits }
            ).take(limit)
        }

    /**
     * Filtra las estadías históricas que pertenecen a un cliente específico (por DNI o nombre si no tiene DNI).
     */
    fun filterBookingsForClient(client: HotelClientEntity, allBookings: List<HotelBookingEntity>): List<HotelBookingEntity> {
        val clientDoc = normalizeDoc(client.doc)
        val clientNameNorm = normalizeText(client.name)
        return allBookings.filter { b ->
            if (b.status == "CANCELLED") return@filter false
            val bDoc = normalizeDoc(b.guestDoc)
            if (clientDoc.isNotEmpty() && bDoc.isNotEmpty()) {
                bDoc == clientDoc
            } else if (clientDoc.isEmpty() && bDoc.isEmpty()) {
                normalizeText(b.guestName) == clientNameNorm
            } else {
                false
            }
        }.sortedByDescending { it.timestamp }
    }
}
