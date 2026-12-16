package com.gomezmart.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.databinding.ActivityLoanStoreProfileBinding
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import com.gomezmart.app.util.tr

class LoanStoreProfileActivity : BaseActivity() {

    private lateinit var binding: ActivityLoanStoreProfileBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private var storeId: String = ""
    private var currentLat: Double = 0.0
    private var currentLng: Double = 0.0
    private var currentAddress: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoanStoreProfileBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.toolbarLoanStore, applyTop = true, applyBottom = false)

        storeId = intent.getStringExtra("STORE_ID") ?: (auth.currentUser?.uid ?: "")
        val isOwner = intent.getBooleanExtra("IS_OWNER", false) || (storeId.isNotEmpty() && storeId == auth.currentUser?.uid)

        binding.btnBackLoanStore.setOnClickListener { finish() }
        binding.toolbarLoanStore.setNavigationOnClickListener { finish() }
        binding.btnLoanChatOwner.setOnClickListener {
            val sName = binding.tvLoanStoreName.text?.toString()?.takeIf { it.isNotBlank() } ?: "Financiera"
            openChatWithStoreOwner(storeId, sName)
        }
        binding.tvLoanStoreAddress.setOnClickListener {
            openLocationInMaps()
        }
        val showLoanVerifiedInfo = View.OnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_financiera_oficial_verificada))
                .setMessage(tr(R.string.c_esta_financiera_cuenta_con_la_insignia))
                .setIcon(R.drawable.ic_verified_official)
                .setPositiveButton(tr(R.string.c_entendido), null)
                .show()
        }
        binding.ivVerifiedBadgeLoanStore.setOnClickListener(showLoanVerifiedInfo)
        binding.ivLoanLogoVerifiedSeal.setOnClickListener(showLoanVerifiedInfo)
        binding.pillLoanStoreVerified.setOnClickListener(showLoanVerifiedInfo)

        if (isOwner) {
            binding.btnEditLoanStore.visibility = View.VISIBLE
            binding.btnReportLoanStore.visibility = View.GONE
            binding.btnEditLoanStore.setOnClickListener {
                if (requireLoginForGuest(tr(R.string.c_editar_tu_financiera_en_el_mercado))) return@setOnClickListener
                startActivity(Intent(this, LoanStoreEditorActivity::class.java))
            }
        } else {
            binding.btnReportLoanStore.visibility = View.VISIBLE
            binding.btnReportLoanStore.setOnClickListener {
                val sName = binding.tvLoanStoreName.text?.toString()?.takeIf { it.isNotBlank() } ?: "Financiera"
                com.gomezmart.app.util.ModerationReportHelper.showReportStoreDialog(
                    activity = this,
                    storeOwnerUid = storeId,
                    storeName = sName,
                    businessType = "LOANS"
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadStoreData()
    }

    private fun openLocationInMaps() {
        try {
            val uri = if (currentLat != 0.0 && currentLng != 0.0) {
                Uri.parse("geo:$currentLat,$currentLng?q=$currentLat,$currentLng(${Uri.encode(binding.tvLoanStoreName.text.toString())})")
            } else if (currentAddress.isNotEmpty()) {
                Uri.parse("geo:0,0?q=${Uri.encode(currentAddress)}")
            } else return
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_el_mapa), Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadStoreData() {
        if (storeId.isEmpty()) return
        val isOwner = intent.getBooleanExtra("IS_OWNER", false) || (storeId.isNotEmpty() && storeId == auth.currentUser?.uid)

        lifecycleScope.launch {
            try {
                val doc = db.collection("users").document(storeId)
                    .collection("settings").document("LOANS").get().await()

                if (doc.exists()) {
                    val isBanned = com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)
                    if (isBanned && !isOwner) {
                        Toast.makeText(this@LoanStoreProfileActivity, tr(R.string.c_esta_pagina_no_esta_disponible_temporalm), Toast.LENGTH_LONG).show()
                        finish()
                        return@launch
                    } else if (isBanned && isOwner) {
                        val reason = com.gomezmart.app.util.ModerationReportHelper.getBanReason(doc)
                        val msg = if (reason.isNotEmpty()) {
                            "Tu página fue suspendida temporalmente del Mercado.\n\nMotivo: $reason"
                        } else {
                            "Tu página fue suspendida temporalmente del Mercado por revisión de moderación."
                        }
                        androidx.appcompat.app.AlertDialog.Builder(this@LoanStoreProfileActivity)
                            .setTitle(tr(R.string.c_pagina_suspendida))
                            .setMessage(msg)
                            .setPositiveButton(tr(R.string.c_entendido), null)
                            .setNeutralButton(tr(R.string.c_contactar_soporte)) { _, _ ->
                                showReportErrorDialog(this@LoanStoreProfileActivity)
                            }
                            .show()
                    }
                    val name = doc.getString("business_name") ?: "Financiera GoMezMart"
                    val desc = doc.getString("business_description") ?: ""
                    val reqs = doc.getString("loan_requirements") ?: "No se especificaron requisitos."
                    val addr = doc.getString("business_address") ?: "Dirección no disponible"
                    val phone = doc.getString("business_phone") ?: ""
                    val logo = doc.getString("business_logo_url")
                    val cover = doc.getString("business_cover_url")
                    currentLat = doc.getDouble("latitude") ?: 0.0
                    currentLng = doc.getDouble("longitude") ?: 0.0
                    currentAddress = addr

                    binding.tvLoanStoreName.text = name
                    binding.tvLoanStoreDesc.text = desc
                    binding.tvLoanRequirements.text = reqs
                    binding.tvLoanStoreAddress.text = "📍 $addr"

                    val ownerCollection = if (isOwner) "users" else "user_directory"
                    val ownerDoc = runCatching {
                        db.collection(ownerCollection).document(storeId).get().await()
                    }.getOrNull()
                    val storeIdentity = com.gomezmart.app.util.UserPlanVisualHelper.resolveStoreIdentityState(
                        storeDoc = doc,
                        ownerDoc = ownerDoc
                    )
                    val isVerified = storeIdentity.isOfficiallyVerified
                    binding.ivVerifiedBadgeLoanStore.visibility = if (isVerified) View.VISIBLE else View.GONE
                    binding.ivLoanLogoVerifiedSeal.visibility = if (isVerified) View.VISIBLE else View.GONE
                    binding.pillLoanStoreVerified.visibility = if (isVerified) View.VISIBLE else View.GONE
                    com.gomezmart.app.util.UserPlanVisualHelper.applyStorePlanBadge(
                        binding.tvLoanStorePlanBadge,
                        storeIdentity.planTier,
                        compact = false
                    )
                    val logoFrameId = doc.getString("business_logo_frame").orEmpty()
                    if (storeIdentity.planTier.isPaidOrCourtesy) {
                        com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                            avatarCard = binding.cardLoanStoreLogo,
                            planTier = storeIdentity.planTier,
                            size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
                            outerGoldRingView = binding.viewLoanLogoOuterRing,
                            customFrameId = logoFrameId
                        )
                    } else {
                        com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(binding.viewLoanLogoOuterRing)
                        binding.viewLoanLogoOuterRing.visibility = View.GONE
                        binding.cardLoanStoreLogo.strokeColor = Color.WHITE
                        binding.cardLoanStoreLogo.strokeWidth = (2.5f * resources.displayMetrics.density).toInt()
                    }

                    if (!logo.isNullOrEmpty()) {
                        Glide.with(this@LoanStoreProfileActivity)
                            .load(logo)
                            .placeholder(R.drawable.logo_sistema_prestamos)
                            .diskCacheStrategy(DiskCacheStrategy.ALL)
                            .circleCrop()
                            .into(binding.ivLoanStoreLogo)
                    } else {
                        binding.ivLoanStoreLogo.setImageResource(R.drawable.logo_sistema_prestamos)
                    }

                    if (!cover.isNullOrEmpty()) {
                        Glide.with(this@LoanStoreProfileActivity)
                            .load(cover)
                            .diskCacheStrategy(DiskCacheStrategy.ALL)
                            .centerCrop()
                            .into(binding.ivLoanStoreCover)
                    }

                    // Renderizar secciones personalizadas y métodos de pago en layoutLoanServices
                    binding.layoutLoanServices.removeAllViews()
                    val rawSections = doc.get("extraSections") as? List<Map<String, Any>>
                    rawSections?.forEach { sec ->
                        val title = sec["title"]?.toString()?.trim().orEmpty()
                        val content = sec["description"]?.toString()?.trim().orEmpty()
                        if (title.isNotEmpty() || content.isNotEmpty()) {
                            val itemLayout = LinearLayout(this@LoanStoreProfileActivity).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(0, 12, 0, 12)
                            }
                            if (title.isNotEmpty()) {
                                itemLayout.addView(TextView(this@LoanStoreProfileActivity).apply {
                                    text = "• $title"
                                    textSize = 14f
                                    setTypeface(null, Typeface.BOLD)
                                    setTextColor(Color.parseColor("#0F172A"))
                                })
                            }
                            if (content.isNotEmpty()) {
                                itemLayout.addView(TextView(this@LoanStoreProfileActivity).apply {
                                    text = content
                                    textSize = 13f
                                    setTextColor(Color.parseColor("#475569"))
                                    setPadding(16, 4, 0, 0)
                                })
                            }
                            binding.layoutLoanServices.addView(itemLayout)
                        }
                    }

                    val rawMethods = doc.get("paymentMethods") as? List<Map<String, Any>>
                    if (!rawMethods.isNullOrEmpty()) {
                        val methodsNames = rawMethods.mapNotNull { it["type"]?.toString() }.distinct()
                        if (methodsNames.isNotEmpty()) {
                            binding.layoutLoanServices.addView(TextView(this@LoanStoreProfileActivity).apply {
                                text = tr(R.string.c_medios_de_desembolso_pago, methodsNames.joinToString(", "))
                                textSize = 13f
                                setTypeface(null, Typeface.BOLD)
                                setTextColor(Color.parseColor("#059669"))
                                setPadding(0, 16, 0, 4)
                            })
                        }
                    }

                    binding.btnLoanContactWhatsApp.setOnClickListener {
                        if (phone.isNotEmpty()) {
                            val cleanPhone = com.gomezmart.app.util.CurrencyManager.formatWhatsAppNumber(phone, this@LoanStoreProfileActivity)
                            val url = "https://api.whatsapp.com/send?phone=$cleanPhone&text=${Uri.encode("Hola, vi tu negocio de préstamos ($name) en GoMezMart y deseo más información.")}"
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } else {
                            Toast.makeText(this@LoanStoreProfileActivity, tr(R.string.c_contacto_no_disponible), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this@LoanStoreProfileActivity, tr(R.string.c_error_al_cargar_perfil), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openChatWithStoreOwner(sId: String, sName: String) {
        if (requireLoginForGuest(tr(R.string.c_chatear_con_la_financiera))) return
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Toast.makeText(this, tr(R.string.c_inicia_sesion_para_chatear_con_la), Toast.LENGTH_SHORT).show()
            return
        }
        val myUid = user.uid
        if (sId.isEmpty() || sId == myUid) {
            Toast.makeText(this, tr(R.string.c_esta_es_tu_propia_financiera), Toast.LENGTH_SHORT).show()
            return
        }

        val chatId = if (myUid < sId) "${myUid}_${sId}" else "${sId}_${myUid}"
        // Chat como cliente de este negocio: va a la bandeja del negocio, no al chat personal del dueño.
        com.gomezmart.app.businesschat.BusinessChatContext.mark(this, sId)
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_ID", sId)
            putExtra("OTHER_USER_NAME", sName)
            putExtra("OTHER_USER_TITLE", "Dueño de $sName")
            putExtra("IS_DIRECT", true)
        }
        startActivityWithFade(intent)
    }
}
