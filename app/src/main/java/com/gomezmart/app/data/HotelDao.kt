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
    suspend fun insertRoom(room: HotelRoomEntity)

    @Update
    suspend fun updateRoom(room: HotelRoomEntity)

    @Update
    suspend fun updateRooms(rooms: List<HotelRoomEntity>)

    @Query("UPDATE hotel_rooms SET status = :status WHERE id = :roomId")
    suspend fun updateRoomStatus(roomId: String, status: String)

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
    suspend fun insertBooking(booking: HotelBookingEntity)

    @Update
    suspend fun updateBooking(booking: HotelBookingEntity)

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
    suspend fun insertClient(client: HotelClientEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClients(clients: List<HotelClientEntity>)

    @Update
    suspend fun updateClient(client: HotelClientEntity)

    @Delete
    suspend fun deleteClient(client: HotelClientEntity)

    // --- CHARGES & PAYMENTS ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCharge(charge: HotelChargeEntity)

    @Query("SELECT * FROM hotel_charges WHERE bookingId = :bookingId AND isDeleted = 0")
    fun getChargesForBooking(bookingId: String): Flow<List<HotelChargeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPayment(payment: HotelPaymentEntity)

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
    suspend fun insertMaintenanceReport(report: HotelMaintenanceEntity)

    @Update
    suspend fun updateMaintenanceReport(report: HotelMaintenanceEntity)

    @Query("UPDATE hotel_maintenance SET isDeleted = 1")
    suspend fun deleteAllMaintenanceReports()

    // --- LAYOUTS ---
    @Query("SELECT * FROM hotel_room_layouts WHERE isDeleted = 0")
    fun getAllLayouts(): Flow<List<HotelRoomLayoutEntity>>

    @Query("SELECT * FROM hotel_room_layouts WHERE isDeleted = 0 AND floorId = :floorId")
    fun getLayoutsByFloor(floorId: Int): Flow<List<HotelRoomLayoutEntity>>

    @Query("SELECT DISTINCT floorId FROM hotel_room_layouts WHERE isDeleted = 0 ORDER BY floorId ASC")
    fun getAvailableFloors(): Flow<List<Int>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLayout(layout: HotelRoomLayoutEntity)

    @Update
    suspend fun updateLayout(layout: HotelRoomLayoutEntity)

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

    @Query("UPDATE hotel_bookings SET isSynced = 1 WHERE id = :id")
    suspend fun markBookingSynced(id: String)

    @Query("UPDATE hotel_charges SET isSynced = 1 WHERE id = :id")
    suspend fun markChargeSynced(id: String)

    @Query("UPDATE hotel_payments SET isSynced = 1 WHERE id = :id")
    suspend fun markPaymentSynced(id: String)

    @Query("UPDATE hotel_maintenance SET isSynced = 1 WHERE id = :id")
    suspend fun markMaintenanceSynced(id: String)

    @Query("UPDATE hotel_room_layouts SET isSynced = 1 WHERE id = :id")
    suspend fun markLayoutSynced(id: String)

    @Query("UPDATE hotel_clients SET isSynced = 1 WHERE id = :id")
    suspend fun markClientSynced(id: String)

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
}
