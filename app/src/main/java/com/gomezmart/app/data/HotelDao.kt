package com.gomezmart.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface HotelDao {
    // --- ROOMS ---
    @Query("SELECT * FROM hotel_rooms WHERE isDeleted = 0 ORDER BY floor ASC, CAST(number AS INTEGER) ASC, number ASC")
    fun getAllRooms(): Flow<List<HotelRoomEntity>>

    @Query("SELECT * FROM hotel_rooms WHERE isDeleted = 0")
    suspend fun getAllRoomsOnce(): List<HotelRoomEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoomRaw(room: HotelRoomEntity)

    @Update
    suspend fun updateRoomRaw(room: HotelRoomEntity)

    @Update
    suspend fun updateRoomsRaw(rooms: List<HotelRoomEntity>)

    @Query("UPDATE hotel_rooms SET status = :status, isSynced = 0, updatedAt = :updatedAt WHERE id = :roomId")
    suspend fun updateRoomStatusRaw(roomId: String, status: String, updatedAt: Long)

    suspend fun insertRoom(room: HotelRoomEntity) {
        val toSave = if (room.isSynced) room else room.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(room.updatedAt)
        )
        insertRoomRaw(toSave)
    }

    suspend fun updateRoom(room: HotelRoomEntity) {
        val toSave = if (room.isSynced) room else room.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(room.updatedAt)
        )
        updateRoomRaw(toSave)
    }

    suspend fun updateRooms(rooms: List<HotelRoomEntity>) {
        if (rooms.isEmpty()) return
        val toSave = rooms.map { room ->
            if (room.isSynced) room else room.copy(
                updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(room.updatedAt)
            )
        }
        updateRoomsRaw(toSave)
    }

    suspend fun updateRoomStatus(roomId: String, status: String) {
        val prev = getRoomById(roomId)?.updatedAt ?: 0L
        updateRoomStatusRaw(roomId, status, com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(prev))
    }

    @Query("SELECT * FROM hotel_rooms WHERE id = :id")
    suspend fun getRoomById(id: String): HotelRoomEntity?

    @Query("SELECT * FROM hotel_rooms WHERE number = :number AND isDeleted = 0 LIMIT 1")
    suspend fun getRoomByNumber(number: String): HotelRoomEntity?

    @Query("SELECT * FROM hotel_rooms WHERE roomTypeId = :typeId AND isDeleted = 0")
    suspend fun getRoomsByTypeId(typeId: String): List<HotelRoomEntity>

    // --- TIPOS DE HABITACIÓN (PLANES) ---
    @Query("SELECT * FROM hotel_room_types WHERE isDeleted = 0 ORDER BY baseRate ASC, name ASC")
    fun getAllRoomTypes(): Flow<List<HotelRoomTypeEntity>>

    @Query("SELECT * FROM hotel_room_types WHERE isDeleted = 0 ORDER BY baseRate ASC, name ASC")
    suspend fun getAllRoomTypesOnce(): List<HotelRoomTypeEntity>

    /** Incluye los borrados (para fusionar con la nube sin resucitarlos). */
    @Query("SELECT * FROM hotel_room_types")
    suspend fun getAllRoomTypesIncludingDeleted(): List<HotelRoomTypeEntity>

    @Query("SELECT * FROM hotel_room_types WHERE id = :id")
    suspend fun getRoomTypeById(id: String): HotelRoomTypeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoomType(type: HotelRoomTypeEntity)

    // --- BOOKINGS ---
    @Query("SELECT * FROM hotel_bookings WHERE isDeleted = 0")
    fun getAllBookings(): Flow<List<HotelBookingEntity>>

    @Query("SELECT * FROM hotel_bookings WHERE isDeleted = 0")
    suspend fun getAllBookingsOnce(): List<HotelBookingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookingRaw(booking: HotelBookingEntity)

    @Update
    suspend fun updateBookingRaw(booking: HotelBookingEntity)

    suspend fun insertBooking(booking: HotelBookingEntity) {
        val toSave = if (booking.isSynced) booking else booking.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(booking.updatedAt)
        )
        insertBookingRaw(toSave)
    }

    suspend fun updateBooking(booking: HotelBookingEntity) {
        val toSave = if (booking.isSynced) booking else booking.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(booking.updatedAt)
        )
        updateBookingRaw(toSave)
    }

    @Query("SELECT * FROM hotel_bookings WHERE roomId = :roomId AND status = 'CHECKED_IN' AND isDeleted = 0 LIMIT 1")
    suspend fun getActiveBookingForRoom(roomId: String): HotelBookingEntity?

    @Query("SELECT * FROM hotel_bookings WHERE roomId = :roomId AND isDeleted = 0 ORDER BY checkInDate DESC LIMIT 1")
    suspend fun getLatestBookingForRoom(roomId: String): HotelBookingEntity?

    @Query("SELECT * FROM hotel_bookings WHERE guestDoc = :doc AND isDeleted = 0 ORDER BY checkInDate DESC LIMIT 1")
    suspend fun getLastBookingByGuestDoc(doc: String): HotelBookingEntity?

    @Query("SELECT * FROM hotel_bookings WHERE guestDoc = :doc AND isDeleted = 0 ORDER BY timestamp DESC")
    suspend fun getBookingsByGuestDoc(doc: String): List<HotelBookingEntity>

    @Query("SELECT * FROM hotel_bookings WHERE LOWER(guestName) LIKE '%' || LOWER(:query) || '%' AND isDeleted = 0 ORDER BY timestamp DESC")
    suspend fun searchBookingsByGuestName(query: String): List<HotelBookingEntity>

    @Query("SELECT * FROM hotel_bookings WHERE checkInDate >= :startOfDay AND checkInDate <= :endOfDay AND isDeleted = 0")
    fun getArrivalsForDay(startOfDay: Long, endOfDay: Long): Flow<List<HotelBookingEntity>>

    // --- CLIENTS (REGISTRO DE CLIENTES) ---
    @Query("SELECT * FROM hotel_clients WHERE isDeleted = 0 ORDER BY CASE WHEN lastVisitTimestamp > 0 THEN lastVisitTimestamp ELSE updatedAt END DESC, name ASC")
    fun getAllClients(): Flow<List<HotelClientEntity>>

    @Query("SELECT * FROM hotel_clients WHERE isDeleted = 0")
    suspend fun getAllClientsOnce(): List<HotelClientEntity>

    @Query("SELECT * FROM hotel_clients WHERE id = :id LIMIT 1")
    suspend fun getClientById(id: String): HotelClientEntity?

    @Query("SELECT * FROM hotel_clients WHERE LOWER(TRIM(doc)) = LOWER(TRIM(:doc)) AND TRIM(doc) != '' AND isDeleted = 0 ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getClientByDoc(doc: String): HotelClientEntity?

    @Query("SELECT * FROM hotel_clients WHERE LOWER(name) LIKE '%' || LOWER(:query) || '%' AND isDeleted = 0 ORDER BY lastVisitTimestamp DESC, updatedAt DESC")
    suspend fun searchClientsByName(query: String): List<HotelClientEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClientRaw(client: HotelClientEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClients(clients: List<HotelClientEntity>)

    @Update
    suspend fun updateClientRaw(client: HotelClientEntity)

    suspend fun insertClient(client: HotelClientEntity) {
        val toSave = if (client.isSynced) client else client.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(client.updatedAt)
        )
        insertClientRaw(toSave)
    }

    suspend fun updateClient(client: HotelClientEntity) {
        val toSave = if (client.isSynced) client else client.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(client.updatedAt)
        )
        updateClientRaw(toSave)
    }

    @Delete
    suspend fun deleteClient(client: HotelClientEntity)

    // --- CHARGES & PAYMENTS ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChargeRaw(charge: HotelChargeEntity)

    suspend fun insertCharge(charge: HotelChargeEntity) {
        val toSave = if (charge.isSynced) charge else charge.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(charge.updatedAt)
        )
        insertChargeRaw(toSave)
    }

    @Query("SELECT * FROM hotel_charges WHERE bookingId = :bookingId AND isDeleted = 0")
    fun getChargesForBooking(bookingId: String): Flow<List<HotelChargeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPaymentRaw(payment: HotelPaymentEntity)

    suspend fun insertPayment(payment: HotelPaymentEntity) {
        val toSave = if (payment.isSynced) payment else payment.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(payment.updatedAt)
        )
        insertPaymentRaw(toSave)
    }

    @Query("SELECT * FROM hotel_payments WHERE bookingId = :bookingId AND isDeleted = 0")
    fun getPaymentsForBooking(bookingId: String): Flow<List<HotelPaymentEntity>>

    @Query("SELECT SUM(amount) FROM hotel_charges WHERE bookingId = :bookingId AND isDeleted = 0")
    suspend fun getTotalCharges(bookingId: String): Double?

    @Query("SELECT SUM(amount) FROM hotel_payments WHERE bookingId = :bookingId AND isDeleted = 0")
    suspend fun getTotalPayments(bookingId: String): Double?

    @Query("SELECT * FROM hotel_payments WHERE isDeleted = 0")
    fun getAllPaymentsFlow(): Flow<List<HotelPaymentEntity>>

    @Query("SELECT * FROM hotel_charges WHERE isDeleted = 0")
    fun getAllChargesFlow(): Flow<List<HotelChargeEntity>>

    // --- MAINTENANCE ---
    @Query("SELECT * FROM hotel_maintenance WHERE isDeleted = 0")
    fun getAllMaintenanceReports(): Flow<List<HotelMaintenanceEntity>>

    @Query("SELECT * FROM hotel_maintenance WHERE roomId = :roomId AND status = 'PENDING' AND isDeleted = 0")
    fun getPendingMaintenanceForRoom(roomId: String): Flow<List<HotelMaintenanceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMaintenanceReportRaw(report: HotelMaintenanceEntity)

    @Update
    suspend fun updateMaintenanceReportRaw(report: HotelMaintenanceEntity)

    @Query("UPDATE hotel_maintenance SET isDeleted = 1, isSynced = 0, updatedAt = :updatedAt")
    suspend fun deleteAllMaintenanceReportsRaw(updatedAt: Long)

    suspend fun insertMaintenanceReport(report: HotelMaintenanceEntity) {
        val toSave = if (report.isSynced) report else report.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(report.updatedAt)
        )
        insertMaintenanceReportRaw(toSave)
    }

    suspend fun updateMaintenanceReport(report: HotelMaintenanceEntity) {
        val toSave = if (report.isSynced) report else report.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(report.updatedAt)
        )
        updateMaintenanceReportRaw(toSave)
    }

    suspend fun deleteAllMaintenanceReports() {
        deleteAllMaintenanceReportsRaw(System.currentTimeMillis())
    }

    // --- LAYOUTS ---
    @Query("SELECT * FROM hotel_room_layouts WHERE isDeleted = 0")
    fun getAllLayouts(): Flow<List<HotelRoomLayoutEntity>>

    @Query("SELECT * FROM hotel_room_layouts WHERE isDeleted = 0 AND floorId = :floorId")
    fun getLayoutsByFloor(floorId: Int): Flow<List<HotelRoomLayoutEntity>>

    @Query("SELECT DISTINCT floorId FROM hotel_room_layouts WHERE isDeleted = 0 ORDER BY floorId ASC")
    fun getAvailableFloors(): Flow<List<Int>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLayoutRaw(layout: HotelRoomLayoutEntity)

    @Update
    suspend fun updateLayoutRaw(layout: HotelRoomLayoutEntity)

    suspend fun insertLayout(layout: HotelRoomLayoutEntity) {
        val toSave = if (layout.isSynced) layout else layout.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(layout.updatedAt)
        )
        insertLayoutRaw(toSave)
    }

    suspend fun updateLayout(layout: HotelRoomLayoutEntity) {
        val toSave = if (layout.isSynced) layout else layout.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(layout.updatedAt)
        )
        updateLayoutRaw(toSave)
    }

    @Delete
    suspend fun deleteLayout(layout: HotelRoomLayoutEntity)

    // --- SYNC HELPERS ---
    @Query("SELECT * FROM hotel_rooms WHERE isSynced = 0")
    suspend fun getUnsyncedRooms(): List<HotelRoomEntity>

    @Query("SELECT * FROM hotel_bookings WHERE isSynced = 0")
    suspend fun getUnsyncedBookings(): List<HotelBookingEntity>

    @Query("SELECT * FROM hotel_charges WHERE isSynced = 0")
    suspend fun getUnsyncedCharges(): List<HotelChargeEntity>

    @Query("SELECT * FROM hotel_payments WHERE isSynced = 0")
    suspend fun getUnsyncedPayments(): List<HotelPaymentEntity>

    @Query("SELECT * FROM hotel_maintenance WHERE isSynced = 0")
    suspend fun getUnsyncedMaintenance(): List<HotelMaintenanceEntity>

    @Query("SELECT * FROM hotel_room_layouts WHERE isSynced = 0")
    suspend fun getUnsyncedLayouts(): List<HotelRoomLayoutEntity>

    @Query("SELECT * FROM hotel_clients WHERE isSynced = 0")
    suspend fun getUnsyncedClients(): List<HotelClientEntity>

    @Query("UPDATE hotel_rooms SET isSynced = 1 WHERE id = :id")
    suspend fun markRoomSynced(id: String)

    @Query("UPDATE hotel_rooms SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markRoomSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_rooms SET photoUrl = :photoUrl, extraPhotoUrls = :extraPhotoUrls, isSynced = :isSynced WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markRoomSyncedWithPhotosIfUnchanged(
        id: String,
        photoUrl: String?,
        extraPhotoUrls: String,
        isSynced: Boolean,
        sentUpdatedAt: Long
    ): Int

    @Query("UPDATE hotel_bookings SET isSynced = 1 WHERE id = :id")
    suspend fun markBookingSynced(id: String)

    @Query("UPDATE hotel_bookings SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markBookingSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_charges SET isSynced = 1 WHERE id = :id")
    suspend fun markChargeSynced(id: String)

    @Query("UPDATE hotel_charges SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markChargeSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_payments SET isSynced = 1 WHERE id = :id")
    suspend fun markPaymentSynced(id: String)

    @Query("UPDATE hotel_payments SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markPaymentSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_maintenance SET isSynced = 1 WHERE id = :id")
    suspend fun markMaintenanceSynced(id: String)

    @Query("UPDATE hotel_maintenance SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markMaintenanceSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_room_layouts SET isSynced = 1 WHERE id = :id")
    suspend fun markLayoutSynced(id: String)

    @Query("UPDATE hotel_room_layouts SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markLayoutSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_clients SET isSynced = 1 WHERE id = :id")
    suspend fun markClientSynced(id: String)

    @Query("UPDATE hotel_clients SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markClientSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Delete
    suspend fun deleteRoom(room: HotelRoomEntity)

    @Delete
    suspend fun deleteBooking(booking: HotelBookingEntity)

    @Delete
    suspend fun deleteCharge(charge: HotelChargeEntity)

    @Delete
    suspend fun deletePayment(payment: HotelPaymentEntity)

    @Delete
    suspend fun deleteMaintenance(report: HotelMaintenanceEntity)

    @Query("SELECT * FROM hotel_rooms WHERE isDeleted = 1")
    suspend fun getDeletedRooms(): List<HotelRoomEntity>

    @Query("SELECT * FROM hotel_bookings WHERE isDeleted = 1")
    suspend fun getDeletedBookings(): List<HotelBookingEntity>

    @Query("SELECT * FROM hotel_charges WHERE isDeleted = 1")
    suspend fun getDeletedCharges(): List<HotelChargeEntity>

    @Query("SELECT * FROM hotel_payments WHERE isDeleted = 1")
    suspend fun getDeletedPayments(): List<HotelPaymentEntity>

    @Query("SELECT * FROM hotel_maintenance WHERE isDeleted = 1")
    suspend fun getDeletedMaintenance(): List<HotelMaintenanceEntity>

    @Query("SELECT * FROM hotel_room_layouts WHERE isDeleted = 1")
    suspend fun getDeletedLayouts(): List<HotelRoomLayoutEntity>

    @Query("SELECT * FROM hotel_clients WHERE isDeleted = 1")
    suspend fun getDeletedClients(): List<HotelClientEntity>

    @Query("DELETE FROM hotel_rooms WHERE id = :id")
    suspend fun deleteRoomHard(id: String)

    @Query("DELETE FROM hotel_bookings WHERE id = :id")
    suspend fun deleteBookingHard(id: String)

    @Query("DELETE FROM hotel_charges WHERE id = :id")
    suspend fun deleteChargeHard(id: String)

    @Query("DELETE FROM hotel_payments WHERE id = :id")
    suspend fun deletePaymentHard(id: String)

    @Query("DELETE FROM hotel_maintenance WHERE id = :id")
    suspend fun deleteMaintenanceHard(id: String)

    @Query("DELETE FROM hotel_room_layouts WHERE id = :id")
    suspend fun deleteLayoutHard(id: String)

    @Query("DELETE FROM hotel_clients WHERE id = :id")
    suspend fun deleteClientHard(id: String)

    @Query("DELETE FROM hotel_rooms")
    suspend fun clearAllRooms()

    @Query("DELETE FROM hotel_bookings")
    suspend fun clearAllBookings()

    @Query("DELETE FROM hotel_charges")
    suspend fun clearAllCharges()

    @Query("DELETE FROM hotel_payments")
    suspend fun clearAllPayments()

    @Query("DELETE FROM hotel_maintenance")
    suspend fun clearAllMaintenance()

    @Query("DELETE FROM hotel_room_layouts")
    suspend fun clearAllRoomLayouts()

    @Query("DELETE FROM hotel_clients")
    suspend fun clearAllClients()

    @Query("SELECT * FROM hotel_bookings WHERE id = :id LIMIT 1")
    suspend fun getBookingById(id: String): HotelBookingEntity?

    @Query("SELECT * FROM hotel_charges WHERE id = :id LIMIT 1")
    suspend fun getChargeById(id: String): HotelChargeEntity?

    @Query("SELECT * FROM hotel_payments WHERE id = :id LIMIT 1")
    suspend fun getPaymentById(id: String): HotelPaymentEntity?

    @Query("SELECT * FROM hotel_maintenance WHERE id = :id LIMIT 1")
    suspend fun getMaintenanceById(id: String): HotelMaintenanceEntity?

    @Query("SELECT * FROM hotel_room_layouts WHERE id = :id LIMIT 1")
    suspend fun getLayoutById(id: String): HotelRoomLayoutEntity?

    // --- PRODUCTOS ADICIONALES (MINIBAR / TIENDA DEL HOTEL) ---
    @Query("SELECT * FROM hotel_extra_products WHERE isDeleted = 0 ORDER BY name COLLATE NOCASE ASC")
    fun getAllExtraProducts(): Flow<List<HotelExtraProductEntity>>

    @Query("SELECT * FROM hotel_extra_products WHERE isDeleted = 0 ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAllExtraProductsOnce(): List<HotelExtraProductEntity>

    @Query("SELECT * FROM hotel_extra_products WHERE id = :id LIMIT 1")
    suspend fun getExtraProductById(id: String): HotelExtraProductEntity?

    @Query("SELECT * FROM hotel_extra_products WHERE LOWER(TRIM(barcode)) = LOWER(TRIM(:barcode)) AND TRIM(barcode) != '' AND isDeleted = 0 LIMIT 1")
    suspend fun getExtraProductByBarcode(barcode: String): HotelExtraProductEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExtraProductRaw(product: HotelExtraProductEntity)

    @Update
    suspend fun updateExtraProductRaw(product: HotelExtraProductEntity)

    suspend fun insertExtraProduct(product: HotelExtraProductEntity) {
        val toSave = if (product.isSynced) product else product.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(product.updatedAt)
        )
        insertExtraProductRaw(toSave)
    }

    suspend fun updateExtraProduct(product: HotelExtraProductEntity) {
        val toSave = if (product.isSynced) product else product.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(product.updatedAt)
        )
        updateExtraProductRaw(toSave)
    }

    @Query("SELECT * FROM hotel_extra_products WHERE isSynced = 0")
    suspend fun getUnsyncedExtraProducts(): List<HotelExtraProductEntity>

    @Query("SELECT * FROM hotel_extra_products WHERE isDeleted = 1")
    suspend fun getDeletedExtraProducts(): List<HotelExtraProductEntity>

    @Query("UPDATE hotel_extra_products SET isSynced = 1 WHERE id = :id")
    suspend fun markExtraProductSynced(id: String)

    @Query("UPDATE hotel_extra_products SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markExtraProductSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("UPDATE hotel_extra_products SET photoUrl = :photoUrl, isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markExtraProductSyncedWithPhotoIfUnchanged(id: String, photoUrl: String, sentUpdatedAt: Long): Int

    @Query("DELETE FROM hotel_extra_products WHERE id = :id")
    suspend fun deleteExtraProductHard(id: String)

    @Query("DELETE FROM hotel_extra_products")
    suspend fun clearAllExtraProducts()
}
