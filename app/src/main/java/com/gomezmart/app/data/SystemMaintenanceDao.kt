package com.gomezmart.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface SystemMaintenanceDao {
    // --- HOTEL ---
    @Query("DELETE FROM hotel_rooms")
    suspend fun clearHotelRooms()

    @Query("DELETE FROM hotel_bookings")
    suspend fun clearHotelBookings()

    @Query("DELETE FROM hotel_room_layouts")
    suspend fun clearHotelLayouts()

    @Query("DELETE FROM hotel_charges")
    suspend fun clearHotelCharges()

    @Query("DELETE FROM hotel_payments")
    suspend fun clearHotelPayments()

    @Query("DELETE FROM hotel_maintenance")
    suspend fun clearHotelMaintenance()

    @Query("DELETE FROM hotel_tools")
    suspend fun clearHotelTools()

    @Query("DELETE FROM hotel_clients")
    suspend fun clearHotelClients()

    @Query("DELETE FROM hotel_extra_products")
    suspend fun clearHotelExtraProducts()

    // --- PRODUCTS ---
    @Query("DELETE FROM products")
    suspend fun clearProducts()

    @Query("DELETE FROM sales")
    suspend fun clearSales()

    @Query("DELETE FROM price_history")
    suspend fun clearPriceHistory()

    @Query("DELETE FROM debtors")
    suspend fun clearFiados()

    @Query("DELETE FROM debts")
    suspend fun clearDebtDetails()

    // --- LOANS ---
    @Query("DELETE FROM loan_clients")
    suspend fun clearLoanClients()

    @Query("DELETE FROM loans")
    suspend fun clearLoans()

    @Query("DELETE FROM loan_installments")
    suspend fun clearLoanInstallments()

    @Query("DELETE FROM loan_expenses")
    suspend fun clearLoanExpenses()

    @Query("DELETE FROM loan_payments")
    suspend fun clearLoanPayments()

    @Query("DELETE FROM loan_budgets")
    suspend fun clearLoanBudgets()

    @Query("DELETE FROM loan_funding_sources")
    suspend fun clearLoanFundingSources()

    // --- GENERAL ---
    @Query("DELETE FROM expenses")
    suspend fun clearExpenses()

    @Query("DELETE FROM accounts")
    suspend fun clearAccounts()

    @Query("DELETE FROM commitments")
    suspend fun clearCommitments()

    @Query("DELETE FROM movement_logs")
    suspend fun clearLogs()

    @Query("DELETE FROM calculations")
    suspend fun clearCalculations()

    @Query("DELETE FROM providers")
    suspend fun clearProviders()

    @Query("DELETE FROM customers")
    suspend fun clearCustomers()

    @Query("DELETE FROM business_debts")
    suspend fun clearBusinessDebts()

    @Query("DELETE FROM cash_sessions")
    suspend fun clearCashSessions()

    /**
     * Limpia únicamente las tablas operativas del negocio actual al cambiar de sistema o
     * entorno colaborativo, PRESERVANDO intactos `local_chats`, `local_chat_messages` y
     * `directory_users` para que el usuario jamás pierda su historial local de mensajería.
     */
    @Transaction
    suspend fun clearBusinessDataOnly() {
        clearHotelRooms()
        clearHotelBookings()
        clearHotelLayouts()
        clearHotelCharges()
        clearHotelPayments()
        clearHotelMaintenance()
        clearHotelTools()
        clearHotelClients()
        clearHotelExtraProducts()
        clearProducts()
        clearSales()
        clearPriceHistory()
        clearFiados()
        clearDebtDetails()
        clearLoanClients()
        clearLoans()
        clearLoanInstallments()
        clearLoanExpenses()
        clearLoanPayments()
        clearLoanBudgets()
        clearLoanFundingSources()
        clearExpenses()
        clearAccounts()
        clearCommitments()
        clearLogs()
        clearCalculations()
        clearProviders()
        clearCustomers()
        clearBusinessDebts()
        clearCashSessions()
    }

    @Transaction
    suspend fun clearHotelDataOnly() {
        clearHotelRooms()
        clearHotelBookings()
        clearHotelLayouts()
        clearHotelCharges()
        clearHotelPayments()
        clearHotelMaintenance()
        clearHotelTools()
        clearHotelClients()
        clearHotelExtraProducts()
    }

    @Transaction
    suspend fun clearLoansDataOnly() {
        clearLoanClients()
        clearLoans()
        clearLoanInstallments()
        clearLoanExpenses()
        clearLoanPayments()
        clearLoanBudgets()
        clearLoanFundingSources()
    }

    @Transaction
    suspend fun clearProductsDataOnly() {
        clearProducts()
        clearSales()
        clearPriceHistory()
        clearFiados()
        clearDebtDetails()
        clearProviders()
        clearCustomers()
        clearCashSessions()
    }

    suspend fun clearSingleBusinessTables(businessType: String) {
        when (businessType.trim().uppercase()) {
            "HOTEL" -> clearHotelDataOnly()
            "LOANS" -> clearLoansDataOnly()
            "PRODUCTS", "STORE" -> clearProductsDataOnly()
        }
    }
}
