package com.gomezmart.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.play.core.splitinstall.SplitInstallManager
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.databinding.ActivityDownloadedModulesBinding
import com.gomezmart.app.utils.DynamicFeatureModule
import com.gomezmart.app.utils.DynamicModuleManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class DownloadedModulesActivity : BaseActivity() {

    companion object {
        const val EXTRA_LAUNCHED_FROM_MANAGEMENT = "EXTRA_LAUNCHED_FROM_MANAGEMENT"
    }

    private lateinit var binding: ActivityDownloadedModulesBinding
    private lateinit var splitInstallManager: SplitInstallManager
    private lateinit var dynamicModuleManager: DynamicModuleManager
    private var launchedFromManagement = false
    private var shouldExitToMarketOnClose = false

    private val HOTEL_ESTIMATED_SIZE_MB = 4.8
    private val LOANS_ESTIMATED_SIZE_MB = 3.6
    private val PRODUCTS_ESTIMATED_SIZE_MB = 3.9

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadedModulesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = false
        applyWindowInsets(binding.headerDownloadedModules, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.nsvDownloadedModules, applyTop = false, applyBottom = true)

        launchedFromManagement = intent.getBooleanExtra(EXTRA_LAUNCHED_FROM_MANAGEMENT, false)
        splitInstallManager = SplitInstallManagerFactory.create(this)
        dynamicModuleManager = DynamicModuleManager(this)

        binding.btnBackDownloadedModules.setOnClickListener { handleCloseNavigation() }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleCloseNavigation()
            }
        })

        refreshModulesUI()
    }

    private fun handleCloseNavigation() {
        val mustExitToMarket = launchedFromManagement &&
            (shouldExitToMarketOnClose || !dynamicModuleManager.hasAnyModuleInstalled())
        if (mustExitToMarket) {
            val intent = android.content.Intent(this, BuyerHomeActivity::class.java).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(intent)
            overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
            finish()
        } else {
            finish()
            overridePendingTransition(R.anim.stay, R.anim.fade_out)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshModulesUI()
    }

    private fun isModuleInstalledLocally(module: DynamicFeatureModule): Boolean {
        return dynamicModuleManager.isModuleInstalled(module)
    }

    private fun refreshModulesUI() {
        val isHotelInstalled = isModuleInstalledLocally(DynamicFeatureModule.HOTEL)
        val isLoansInstalled = isModuleInstalledLocally(DynamicFeatureModule.LOANS)
        val isProductsInstalled = isModuleInstalledLocally(DynamicFeatureModule.PRODUCTS)

        val hotelSize = if (isHotelInstalled) HOTEL_ESTIMATED_SIZE_MB else 0.0
        val loansSize = if (isLoansInstalled) LOANS_ESTIMATED_SIZE_MB else 0.0
        val productsSize = if (isProductsInstalled) PRODUCTS_ESTIMATED_SIZE_MB else 0.0
        val totalSize = hotelSize + loansSize + productsSize

        binding.tvTotalModulesStorage.text = String.format(Locale.US, "Almacenamiento usado: %.1f MB", totalSize)

        binding.containerInstalledModules.removeAllViews()
        binding.containerAvailableModules.removeAllViews()

        var installedCount = 0
        var availableCount = 0

        fun styleInstallButton(btn: com.google.android.material.button.MaterialButton) {
            btn.text = "Instalar módulo"
            btn.setTextColor(ContextCompat.getColor(this, R.color.white))
            btn.backgroundTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
            btn.strokeWidth = 0
        }

        fun styleUninstallButton(btn: com.google.android.material.button.MaterialButton) {
            btn.text = "Desinstalar"
            btn.setTextColor(ContextCompat.getColor(this, R.color.red_600))
            btn.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            btn.strokeWidth = (1 * resources.displayMetrics.density).toInt()
            btn.setStrokeColorResource(R.color.red_200)
        }

        // --- HOTEL ---
        val hotelCard = binding.cardHotelModule
        (hotelCard.parent as? android.view.ViewGroup)?.removeView(hotelCard)

        if (isHotelInstalled) {
            installedCount++
            binding.tvHotelModuleSize.text = String.format(Locale.US, "Peso estimado: %.1f MB en el dispositivo", HOTEL_ESTIMATED_SIZE_MB)
            binding.chipHotelStatus.text = "Instalado"
            binding.chipHotelStatus.setChipBackgroundColorResource(R.color.emerald_50)
            binding.chipHotelStatus.setTextColor(ContextCompat.getColor(this, R.color.emerald_700))

            binding.btnOpenHotelModule.visibility = View.VISIBLE
            binding.btnOpenHotelModule.setOnClickListener {
                dynamicModuleManager.launchModuleEntry(DynamicFeatureModule.HOTEL)
            }

            styleUninstallButton(binding.btnActionHotelModule)
            binding.btnActionHotelModule.setOnClickListener {
                confirmUninstallModule(DynamicFeatureModule.HOTEL, HOTEL_ESTIMATED_SIZE_MB)
            }
            binding.containerInstalledModules.addView(hotelCard)
        } else {
            availableCount++
            binding.tvHotelModuleSize.text = String.format(Locale.US, "En la nube · ~%.1f MB al instalar", HOTEL_ESTIMATED_SIZE_MB)
            binding.chipHotelStatus.text = "Disponible"
            binding.chipHotelStatus.setChipBackgroundColorResource(R.color.purple_50)
            binding.chipHotelStatus.setTextColor(ContextCompat.getColor(this, R.color.purple_700))

            binding.btnOpenHotelModule.visibility = View.GONE

            styleInstallButton(binding.btnActionHotelModule)
            binding.btnActionHotelModule.setOnClickListener {
                downloadModule(DynamicFeatureModule.HOTEL)
            }
            binding.containerAvailableModules.addView(hotelCard)
        }

        // --- PRÉSTAMOS ---
        val loansCard = binding.cardLoansModule
        (loansCard.parent as? android.view.ViewGroup)?.removeView(loansCard)

        if (isLoansInstalled) {
            installedCount++
            binding.tvLoansModuleSize.text = String.format(Locale.US, "Peso estimado: %.1f MB en el dispositivo", LOANS_ESTIMATED_SIZE_MB)
            binding.chipLoansStatus.text = "Instalado"
            binding.chipLoansStatus.setChipBackgroundColorResource(R.color.emerald_50)
            binding.chipLoansStatus.setTextColor(ContextCompat.getColor(this, R.color.emerald_700))

            binding.btnOpenLoansModule.visibility = View.VISIBLE
            binding.btnOpenLoansModule.setOnClickListener {
                dynamicModuleManager.launchModuleEntry(DynamicFeatureModule.LOANS)
            }

            styleUninstallButton(binding.btnActionLoansModule)
            binding.btnActionLoansModule.setOnClickListener {
                confirmUninstallModule(DynamicFeatureModule.LOANS, LOANS_ESTIMATED_SIZE_MB)
            }
            binding.containerInstalledModules.addView(loansCard)
        } else {
            availableCount++
            binding.tvLoansModuleSize.text = String.format(Locale.US, "En la nube · ~%.1f MB al instalar", LOANS_ESTIMATED_SIZE_MB)
            binding.chipLoansStatus.text = "Disponible"
            binding.chipLoansStatus.setChipBackgroundColorResource(R.color.purple_50)
            binding.chipLoansStatus.setTextColor(ContextCompat.getColor(this, R.color.purple_700))

            binding.btnOpenLoansModule.visibility = View.GONE

            styleInstallButton(binding.btnActionLoansModule)
            binding.btnActionLoansModule.setOnClickListener {
                downloadModule(DynamicFeatureModule.LOANS)
            }
            binding.containerAvailableModules.addView(loansCard)
        }

        // --- PRODUCTOS ---
        val productsCard = binding.cardProductsModule
        (productsCard.parent as? android.view.ViewGroup)?.removeView(productsCard)

        if (isProductsInstalled) {
            installedCount++
            binding.tvProductsModuleSize.text = String.format(Locale.US, "Peso estimado: %.1f MB en el dispositivo", PRODUCTS_ESTIMATED_SIZE_MB)
            binding.chipProductsStatus.text = "Instalado"
            binding.chipProductsStatus.setChipBackgroundColorResource(R.color.emerald_50)
            binding.chipProductsStatus.setTextColor(ContextCompat.getColor(this, R.color.emerald_700))

            binding.btnOpenProductsModule.visibility = View.VISIBLE
            binding.btnOpenProductsModule.setOnClickListener {
                dynamicModuleManager.launchModuleEntry(DynamicFeatureModule.PRODUCTS)
            }

            styleUninstallButton(binding.btnActionProductsModule)
            binding.btnActionProductsModule.setOnClickListener {
                confirmUninstallModule(DynamicFeatureModule.PRODUCTS, PRODUCTS_ESTIMATED_SIZE_MB)
            }
            binding.containerInstalledModules.addView(productsCard)
        } else {
            availableCount++
            binding.tvProductsModuleSize.text = String.format(Locale.US, "En la nube · ~%.1f MB al instalar", PRODUCTS_ESTIMATED_SIZE_MB)
            binding.chipProductsStatus.text = "Disponible"
            binding.chipProductsStatus.setChipBackgroundColorResource(R.color.purple_50)
            binding.chipProductsStatus.setTextColor(ContextCompat.getColor(this, R.color.purple_700))

            binding.btnOpenProductsModule.visibility = View.GONE

            styleInstallButton(binding.btnActionProductsModule)
            binding.btnActionProductsModule.setOnClickListener {
                downloadModule(DynamicFeatureModule.PRODUCTS)
            }
            binding.containerAvailableModules.addView(productsCard)
        }

        if (installedCount == 0) {
            binding.tvTotalModulesStorage.text = "Sin módulos instalados · Listos en la nube"
            binding.cardWelcomeNoModules.visibility = View.VISIBLE
            binding.tvHeaderInstalledModules.visibility = View.GONE
            binding.containerInstalledModules.visibility = View.GONE
        } else {
            val plural = if (installedCount == 1) "1 sistema instalado" else "$installedCount sistemas instalados"
            binding.tvTotalModulesStorage.text = String.format(Locale.US, "%s · %.1f MB usados", plural, totalSize)
            binding.cardWelcomeNoModules.visibility = View.GONE
            binding.tvHeaderInstalledModules.visibility = View.VISIBLE
            binding.containerInstalledModules.visibility = View.VISIBLE
        }

        if (availableCount == 0) {
            binding.tvHeaderAvailableModules.visibility = View.GONE
            binding.containerAvailableModules.visibility = View.GONE
        } else {
            binding.tvHeaderAvailableModules.visibility = View.VISIBLE
            binding.containerAvailableModules.visibility = View.VISIBLE
        }

        checkAndBindModuleData(isHotelInstalled, isLoansInstalled, isProductsInstalled)
    }

    private fun checkAndBindModuleData(isHotelInstalled: Boolean, isLoansInstalled: Boolean, isProductsInstalled: Boolean) {
        val db = AppDatabase.getDatabase(this)

        // --- HOTEL ---
        if (isHotelInstalled) {
            binding.layoutHotelDataSummary.visibility = View.VISIBLE
            lifecycleScope.launch(Dispatchers.IO) {
                val rooms = try { db.hotelDao().getAllRoomsOnce().filter { !it.isDeleted }.size } catch (e: Exception) { 0 }
                val bookings = try { db.hotelDao().getAllBookingsOnce().filter { !it.isDeleted }.size } catch (e: Exception) { 0 }
                val hasData = (rooms + bookings) > 0
                withContext(Dispatchers.Main) {
                    if (hasData) {
                        val habLabel = if (rooms == 1) "1 habitación" else "$rooms habitaciones"
                        val resLabel = if (bookings == 1) "1 reserva" else "$bookings reservas"
                        binding.tvHotelDataSummary.text = "$habLabel • $resLabel"
                        binding.tvHotelDataSummary.setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_900))
                        binding.btnCleanHotelData.visibility = View.VISIBLE
                        binding.btnCleanHotelData.setOnClickListener {
                            confirmWipeModuleData(DynamicFeatureModule.HOTEL, "$habLabel y $resLabel")
                        }
                    } else {
                        binding.tvHotelDataSummary.text = "Sin datos guardados (Limpio)"
                        binding.tvHotelDataSummary.setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_500))
                        binding.btnCleanHotelData.visibility = View.GONE
                    }
                }
            }
        } else {
            binding.layoutHotelDataSummary.visibility = View.GONE
        }

        // --- PRÉSTAMOS ---
        if (isLoansInstalled) {
            binding.layoutLoansDataSummary.visibility = View.VISIBLE
            lifecycleScope.launch(Dispatchers.IO) {
                val clients = try { db.loanDao().getAllClientsOnce().filter { !it.isDeleted }.size } catch (e: Exception) { 0 }
                val loans = try { db.loanDao().getAllLoansOnce().filter { !it.isDeleted }.size } catch (e: Exception) { 0 }
                val hasData = (clients + loans) > 0
                withContext(Dispatchers.Main) {
                    if (hasData) {
                        val cliLabel = if (clients == 1) "1 cliente" else "$clients clientes"
                        val loanLabel = if (loans == 1) "1 préstamo" else "$loans préstamos"
                        binding.tvLoansDataSummary.text = "$cliLabel • $loanLabel"
                        binding.tvLoansDataSummary.setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_900))
                        binding.btnCleanLoansData.visibility = View.VISIBLE
                        binding.btnCleanLoansData.setOnClickListener {
                            confirmWipeModuleData(DynamicFeatureModule.LOANS, "$cliLabel y $loanLabel")
                        }
                    } else {
                        binding.tvLoansDataSummary.text = "Sin datos guardados (Limpio)"
                        binding.tvLoansDataSummary.setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_500))
                        binding.btnCleanLoansData.visibility = View.GONE
                    }
                }
            }
        } else {
            binding.layoutLoansDataSummary.visibility = View.GONE
        }

        // --- PRODUCTOS ---
        if (isProductsInstalled) {
            binding.layoutProductsDataSummary.visibility = View.VISIBLE
            lifecycleScope.launch(Dispatchers.IO) {
                val products = try { db.productDao().allProducts.size } catch (e: Exception) { 0 }
                val sales = try { db.saleDao().allSales.size } catch (e: Exception) { 0 }
                val hasData = (products + sales) > 0
                withContext(Dispatchers.Main) {
                    if (hasData) {
                        val prodLabel = if (products == 1) "1 producto" else "$products productos"
                        val saleLabel = if (sales == 1) "1 venta" else "$sales ventas"
                        binding.tvProductsDataSummary.text = "$prodLabel • $saleLabel"
                        binding.tvProductsDataSummary.setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_900))
                        binding.btnCleanProductsData.visibility = View.VISIBLE
                        binding.btnCleanProductsData.setOnClickListener {
                            confirmWipeModuleData(DynamicFeatureModule.PRODUCTS, "$prodLabel y $saleLabel")
                        }
                    } else {
                        binding.tvProductsDataSummary.text = "Sin datos guardados (Limpio)"
                        binding.tvProductsDataSummary.setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_500))
                        binding.btnCleanProductsData.visibility = View.GONE
                    }
                }
            }
        } else {
            binding.layoutProductsDataSummary.visibility = View.GONE
        }
    }

    private fun confirmWipeModuleData(module: DynamicFeatureModule, details: String) {
        val title = when (module) {
            DynamicFeatureModule.HOTEL -> "Sistema de Hotel"
            DynamicFeatureModule.LOANS -> "Sistema de Préstamos"
            DynamicFeatureModule.PRODUCTS -> "Sistema de Productos e Inventario"
        }

        val message = "⚠️ ¿Deseas limpiar todos los datos guardados en el $title?\n\n" +
                "• Se eliminarán definitivamente: $details.\n" +
                "• El sistema quedará en blanco y listo para usarse desde cero.\n" +
                "• El módulo seguirá instalado en tu dispositivo y tu cuenta no se verá afectada.\n\n" +
                "¿Deseas proceder a dejar este sistema completamente limpio?"

        AlertDialog.Builder(this)
            .setTitle("🗑️ Limpiar Datos de $title")
            .setMessage(message)
            .setPositiveButton("Sí, Limpiar Datos") { _, _ ->
                performWipeDataProcess(module, title)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun performWipeDataProcess(module: DynamicFeatureModule, title: String) {
        val dialogLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 40)
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }

        val progressBar = ProgressBar(this).apply {
            isIndeterminate = true
        }

        val statusText = TextView(this).apply {
            text = "Borrando todos los datos del $title...\nRestaurando sistema a estado limpio."
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_700))
            textAlignment = TextView.TEXT_ALIGNMENT_CENTER
            setPadding(0, 24, 0, 0)
        }

        dialogLayout.addView(progressBar)
        dialogLayout.addView(statusText)

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Limpiando Datos")
            .setView(dialogLayout)
            .setCancelable(false)
            .show()

        lifecycleScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(this@DownloadedModulesActivity)
            try {
                when (module) {
                    DynamicFeatureModule.HOTEL -> {
                        val hotelDao = db.hotelDao()
                        hotelDao.clearAllRooms()
                        hotelDao.clearAllBookings()
                        hotelDao.clearAllCharges()
                        hotelDao.clearAllPayments()
                        hotelDao.clearAllMaintenance()
                        hotelDao.clearAllRoomLayouts()
                        hotelDao.clearAllClients()

                        getSharedPreferences("HotelPrefs", MODE_PRIVATE).edit().clear().apply()
                        getSharedPreferences("HotelToolsPrefs", MODE_PRIVATE).edit().clear().apply()
                        getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                            .remove("hotel_monthly_target")
                            .remove("hotel_monthly_target_customized")
                            .remove("hotel_setup_completed")
                            .apply()
                    }
                    DynamicFeatureModule.LOANS -> {
                        val loanDao = db.loanDao()
                        loanDao.clearAllClients()
                        loanDao.clearAllLoans()
                        loanDao.clearAllInstallments()
                        loanDao.clearAllPayments()
                        loanDao.clearAllExpenses()

                        getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                            .remove("loans_base_capital")
                            .remove("loans_setup_completed")
                            .apply()
                    }
                    DynamicFeatureModule.PRODUCTS -> {
                        db.productDao().clearAllProducts()
                        db.saleDao().clearAllSales()

                        getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                            .remove("products_setup_completed")
                            .apply()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                Toast.makeText(this@DownloadedModulesActivity, "Todos los datos de $title han sido borrados. Sistema completamente limpio ✅", Toast.LENGTH_LONG).show()
                refreshModulesUI()
            }
        }
    }

    private fun confirmUninstallModule(module: DynamicFeatureModule, sizeMb: Double) {
        val title = when (module) {
            DynamicFeatureModule.HOTEL -> "Hotel"
            DynamicFeatureModule.LOANS -> "Préstamos"
            DynamicFeatureModule.PRODUCTS -> "Productos e Inventario"
        }

        val message = "⚠️ Atención: Esto solo borra el módulo del sistema de $title para liberar ~${String.format(Locale.US, "%.1f", sizeMb)} MB en tu dispositivo.\n\n" +
                "• Tus datos guardados están a salvo en la nube (solo para cuentas con sesión iniciada).\n" +
                "• Si tienes datos importantes y estás en Modo Invitado o sin registrarte, vincule su cuenta para salvar sus datos antes de continuar.\n\n" +
                "Para borrar tus datos por completo y tu cuenta, vaya a:\n" +
                "Ajustes > Perfil y Seguridad de Cuenta."

        AlertDialog.Builder(this)
            .setTitle("⚠️ Borrar Módulo de $title")
            .setMessage(message)
            .setPositiveButton("Sí, Borrar Módulo") { _, _ ->
                performDeletionProcess(module, "Sistema de $title", sizeMb)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun performDeletionProcess(module: DynamicFeatureModule, title: String, sizeMb: Double) {
        val dialogLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 40)
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }

        val progressBar = ProgressBar(this).apply {
            isIndeterminate = true
        }

        val statusText = TextView(this).apply {
            text = "Eliminando $title...\nLiberando ~${String.format(Locale.US, "%.1f", sizeMb)} MB de almacenamiento."
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_700))
            textAlignment = TextView.TEXT_ALIGNMENT_CENTER
            setPadding(0, 24, 0, 0)
        }

        dialogLayout.addView(progressBar)
        dialogLayout.addView(statusText)

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Borrando Sistema")
            .setView(dialogLayout)
            .setCancelable(false)
            .show()

        dynamicModuleManager.uninstallModule(module)

        val bType = when (module) {
            DynamicFeatureModule.HOTEL -> "HOTEL"
            DynamicFeatureModule.LOANS -> "LOANS"
            else -> "PRODUCTS"
        }

        // Desinstalar un módulo local solo libera almacenamiento en este dispositivo:
        // JAMÁS degrada el rol canónico ni borra los negocios guardados en la nube.
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val activeType = bizPrefs.getString("business_type", null)
        val noModulesLeft = !dynamicModuleManager.hasAnyModuleInstalled()
        val bizEdit = bizPrefs.edit()
        if (activeType == bType || noModulesLeft) {
            val fallbackType = if (noModulesLeft) null else dynamicModuleManager.firstInstalledBusinessType()
            if (fallbackType != null) {
                bizEdit.putString("business_type", fallbackType)
            } else {
                bizEdit.remove("business_type")
                getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                    .putString("last_active_interface", "MARKET")
                    .commit()
                shouldExitToMarketOnClose = true
            }
        }
        bizEdit.commit()

        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putBoolean("has_shown_guest_system_welcome_$bType", false)
            .putBoolean("just_installed_module_$bType", false)
            .putBoolean("just_installed_module", false)
            .commit()

        Handler(Looper.getMainLooper()).postDelayed({
            if (!isFinishing && !isDestroyed) {
                progressDialog.dismiss()
                Toast.makeText(
                    this,
                    "$title desinstalado (~${String.format(Locale.US, "%.1f", sizeMb)} MB liberados). Tus datos y rol de negocio siguen seguros en la nube ✅",
                    Toast.LENGTH_LONG
                ).show()
                refreshModulesUI()
            }
        }, 1300)
    }

    private fun downloadModule(module: DynamicFeatureModule) {
        val title = when (module) {
            DynamicFeatureModule.HOTEL -> "Sistema de Hotel"
            DynamicFeatureModule.LOANS -> "Sistema de Préstamos"
            DynamicFeatureModule.PRODUCTS -> "Sistema de Productos"
        }

        val dialogLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 40)
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
        }

        val statusText = TextView(this).apply {
            text = "Conectando con Google Play..."
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@DownloadedModulesActivity, R.color.slate_700))
            textAlignment = TextView.TEXT_ALIGNMENT_CENTER
            setPadding(0, 24, 0, 0)
        }

        dialogLayout.addView(progressBar)
        dialogLayout.addView(statusText)

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Instalando $title")
            .setView(dialogLayout)
            .setCancelable(false)
            .show()

        dynamicModuleManager.launchOrDownloadModule(
            module = module,
            autoLaunchOnSuccess = false,
            onProgress = { progress ->
                progressBar.isIndeterminate = false
                progressBar.progress = progress
                statusText.text = "Descargando e instalando $title: $progress%"
            },
            onSuccess = {
                shouldExitToMarketOnClose = false
                if (!isFinishing && !isDestroyed) {
                    progressDialog.dismiss()
                    refreshModulesUI()
                    AlertDialog.Builder(this)
                        .setTitle("$title listo")
                        .setMessage("El módulo se instaló correctamente en tu dispositivo. ¿Deseas abrirlo ahora?")
                        .setPositiveButton("Abrir ahora") { _, _ ->
                            dynamicModuleManager.launchModuleEntry(module)
                        }
                        .setNegativeButton("Seguir aquí", null)
                        .show()
                }
            },
            onError = { msg ->
                if (!isFinishing && !isDestroyed) {
                    progressDialog.dismiss()
                    showModuleInstallErrorDialog(title, msg)
                    refreshModulesUI()
                }
            }
        )
    }
}
