package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Turno de caja (arqueo). Todos los campos son `var` con valor por defecto para que
 * Firestore los restaure con `toObject` usando setters normales.
 *
 * Los campos desde `movementsJson` se agregaron en la versión 79 de la base (control de caja
 * completo). Las versiones anteriores de la app los ignoran y, como la subida es con
 * `SetOptions.merge()`, no los borran.
 */
@Entity(tableName = "cash_sessions")
data class CashSessionEntity(
    @PrimaryKey(autoGenerate = true) var id: Int = 0,
    var startTime: Long = System.currentTimeMillis(),
    var endTime: Long? = null,
    var initialAmount: Double = 0.0,
    var totalSales: Double = 0.0,
    var totalExpenses: Double = 0.0,
    var actualAmount: Double? = null, // Lo que el usuario cuenta físicamente
    var note: String? = null,
    var isOpen: Boolean = true,
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false,

    // --- Control de caja completo (v79) ---
    /** Ingresos, egresos y retiros manuales del turno (JSON de CashRegisterMath.Movement). */
    var movementsJson: String = "",
    /** Conteo por billetes y monedas al cerrar: {"20000": 2, "50": 3} (clave en céntimos). */
    var countJson: String = "",
    /** Efectivo que debía haber en el cajón al cerrar (null en cierres antiguos). */
    var expectedCash: Double? = null,
    var cashSales: Double = 0.0,
    var digitalSales: Double = 0.0,
    var cardSales: Double = 0.0,
    var cashIn: Double = 0.0,
    var cashOut: Double = 0.0,
    var ticketCount: Int = 0,
    /** Efectivo que se deja en el cajón como base para el siguiente turno. */
    var nextFloat: Double? = null,
    var openedBy: String = "",
    var closedBy: String = "",
    var updatedAt: Long = 0L
)
