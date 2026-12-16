package com.gomezmart.feature_hotel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.adapter.ClientRegistryRow
import com.gomezmart.app.adapter.HotelClientRegistryAdapter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelClientEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.databinding.ActivityHotelGuestHistoryBinding
import com.gomezmart.app.databinding.DialogHotelClientDetailBinding
import com.gomezmart.app.databinding.DialogHotelClientFormBinding
import com.gomezmart.app.util.ClientPdfRow
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.HotelClientRegistryExcelGenerator
import com.gomezmart.app.util.HotelClientRegistryHelper
import com.gomezmart.app.util.HotelClientRegistryPdfGenerator
import com.gomezmart.feature_hotel.util.DniBarcodeParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import com.gomezmart.app.util.tr

class HotelGuestHistoryActivity : BaseActivity() {

    private enum class ClientFilter(val label: String) {
        ALL("Todos"),
        FREQUENT("Frecuentes (2+)"),
        VIP("VIP"),
        ALERT("Con alerta"),
        FOREIGNER("Extranjeros")
    }

    private enum class SortOrder(val label: String) {
        LAST_VISIT(tr(R.string.c_mas_recientes)),
        NAME_AZ("Nombre (A–Z)"),
        MOST_VISITS(tr(R.string.c_mas_visitas)),
        HIGHEST_SPENT("Mayor consumo")
    }

    private lateinit var binding: ActivityHotelGuestHistoryBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: HotelClientRegistryAdapter

    private var startDate: Long = 0L
    private var endDate: Long = Long.MAX_VALUE
    private var currentPeriodLabel: String = "Todos"
    private var customDateActive: Boolean = false

    private var isStayBookMode: Boolean = false
    private var currentClientFilter: ClientFilter = ClientFilter.ALL
    private var currentSortOrder: SortOrder = SortOrder.LAST_VISIT
    private var searchQuery: String = ""

    private var cachedClients: List<HotelClientEntity> = emptyList()
    private var cachedBookings: List<HotelBookingEntity> = emptyList()
    private var cachedRooms: List<HotelRoomEntity> = emptyList()
    private var cachedCharges: List<HotelChargeEntity> = emptyList()
    private var displayedRows: List<ClientRegistryRow> = emptyList()

    private var dataJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHotelGuestHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.appBarHistory, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.rvGuestHistory, applyTop = false, applyBottom = true)
        applyWindowInsetsMargins(binding.fabAddClient, applyTop = false, applyBottom = true)

        setupToolbar()
        setupSearchAndSort()
        setupModeToggle()
        setupFilters()
        setupRecyclerView()
        setupFab()

        // Importa automáticamente clientes históricos de hotel_bookings a hotel_clients + Firebase
        lifecycleScope.launch {
            HotelClientRegistryHelper.syncLegacyBookingsToClients(this@HotelGuestHistoryActivity)
        }

        observeData()
    }

    override fun onDestroy() {
        dataJob?.cancel()
        super.onDestroy()
    }

    private fun setupToolbar() {
        binding.toolbarHistory.setNavigationOnClickListener { finish() }
        binding.toolbarHistory.inflateMenu(R.menu.menu_hotel_guest_history)
        binding.toolbarHistory.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_export_history) {
                showExportOptionsDialog()
                true
            } else false
        }
    }

    private fun setupSearchAndSort() {
        binding.etSearchClient.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim() ?: ""
                binding.btnClearSearch.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                rebuildDisplayedList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnClearSearch.setOnClickListener {
            binding.etSearchClient.setText("")
        }

        binding.btnSortClients.setOnClickListener {
            showSortDialog()
        }
    }

    private fun showSortDialog() {
        val orders = SortOrder.values()
        val labels = orders.map { it.label }.toTypedArray()
        val currentIdx = orders.indexOf(currentSortOrder).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_ordenar_lista_por))
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                currentSortOrder = orders[which]
                dialog.dismiss()
                rebuildDisplayedList()
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun setupModeToggle() {
        updateModeUi()
        binding.toggleRegistryMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            isStayBookMode = (checkedId == R.id.btnModeStayBook)
            updateModeUi()
            rebuildDisplayedList()
        }
    }

    private fun updateModeUi() {
        if (isStayBookMode) {
            binding.layoutClientFilters.visibility = View.GONE
            binding.layoutDateFilters.visibility = View.VISIBLE
            binding.tvSummaryLabelCount.text = tr(R.string.c_estadias)
            binding.tvSummaryLabelMiddle.text = tr(R.string.c_noches_2)
            binding.tvSummaryLabelRight.text = tr(R.string.c_recaudacion)
        } else {
            binding.layoutClientFilters.visibility = View.VISIBLE
            binding.layoutDateFilters.visibility = View.GONE
            binding.tvSummaryLabelCount.text = tr(R.string.c_clientes_2)
            binding.tvSummaryLabelMiddle.text = tr(R.string.c_frecuentes)
            binding.tvSummaryLabelRight.text = tr(R.string.c_recaudacion)
        }
    }

    private fun setupFilters() {
        // Filtros inteligentes de personas (pestaña Clientes)
        binding.chipGroupClientFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            currentClientFilter = when (checkedIds.firstOrNull()) {
                R.id.chipClientFrequent -> ClientFilter.FREQUENT
                R.id.chipClientVip -> ClientFilter.VIP
                R.id.chipClientAlert -> ClientFilter.ALERT
                R.id.chipClientForeigner -> ClientFilter.FOREIGNER
                else -> ClientFilter.ALL
            }
            rebuildDisplayedList()
        }

        // Filtros de fecha (pestaña Libro de Estadías)
        binding.chipGroupHistory.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isNotEmpty()) {
                customDateActive = false
            }
            when (checkedIds.firstOrNull()) {
                R.id.chipHistoryAll -> setFilterToAll()
                R.id.chipHistoryToday -> setFilterToToday()
                R.id.chipHistoryYesterday -> setFilterToYesterday()
                R.id.chipHistoryMonth -> setFilterToMonth()
            }
        }

        binding.btnOpenCalendar.setOnClickListener { showDatePicker() }
    }

    private fun setupRecyclerView() {
        adapter = HotelClientRegistryAdapter(
            onClick = { row -> showClientDetailSheet(row) },
            onLongClick = { row -> showDeleteConfirmation(row) }
        )
        binding.rvGuestHistory.layoutManager = LinearLayoutManager(this)
        binding.rvGuestHistory.adapter = adapter
    }

    private fun setupFab() {
        binding.fabAddClient.setOnClickListener {
            showClientFormSheet(existingClient = null)
        }
    }

    private fun setFilterToAll() {
        startDate = 0L
        endDate = Long.MAX_VALUE
        currentPeriodLabel = "Todos"
        rebuildDisplayedList()
    }

    private fun setFilterToToday() {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        startDate = cal.timeInMillis
        endDate = Long.MAX_VALUE
        currentPeriodLabel = "Hoy"
        rebuildDisplayedList()
    }

    private fun setFilterToYesterday() {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        startDate = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59); cal.set(Calendar.MILLISECOND, 999)
        endDate = cal.timeInMillis
        currentPeriodLabel = "Ayer"
        rebuildDisplayedList()
    }

    private fun setFilterToMonth() {
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        startDate = cal.timeInMillis
        endDate = Long.MAX_VALUE
        currentPeriodLabel = "Este Mes"
        rebuildDisplayedList()
    }

    private fun showDatePicker() {
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(tr(R.string.c_seleccionar_dia))
            .setSelection(MaterialDatePicker.todayInUtcMilliseconds())
            .build()

        picker.addOnPositiveButtonClickListener { selection ->
            val calUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            calUtc.timeInMillis = selection
            val localCal = Calendar.getInstance()
            localCal.set(
                calUtc.get(Calendar.YEAR),
                calUtc.get(Calendar.MONTH),
                calUtc.get(Calendar.DAY_OF_MONTH),
                0, 0, 0
            )
            localCal.set(Calendar.MILLISECOND, 0)
            startDate = localCal.timeInMillis
            localCal.set(Calendar.HOUR_OF_DAY, 23); localCal.set(Calendar.MINUTE, 59)
            localCal.set(Calendar.SECOND, 59); localCal.set(Calendar.MILLISECOND, 999)
            endDate = localCal.timeInMillis

            binding.chipGroupHistory.clearCheck()
            val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            currentPeriodLabel = sdf.format(Date(startDate))
            customDateActive = true
            rebuildDisplayedList()
        }
        picker.show(supportFragmentManager, "DATE_PICKER")
    }

    private fun observeData() {
        dataJob?.cancel()
        dataJob = lifecycleScope.launch {
            combine(
                database.hotelDao().getAllClients(),
                database.hotelDao().getAllBookings(),
                database.hotelDao().getAllRooms(),
                database.hotelDao().getAllChargesFlow()
            ) { clients, bookings, rooms, charges ->
                DataSnapshot(clients, bookings, rooms, charges)
            }.collectLatest { snapshot ->
                cachedClients = snapshot.clients
                cachedBookings = snapshot.bookings
                cachedRooms = snapshot.rooms
                cachedCharges = snapshot.charges
                rebuildDisplayedList()
            }
        }
    }

    private fun rebuildDisplayedList() {
        val queryNorm = HotelClientRegistryHelper.normalizeText(searchQuery)
        val filterByDate = isStayBookMode && !(startDate == 0L && endDate == Long.MAX_VALUE)

        val roomsMap = cachedRooms.associateBy { it.id }
        val chargesByBooking = cachedCharges.groupBy { it.bookingId }
        val validBookings = cachedBookings.filter {
            it.status != "CANCELLED" && it.status != "CONFIRMED"
        }

        val rows = mutableListOf<ClientRegistryRow>()
        var totalRevenue = 0.0
        var middleMetricCount = 0

        if (isStayBookMode) {
            // MODO LIBRO DE ESTADÍAS (cronológico, 1 fila por cada estadía)
            val clientsByDoc = cachedClients
                .filter { HotelClientRegistryHelper.normalizeDoc(it.doc).isNotEmpty() }
                .associateBy { HotelClientRegistryHelper.normalizeDoc(it.doc) }
            val clientsByName = cachedClients.associateBy { HotelClientRegistryHelper.normalizeText(it.name) }

            for (booking in validBookings) {
                if (filterByDate && booking.timestamp !in startDate..endDate) continue

                val room = roomsMap[booking.roomId]
                val extra = chargesByBooking[booking.id].orEmpty().sumOf { it.amount }
                val totalAccount = booking.totalAmount + extra
                val nights = TimeUnit.MILLISECONDS.toDays(booking.checkOutDate - booking.checkInDate).toInt().coerceAtLeast(1)

                val matchedClient = clientsByDoc[HotelClientRegistryHelper.normalizeDoc(booking.guestDoc)]
                    ?: clientsByName[HotelClientRegistryHelper.normalizeText(booking.guestName)]
                    ?: HotelClientEntity(
                        id = "",
                        name = booking.guestName,
                        doc = booking.guestDoc,
                        nationality = HotelClientRegistryHelper.normalizeNationality(booking.guestNationality),
                        phone = booking.guestPhone,
                        origin = booking.guestOrigin ?: "",
                        notes = booking.notes ?: "",
                        totalVisits = 1,
                        lastVisitTimestamp = booking.timestamp,
                        isSynced = booking.isSynced
                    )

                if (queryNorm.isNotEmpty() && !matchesSearch(matchedClient, queryNorm, room?.number)) continue

                val docLabel = if (booking.guestDoc.isNotBlank()) "DNI ${booking.guestDoc}" else "Sin doc"
                val roomTxt = "Hab. ${room?.number ?: "?"}"
                val meta = "$docLabel · $roomTxt · ${nights}n"

                rows.add(
                    ClientRegistryRow(
                        rowId = "BOOK_${booking.id}",
                        client = matchedClient,
                        bookingId = booking.id,
                        isStayBookRow = true,
                        displayMeta = meta,
                        badgeText = "",
                        badgeHighlightMoney = true,
                        dateTimestamp = booking.timestamp,
                        totalSpent = totalAccount,
                        stayRoomLabel = roomTxt,
                        stayNights = nights
                    )
                )
                totalRevenue += totalAccount
                middleMetricCount += nights
            }
        } else {
            // MODO DIRECTORIO DE CLIENTES (únicos, consolidados, incluye manuales)
            for (client in cachedClients) {
                val clientStays = HotelClientRegistryHelper.filterBookingsForClient(client, validBookings)
                val visitsCount = maxOf(clientStays.size, client.totalVisits)

                // Aplicar filtro de categoría de cliente
                val matchesCategory = when (currentClientFilter) {
                    ClientFilter.ALL -> true
                    ClientFilter.FREQUENT -> visitsCount >= 2
                    ClientFilter.VIP -> client.clientTag.equals("VIP", ignoreCase = true)
                    ClientFilter.ALERT -> client.clientTag.equals("ALERT", ignoreCase = true)
                    ClientFilter.FOREIGNER -> client.nationality.equals("FOREIGNER", ignoreCase = true)
                }
                if (!matchesCategory) continue

                if (queryNorm.isNotEmpty() && !matchesSearch(client, queryNorm, null)) continue

                val spent = clientStays.sumOf { b ->
                    b.totalAmount + chargesByBooking[b.id].orEmpty().sumOf { it.amount }
                }
                val lastDate = maxOf(
                    client.lastVisitTimestamp,
                    clientStays.maxOfOrNull { it.timestamp } ?: 0L
                )

                val metaParts = mutableListOf<String>()
                if (client.doc.isNotBlank()) metaParts.add("Doc ${client.doc}")
                if (client.phone.isNotBlank()) metaParts.add(client.phone)
                if (client.origin.isNotBlank()) metaParts.add(client.origin)
                if (metaParts.isEmpty()) {
                    metaParts.add(if (client.notes.isNotBlank()) client.notes else "Sin datos adicionales")
                }

                val badge = when {
                    visitsCount == 0 -> "Registrado"
                    visitsCount == 1 -> "1 visita"
                    else -> "$visitsCount visitas"
                }

                rows.add(
                    ClientRegistryRow(
                        rowId = "CLIENT_${client.id}",
                        client = client.copy(totalVisits = visitsCount, lastVisitTimestamp = lastDate),
                        isStayBookRow = false,
                        displayMeta = metaParts.joinToString(" · "),
                        badgeText = badge,
                        badgeHighlightMoney = false,
                        dateTimestamp = if (lastDate > 0L) lastDate else client.createdAt,
                        totalSpent = spent
                    )
                )

                totalRevenue += spent
                if (visitsCount >= 2) middleMetricCount++
            }
        }

        // Aplicar orden seleccionado
        val sortedRows = when (currentSortOrder) {
            SortOrder.LAST_VISIT -> rows.sortedByDescending { it.dateTimestamp }
            SortOrder.NAME_AZ -> rows.sortedBy { HotelClientRegistryHelper.normalizeText(it.client.name) }
            SortOrder.MOST_VISITS -> rows.sortedWith(
                compareByDescending<ClientRegistryRow> { it.client.totalVisits }
                    .thenByDescending { it.dateTimestamp }
            )
            SortOrder.HIGHEST_SPENT -> rows.sortedWith(
                compareByDescending<ClientRegistryRow> { it.totalSpent }
                    .thenByDescending { it.dateTimestamp }
            )
        }

        // Etiqueta informativa discreta para fecha personalizada u orden activo
        val hintParts = mutableListOf<String>()
        if (isStayBookMode && customDateActive) hintParts.add("Fecha: $currentPeriodLabel")
        if (currentSortOrder != SortOrder.LAST_VISIT) hintParts.add("Orden: ${currentSortOrder.label}")
        if (hintParts.isNotEmpty()) {
            binding.tvSelectedDateLabel.text = hintParts.joinToString("  ·  ")
            binding.tvSelectedDateLabel.visibility = View.VISIBLE
        } else {
            binding.tvSelectedDateLabel.visibility = View.GONE
        }

        displayedRows = sortedRows
        binding.tvGuestCount.text = sortedRows.size.toString()
        binding.tvVisitsCount.text = middleMetricCount.toString()
        binding.tvTotalRevenue.text = CurrencyManager.format(totalRevenue, this)

        val isEmpty = sortedRows.isEmpty()
        binding.rvGuestHistory.visibility = if (isEmpty) View.GONE else View.VISIBLE
        binding.layoutEmptyHistory.visibility = if (isEmpty) View.VISIBLE else View.GONE
        if (isEmpty) {
            if (searchQuery.isNotEmpty()) {
                binding.tvEmptyTitle.text = tr(R.string.c_sin_resultados_para, searchQuery)
                binding.tvEmptySubtitle.text = tr(R.string.c_intenta_con_otro_nombre_numero_de)
            } else if (isStayBookMode && filterByDate) {
                binding.tvEmptyTitle.text = tr(R.string.c_sin_estadias_en, currentPeriodLabel)
                binding.tvEmptySubtitle.text = tr(R.string.c_cambia_el_filtro_a_todos_o)
            } else if (!isStayBookMode && currentClientFilter != ClientFilter.ALL) {
                binding.tvEmptyTitle.text = tr(R.string.c_sin_clientes_en, currentClientFilter.label)
                binding.tvEmptySubtitle.text = tr(R.string.c_puedes_etiquetar_clientes_como_vip_o)
            } else {
                binding.tvEmptyTitle.text = tr(R.string.c_aun_no_hay_clientes_registrados)
                binding.tvEmptySubtitle.text = tr(R.string.c_los_clientes_se_guardan_automaticamente)
            }
        }

        adapter.submitList(sortedRows)
    }

    private fun matchesSearch(client: HotelClientEntity, queryNorm: String, roomNum: String?): Boolean {
        val tagText = when (client.clientTag.uppercase(Locale.ROOT)) {
            "VIP" -> "vip"
            "ALERT" -> "alerta"
            else -> ""
        }
        val haystack = listOf(
            client.name,
            client.doc,
            client.phone,
            client.origin,
            client.notes,
            tagText,
            roomNum ?: ""
        ).joinToString(" ") { HotelClientRegistryHelper.normalizeText(it) }
        return queryNorm.split(" ").filter { it.isNotBlank() }.all { haystack.contains(it) }
    }

    // -------------------------------------------------------------------------
    // FICHA DETALLADA DEL CLIENTE (BOTTOM SHEET) + HOSPEDAR AHORA
    // -------------------------------------------------------------------------
    private fun showClientDetailSheet(row: ClientRegistryRow) {
        val client = row.client
        val sheetDialog = BottomSheetDialog(this)
        val detailBinding = DialogHotelClientDetailBinding.inflate(layoutInflater)
        sheetDialog.setContentView(detailBinding.root)
        sheetDialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheetDialog.behavior.skipCollapsed = true

        val validBookings = cachedBookings.filter { it.status != "CANCELLED" && it.status != "CONFIRMED" }
        val roomsMap = cachedRooms.associateBy { it.id }
        val chargesByBooking = cachedCharges.groupBy { it.bookingId }
        val stays = HotelClientRegistryHelper.filterBookingsForClient(client, validBookings)

        val totalNights = stays.sumOf {
            TimeUnit.MILLISECONDS.toDays(it.checkOutDate - it.checkInDate).toInt().coerceAtLeast(1)
        }
        val totalSpent = stays.sumOf { b ->
            b.totalAmount + chargesByBooking[b.id].orEmpty().sumOf { it.amount }
        }
        val visitsCount = maxOf(stays.size, client.totalVisits)

        val initials = client.name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.let { parts ->
            when {
                parts.isEmpty() -> "?"
                parts.size == 1 -> parts[0].take(2).uppercase()
                else -> "${parts[0].first()}${parts[1].first()}".uppercase()
            }
        }

        detailBinding.tvDetailInitials.text = initials
        detailBinding.tvDetailName.text = client.name.ifBlank { "Sin nombre" }
        detailBinding.tvDetailNationality.text = if (client.nationality == "FOREIGNER") "Extranjero" else "Nacional"
        detailBinding.tvDetailSyncBadge.text = if (client.isSynced) tr(R.string.c_en_la_nube) else "⏳ Pendiente sync"

        // Etiqueta VIP / Alerta en la ficha
        when (client.clientTag.uppercase(Locale.ROOT)) {
            "VIP" -> {
                detailBinding.tvDetailTagBadge.visibility = View.VISIBLE
                detailBinding.tvDetailTagBadge.text = tr(R.string.c_vip)
                detailBinding.tvDetailTagBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                detailBinding.tvDetailTagBadge.setTextColor(Color.parseColor("#B45309"))
                detailBinding.tvDetailInitials.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                detailBinding.tvDetailInitials.setTextColor(Color.parseColor("#B45309"))

                detailBinding.cardDetailTagCallout.visibility = View.VISIBLE
                detailBinding.cardDetailTagCallout.setCardBackgroundColor(Color.parseColor("#FFFBEB"))
                detailBinding.cardDetailTagCallout.strokeColor = Color.parseColor("#FDE68A")
                detailBinding.tvDetailTagCallout.setTextColor(Color.parseColor("#B45309"))
                detailBinding.tvDetailTagCallout.text = if (client.notes.isNotBlank()) {
                    "⭐ Cliente VIP · ${client.notes}"
                } else {
                    tr(R.string.c_cliente_vip_destacado_del_hotel)
                }
            }
            "ALERT" -> {
                detailBinding.tvDetailTagBadge.visibility = View.VISIBLE
                detailBinding.tvDetailTagBadge.text = tr(R.string.c_alerta)
                detailBinding.tvDetailTagBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                detailBinding.tvDetailTagBadge.setTextColor(Color.parseColor("#DC2626"))
                detailBinding.tvDetailInitials.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                detailBinding.tvDetailInitials.setTextColor(Color.parseColor("#DC2626"))

                detailBinding.cardDetailTagCallout.visibility = View.VISIBLE
                detailBinding.cardDetailTagCallout.setCardBackgroundColor(Color.parseColor("#FEF2F2"))
                detailBinding.cardDetailTagCallout.strokeColor = Color.parseColor("#FECACA")
                detailBinding.tvDetailTagCallout.setTextColor(Color.parseColor("#B91C1C"))
                detailBinding.tvDetailTagCallout.text = if (client.notes.isNotBlank()) {
                    "⚠️ Alerta: ${client.notes}"
                } else {
                    tr(R.string.c_cliente_marcado_con_alerta_revisar_antes)
                }
            }
            else -> {
                detailBinding.tvDetailTagBadge.visibility = View.GONE
                detailBinding.cardDetailTagCallout.visibility = View.GONE
                detailBinding.tvDetailInitials.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
                detailBinding.tvDetailInitials.setTextColor(Color.parseColor("#5B21B6"))
            }
        }

        detailBinding.tvDetailVisits.text = visitsCount.toString()
        detailBinding.tvDetailNights.text = totalNights.toString()
        detailBinding.tvDetailTotalSpent.text = CurrencyManager.format(totalSpent, this)

        detailBinding.tvDetailDoc.text = client.doc.ifBlank { "No registrado" }
        detailBinding.btnCopyDoc.visibility = if (client.doc.isNotBlank()) View.VISIBLE else View.GONE
        detailBinding.btnCopyDoc.setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Documento", client.doc))
            Toast.makeText(this, tr(R.string.c_documento_copiado), Toast.LENGTH_SHORT).show()
        }

        detailBinding.tvDetailPhone.text = client.phone.ifBlank { "No registrado" }
        val hasPhone = client.phone.isNotBlank()
        detailBinding.btnCallClient.visibility = if (hasPhone) View.VISIBLE else View.GONE
        detailBinding.btnWhatsappClient.visibility = if (hasPhone) View.VISIBLE else View.GONE
        if (hasPhone) {
            detailBinding.btnCallClient.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${client.phone}")))
                } catch (_: Exception) {
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_el_marcador), Toast.LENGTH_SHORT).show()
                }
            }
            detailBinding.btnWhatsappClient.setOnClickListener {
                try {
                    val digits = client.phone.replace(Regex("[^0-9+]"), "")
                    val waNumber = if (digits.startsWith("+")) digits.drop(1) else if (digits.length == 9) "51$digits" else digits
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$waNumber")))
                } catch (_: Exception) {
                    Toast.makeText(this, tr(R.string.c_whatsapp_no_disponible), Toast.LENGTH_SHORT).show()
                }
            }
        }

        detailBinding.tvDetailOrigin.text = client.origin.ifBlank { "No especificada" }
        detailBinding.tvDetailNotes.text = client.notes.ifBlank { tr(R.string.c_sin_descripcion_o_notas_adicionales) }

        // Renderizar historial de estadías del cliente
        detailBinding.tvDetailStaysHeader.text = tr(R.string.c_historial_de_estadias, stays.size)
        detailBinding.layoutDetailStaysList.removeAllViews()
        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        if (stays.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = tr(R.string.c_registrado_manualmente_aun_no_registra_e)
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12.5f
                setPadding(4, 6, 4, 6)
            }
            detailBinding.layoutDetailStaysList.addView(emptyTv)
        } else {
            stays.take(15).forEach { b ->
                val room = roomsMap[b.roomId]
                val extra = chargesByBooking[b.id].orEmpty().sumOf { it.amount }
                val amt = b.totalAmount + extra
                val nights = TimeUnit.MILLISECONDS.toDays(b.checkOutDate - b.checkInDate).toInt().coerceAtLeast(1)

                val stayRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(24, 18, 24, 18)
                    setBackgroundColor(Color.parseColor("#F8FAFC"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 10 }
                }

                val leftCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val topLine = TextView(this).apply {
                    text = tr(R.string.c_hab_piso_noche_s, room?.number ?: "?", room?.floor ?: 1, nights)
                    setTextColor(Color.parseColor("#0F172A"))
                    textSize = 13f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                val bottomLine = TextView(this).apply {
                    val statusTxt = if (b.status == "CHECKED_IN") "Hospedado ahora" else "Finalizada"
                    text = "${sdf.format(Date(b.timestamp))} · $statusTxt"
                    setTextColor(Color.parseColor("#64748B"))
                    textSize = 11.5f
                }
                leftCol.addView(topLine)
                leftCol.addView(bottomLine)

                val rightAmt = TextView(this).apply {
                    text = CurrencyManager.format(amt, this@HotelGuestHistoryActivity)
                    setTextColor(Color.parseColor("#059669"))
                    textSize = 13.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }

                stayRow.addView(leftCol)
                stayRow.addView(rightAmt)
                detailBinding.layoutDetailStaysList.addView(stayRow)
            }
        }

        // Botón rápido: Hospedar ahora (Check-In directo eligiendo habitación libre)
        detailBinding.btnDetailQuickCheckIn.setOnClickListener {
            sheetDialog.dismiss()
            showQuickRoomPickerForCheckIn(client)
        }

        detailBinding.btnDetailEdit.setOnClickListener {
            sheetDialog.dismiss()
            showClientFormSheet(existingClient = client)
        }

        detailBinding.btnDetailExportPdf.setOnClickListener {
            exportSingleClientPdf(client, stays, roomsMap, chargesByBooking, totalSpent)
        }

        detailBinding.btnDetailDelete.setOnClickListener {
            sheetDialog.dismiss()
            showDeleteConfirmation(row)
        }

        sheetDialog.show()
    }

    private fun showQuickRoomPickerForCheckIn(client: HotelClientEntity) {
        val freeRooms = cachedRooms
            .filter { !it.isDeleted && it.status.equals("FREE", ignoreCase = true) }
            .sortedWith(
                compareBy<HotelRoomEntity> { it.floor }
                    .thenBy { it.number.toIntOrNull() ?: Int.MAX_VALUE }
                    .thenBy { it.number }
            )

        if (freeRooms.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_no_hay_habitaciones_libres_en_este), Toast.LENGTH_LONG).show()
            return
        }

        val labels = freeRooms.map { room ->
            val rate = CurrencyManager.format(room.baseRate, this)
            "Hab. ${room.number}  ·  Piso ${room.floor} (${room.type})  ·  $rate/noche"
        }.toTypedArray()

        val title = if (client.clientTag.equals("ALERT", ignoreCase = true)) {
            tr(R.string.c_elegir_habitacion, client.name)
        } else {
            tr(R.string.c_elegir_habitacion_para, client.name)
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                val room = freeRooms[which]
                val intent = Intent(this, HotelCheckInActivity::class.java).apply {
                    putExtra("ROOM_ID", room.id)
                    putExtra("ROOM_NUMBER", room.number)
                    putExtra("BASE_RATE", room.baseRate)
                    putExtra("GUEST_NAME", client.name)
                    putExtra("GUEST_DOC", client.doc)
                    putExtra("GUEST_PHONE", client.phone)
                    putExtra("GUEST_ORIGIN", client.origin)
                    putExtra("GUEST_NATIONALITY", client.nationality)
                    putExtra("CLIENT_ID", client.id)
                    putExtra("CLIENT_TAG", client.clientTag)
                    putExtra("CLIENT_NOTES", client.notes)
                }
                startActivity(intent)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    // -------------------------------------------------------------------------
    // FORMULARIO MANUAL: NUEVO CLIENTE / EDITAR CLIENTE (CON ETIQUETA + FIREBASE)
    // -------------------------------------------------------------------------
    private fun showClientFormSheet(existingClient: HotelClientEntity?) {
        val sheetDialog = BottomSheetDialog(this)
        val formBinding = DialogHotelClientFormBinding.inflate(layoutInflater)
        sheetDialog.setContentView(formBinding.root)
        sheetDialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheetDialog.behavior.skipCollapsed = true

        val isEdit = existingClient != null && existingClient.id.isNotBlank()
        formBinding.tvClientFormTitle.text = if (isEdit) "Editar Cliente" else "Registrar Nuevo Cliente"
        formBinding.btnFormSave.text = if (isEdit) "Guardar Cambios" else "Guardar Cliente"

        fun styleTagToggle(checkedId: Int) {
            fun applyStyle(btn: MaterialButton, selected: Boolean, bgHex: String, textHex: String, strokeHex: String) {
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (selected) bgHex else "#FFFFFF"))
                btn.setTextColor(Color.parseColor(if (selected) textHex else "#475569"))
                btn.strokeColor = ColorStateList.valueOf(Color.parseColor(if (selected) strokeHex else "#CBD5E1"))
            }
            applyStyle(formBinding.btnFormTagNormal, checkedId == R.id.btnFormTagNormal, "#EDE9FE", "#5B21B6", "#7C3AED")
            applyStyle(formBinding.btnFormTagVip, checkedId == R.id.btnFormTagVip, "#FEF3C7", "#B45309", "#F59E0B")
            applyStyle(formBinding.btnFormTagAlert, checkedId == R.id.btnFormTagAlert, "#FEE2E2", "#DC2626", "#EF4444")
        }

        if (existingClient != null) {
            if (existingClient.nationality == "FOREIGNER") {
                formBinding.toggleFormNationality.check(R.id.btnFormForeigner)
                formBinding.layoutFormDoc.hint = tr(R.string.c_pasaporte_carnet_extranjeria)
                formBinding.etFormDoc.inputType = InputType.TYPE_CLASS_TEXT
            } else {
                formBinding.toggleFormNationality.check(R.id.btnFormNational)
            }
            val tagBtnId = when (existingClient.clientTag.uppercase(Locale.ROOT)) {
                "VIP" -> R.id.btnFormTagVip
                "ALERT" -> R.id.btnFormTagAlert
                else -> R.id.btnFormTagNormal
            }
            formBinding.toggleFormClientTag.check(tagBtnId)
            styleTagToggle(tagBtnId)

            formBinding.etFormDoc.setText(existingClient.doc)
            formBinding.etFormName.setText(existingClient.name)
            formBinding.etFormPhone.setText(existingClient.phone)
            formBinding.etFormOrigin.setText(existingClient.origin)
            formBinding.etFormNotes.setText(existingClient.notes)
        } else {
            styleTagToggle(R.id.btnFormTagNormal)
        }

        formBinding.toggleFormClientTag.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) styleTagToggle(checkedId)
        }

        formBinding.toggleFormNationality.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            if (checkedId == R.id.btnFormForeigner) {
                formBinding.layoutFormDoc.hint = tr(R.string.c_pasaporte_carnet_extranjeria)
                formBinding.etFormDoc.inputType = InputType.TYPE_CLASS_TEXT
            } else {
                formBinding.layoutFormDoc.hint = tr(R.string.c_dni_ruc_documento)
                formBinding.etFormDoc.inputType = InputType.TYPE_CLASS_NUMBER
            }
        }

        // Escáner de DNI por cámara dentro del formulario manual
        formBinding.btnFormScanDni.setOnClickListener {
            try {
                val options = GmsBarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                    .enableAutoZoom()
                    .build()
                GmsBarcodeScanning.getClient(this, options).startScan()
                    .addOnSuccessListener { barcode ->
                        val raw = barcode.rawValue ?: ""
                        if (raw.isNotEmpty()) {
                            val parsed = DniBarcodeParser.parse(raw)
                            parsed.dni?.let { formBinding.etFormDoc.setText(it) }
                            parsed.fullName?.let { formBinding.etFormName.setText(it) }
                            Toast.makeText(this, tr(R.string.c_documento_escaneado), Toast.LENGTH_SHORT).show()
                        }
                    }
                    .addOnFailureListener {
                        Toast.makeText(this, tr(R.string.c_escaneo_cancelado), Toast.LENGTH_SHORT).show()
                    }
            } catch (_: Exception) {
                Toast.makeText(this, tr(R.string.c_escaner_no_disponible), Toast.LENGTH_SHORT).show()
            }
        }

        formBinding.btnFormCancel.setOnClickListener { sheetDialog.dismiss() }

        formBinding.btnFormSave.setOnClickListener {
            val name = formBinding.etFormName.text?.toString()?.trim() ?: ""
            val doc = HotelClientRegistryHelper.normalizeDoc(formBinding.etFormDoc.text?.toString())
            val phone = formBinding.etFormPhone.text?.toString()?.trim() ?: ""
            val origin = formBinding.etFormOrigin.text?.toString()?.trim() ?: ""
            val notes = formBinding.etFormNotes.text?.toString()?.trim() ?: ""
            val nationality = if (formBinding.toggleFormNationality.checkedButtonId == R.id.btnFormForeigner) {
                "FOREIGNER"
            } else {
                "NATIONAL"
            }
            val selectedTag = when (formBinding.toggleFormClientTag.checkedButtonId) {
                R.id.btnFormTagVip -> "VIP"
                R.id.btnFormTagAlert -> "ALERT"
                else -> "NORMAL"
            }

            if (name.isEmpty()) {
                formBinding.etFormName.error = tr(R.string.c_ingresa_el_nombre_del_cliente)
                return@setOnClickListener
            }

            lifecycleScope.launch {
                // Validar duplicado por DNI si es nuevo o cambió de DNI
                if (doc.isNotEmpty()) {
                    val duplicate = withContext(Dispatchers.IO) { database.hotelDao().getClientByDoc(doc) }
                    if (duplicate != null && duplicate.id != existingClient?.id) {
                        AlertDialog.Builder(this@HotelGuestHistoryActivity)
                            .setTitle(tr(R.string.c_documento_ya_registrado))
                            .setMessage(tr(R.string.c_ya_existe_un_cliente_registrado_con, doc, duplicate.name))
                            .setPositiveButton(tr(R.string.c_actualizar_existente)) { _, _ ->
                                saveClientToRoomAndCloud(
                                    duplicate.copy(
                                        name = name,
                                        doc = doc,
                                        nationality = nationality,
                                        phone = phone.ifBlank { duplicate.phone },
                                        origin = origin.ifBlank { duplicate.origin },
                                        notes = notes.ifBlank { duplicate.notes },
                                        clientTag = selectedTag,
                                        updatedAt = System.currentTimeMillis(),
                                        isSynced = false,
                                        isDeleted = false
                                    ),
                                    sheetDialog
                                )
                            }
                            .setNegativeButton(tr(R.string.c_cancelar), null)
                            .show()
                        return@launch
                    }
                }

                val now = System.currentTimeMillis()
                val entity = if (isEdit && existingClient != null) {
                    existingClient.copy(
                        name = name,
                        doc = doc,
                        nationality = nationality,
                        phone = phone,
                        origin = origin,
                        notes = notes,
                        clientTag = selectedTag,
                        updatedAt = now,
                        isSynced = false,
                        isDeleted = false
                    )
                } else {
                    HotelClientEntity(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        doc = doc,
                        nationality = nationality,
                        phone = phone,
                        origin = origin,
                        notes = notes,
                        clientTag = selectedTag,
                        totalVisits = 0,
                        lastVisitTimestamp = 0L,
                        createdAt = now,
                        updatedAt = now,
                        isSynced = false,
                        isDeleted = false
                    )
                }
                saveClientToRoomAndCloud(entity, sheetDialog)
            }
        }

        sheetDialog.show()
    }

    private fun saveClientToRoomAndCloud(client: HotelClientEntity, dialog: BottomSheetDialog) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                database.hotelDao().insertClient(client)
            }
            SyncManager(this@HotelGuestHistoryActivity).syncHotelClientToCloud(client)
            dialog.dismiss()
            Toast.makeText(this@HotelGuestHistoryActivity, tr(R.string.c_cliente_guardado_y_sincronizado), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteConfirmation(row: ClientRegistryRow) {
        val isBooking = row.isStayBookRow && !row.bookingId.isNullOrBlank()
        val title = if (isBooking) tr(R.string.c_eliminar_registro_de_estadia) else tr(R.string.c_eliminar_cliente_del_registro)
        val msg = if (isBooking) {
            tr(R.string.c_seguro_que_deseas_eliminar_esta_estadia, row.client.name)
        } else {
            tr(R.string.c_seguro_que_deseas_eliminar_a_de, row.client.name)
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch {
                    if (isBooking) {
                        val booking = withContext(Dispatchers.IO) {
                            cachedBookings.find { it.id == row.bookingId }
                        }
                        booking?.let {
                            val updated = it.copy(isDeleted = true)
                            withContext(Dispatchers.IO) { database.hotelDao().updateBooking(updated) }
                            SyncManager(this@HotelGuestHistoryActivity).syncHotelBookingToCloud(updated)
                            Toast.makeText(this@HotelGuestHistoryActivity, tr(R.string.c_estadia_eliminada), Toast.LENGTH_SHORT).show()
                        }
                    } else if (row.client.id.isNotBlank()) {
                        val deleted = row.client.copy(isDeleted = true, updatedAt = System.currentTimeMillis(), isSynced = false)
                        withContext(Dispatchers.IO) { database.hotelDao().updateClient(deleted) }
                        SyncManager(this@HotelGuestHistoryActivity).syncHotelClientToCloud(deleted)
                        Toast.makeText(this@HotelGuestHistoryActivity, tr(R.string.c_cliente_eliminado), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    // -------------------------------------------------------------------------
    // EXPORTACIÓN PROFESIONAL: PDF REAL / EXCEL .XLSX REAL / TEXTO WHATSAPP
    // -------------------------------------------------------------------------
    private fun showExportOptionsDialog() {
        if (displayedRows.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_no_hay_clientes_en_la_lista), Toast.LENGTH_SHORT).show()
            return
        }

        val options = arrayOf(
            "📄 Exportar a PDF (Documento A4)",
            "📊 Exportar a Excel (.xlsx)",
            "💬 Compartir resumen (Texto / WhatsApp)"
        )

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_exportar_registro_de_clientes))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportListToPdf()
                    1 -> exportListToExcel()
                    2 -> shareReportText()
                }
            }
            .show()
    }

    private fun buildExportNotes(tag: String, notes: String): String {
        val prefix = when (tag.uppercase(Locale.ROOT)) {
            "VIP" -> "[VIP]"
            "ALERT" -> "[ALERTA]"
            else -> ""
        }
        return listOf(prefix, notes.trim()).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun buildPdfRows(): List<ClientPdfRow> {
        return displayedRows.map { r ->
            ClientPdfRow(
                name = r.client.name,
                doc = r.client.doc,
                phone = r.client.phone,
                origin = r.client.origin,
                nationality = r.client.nationality,
                notes = buildExportNotes(r.client.clientTag, r.client.notes),
                visitsCount = r.client.totalVisits,
                totalSpent = r.totalSpent,
                lastDateTimestamp = r.dateTimestamp,
                roomLabel = r.stayRoomLabel,
                nights = r.stayNights,
                clientTag = r.client.clientTag
            )
        }
    }

    private fun getHotelName(): String {
        val bizPrefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return bizPrefs.getString("HOTEL_name", null)
            ?: bizPrefs.getString("business_name", null)
            ?: "Mi Hotel"
    }

    private fun getActiveExportLabel(): String {
        val base = if (isStayBookMode) currentPeriodLabel else currentClientFilter.label
        return if (searchQuery.isNotBlank()) "$base · \"$searchQuery\"" else base
    }

    private fun exportListToPdf() {
        val rows = buildPdfRows()
        val label = getActiveExportLabel()
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    HotelClientRegistryPdfGenerator.generateDirectoryPdf(
                        context = this@HotelGuestHistoryActivity,
                        hotelName = getHotelName(),
                        periodLabel = label,
                        rows = rows,
                        isStayBookMode = isStayBookMode
                    )
                }
                shareFile(file, "application/pdf", tr(R.string.c_exportar_registro_de_clientes_pdf))
            } catch (e: Exception) {
                Toast.makeText(this@HotelGuestHistoryActivity, tr(R.string.c_error_al_generar_pdf_2, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportListToExcel() {
        val rows = buildPdfRows()
        val label = getActiveExportLabel()
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    HotelClientRegistryExcelGenerator.generateXlsx(
                        context = this@HotelGuestHistoryActivity,
                        hotelName = getHotelName(),
                        periodLabel = label,
                        rows = rows,
                        isStayBookMode = isStayBookMode
                    )
                }
                shareFile(
                    file,
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    tr(R.string.c_exportar_registro_de_clientes_excel)
                )
            } catch (e: Exception) {
                Toast.makeText(this@HotelGuestHistoryActivity, tr(R.string.c_error_al_generar_excel, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportSingleClientPdf(
        client: HotelClientEntity,
        stays: List<HotelBookingEntity>,
        roomsMap: Map<String, HotelRoomEntity>,
        chargesByBooking: Map<String, List<HotelChargeEntity>>,
        totalSpent: Double
    ) {
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val clientRow = ClientPdfRow(
                        name = client.name,
                        doc = client.doc,
                        phone = client.phone,
                        origin = client.origin,
                        nationality = client.nationality,
                        notes = buildExportNotes(client.clientTag, client.notes),
                        visitsCount = maxOf(stays.size, client.totalVisits),
                        totalSpent = totalSpent,
                        lastDateTimestamp = client.lastVisitTimestamp,
                        clientTag = client.clientTag
                    )
                    val stayRows = stays.map { b ->
                        val room = roomsMap[b.roomId]
                        val extra = chargesByBooking[b.id].orEmpty().sumOf { it.amount }
                        val nights = TimeUnit.MILLISECONDS.toDays(b.checkOutDate - b.checkInDate).toInt().coerceAtLeast(1)
                        ClientPdfRow(
                            name = client.name,
                            doc = client.doc,
                            phone = client.phone,
                            origin = client.origin,
                            nationality = client.nationality,
                            notes = b.notes ?: "",
                            visitsCount = 1,
                            totalSpent = b.totalAmount + extra,
                            lastDateTimestamp = b.timestamp,
                            roomLabel = "Hab. ${room?.number ?: "?"} (Piso ${room?.floor ?: 1})",
                            nights = nights,
                            clientTag = client.clientTag
                        )
                    }
                    HotelClientRegistryPdfGenerator.generateSingleClientPdf(
                        context = this@HotelGuestHistoryActivity,
                        hotelName = getHotelName(),
                        client = clientRow,
                        stays = stayRows
                    )
                }
                shareFile(file, "application/pdf", tr(R.string.c_compartir_ficha_del_cliente_pdf))
            } catch (e: Exception) {
                Toast.makeText(this@HotelGuestHistoryActivity, tr(R.string.c_error_al_generar_pdf_2, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun shareFile(file: File, mimeType: String, chooserTitle: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, chooserTitle))
    }

    private fun shareReportText() {
        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val sb = StringBuilder()
        val title = if (isStayBookMode) tr(R.string.c_libro_de_estadias) else "REGISTRO DE CLIENTES"
        sb.append("🏨 *$title - ${getHotelName().uppercase()}*\n")
        sb.append("Filtro: ${getActiveExportLabel()}\n")
        sb.append("------------------------------------------\n")
        sb.append("📋 *Total:* ${displayedRows.size} registro(s)\n")
        sb.append(tr(R.string.c_recaudacion_2, binding.tvTotalRevenue.text))
        sb.append("------------------------------------------\n\n")

        displayedRows.forEachIndexed { idx, row ->
            val c = row.client
            val nat = if (c.nationality == "FOREIGNER") "Extranjero" else "Nacional"
            val dateStr = if (row.dateTimestamp > 0L) sdf.format(Date(row.dateTimestamp)) else "Manual"
            val tagMark = when (c.clientTag.uppercase(Locale.ROOT)) {
                "VIP" -> " ⭐VIP"
                "ALERT" -> " ⚠️ALERTA"
                else -> ""
            }
            sb.append("${idx + 1}. *${c.name}*$tagMark\n")
            sb.append("   • Doc: ${c.doc.ifBlank { "-" }} ($nat)")
            if (c.phone.isNotBlank()) sb.append(" | Tel: ${c.phone}")
            sb.append("\n")
            if (c.origin.isNotBlank()) sb.append("   • Procedencia: ${c.origin}\n")
            if (isStayBookMode) {
                sb.append("   • ${row.stayRoomLabel} | ${row.stayNights} noche(s) | $dateStr | ${CurrencyManager.format(row.totalSpent, this)}\n")
            } else {
                sb.append(tr(R.string.c_ult_fecha, row.badgeText, dateStr))
            }
            if (c.notes.isNotBlank()) sb.append("   • Nota: ${c.notes}\n")
            sb.append("\n")
        }

        sb.append("------------------------------------------\n")
        sb.append("Generado desde GoMezMart")

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Registro de Clientes")
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(shareIntent, tr(R.string.c_compartir_registro_de_clientes)))
    }

    private data class DataSnapshot(
        val clients: List<HotelClientEntity>,
        val bookings: List<HotelBookingEntity>,
        val rooms: List<HotelRoomEntity>,
        val charges: List<HotelChargeEntity>
    )
}
