package com.gomezmart.app.buyer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.BusinessMapSelectorActivity
import com.gomezmart.app.databinding.ActivityBuyerProfileBinding
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Locale
import java.util.concurrent.TimeUnit
import com.gomezmart.app.util.tr

/**
 * Perfil de comprador, una sola vez antes del primer pedido:
 * 1) nombre y apellido reales (distintos del apodo, que sigue siendo lo público),
 * 2) contacto verificado: el correo de la cuenta basta; el celular por SMS es opcional
 *    (Firebase Phone Auth ENLAZADO a la cuenta actual, sin crear otra) y da una insignia,
 * 3) dirección con ciudad y país (saltable si retira en tienda).
 * Devuelve RESULT_OK cuando el perfil queda listo para pedir.
 */
class BuyerProfileActivity : BaseActivity() {

    companion object {
        const val EXTRA_START_STEP = "START_STEP" // 1, 2 o 3 (editar un paso concreto)
        const val EXTRA_SINGLE_STEP = "SINGLE_STEP" // true: guarda ese paso y vuelve
        private const val PREFS = "BuyerProfilePrefs"
        private const val KEY_PRIVACY_HIDDEN = "privacy_hidden"

        fun intent(context: Context, startStep: Int = 0, singleStep: Boolean = false): Intent =
            Intent(context, BuyerProfileActivity::class.java)
                .putExtra(EXTRA_START_STEP, startStep)
                .putExtra(EXTRA_SINGLE_STEP, singleStep)
    }

    private lateinit var binding: ActivityBuyerProfileBinding
    private var profile = BuyerProfile()
    private var step = 1
    private var singleStep = false
    private var busy = false

    private var verificationId: String? = null
    private var resendToken: PhoneAuthProvider.ForceResendingToken? = null
    private var pendingPhone = ""
    private var mapLat = 0.0
    private var mapLng = 0.0

    /** Países (código ISO → nombre en español), ordenados por nombre. */
    private val countries: List<Pair<String, String>> by lazy {
        val es = Locale("es")
        Locale.getISOCountries().map { it to Locale("", it).getDisplayCountry(es) }
            .filter { it.second.isNotBlank() }
            .sortedBy { java.text.Normalizer.normalize(it.second, java.text.Normalizer.Form.NFD) }
    }
    private var countryCode = ""

    private val mapLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        mapLat = data.getDoubleExtra("LAT", 0.0)
        mapLng = data.getDoubleExtra("LNG", 0.0)
        val addr = data.getStringExtra("ADDRESS").orEmpty()
        if (binding.etBuyerStreet.text.isNullOrBlank() && addr.isNotBlank()) {
            binding.etBuyerStreet.setText(addr.take(200))
        }
        val city = data.getStringExtra("CITY").orEmpty()
        if (binding.etBuyerCity.text.isNullOrBlank() && city.isNotBlank()) binding.etBuyerCity.setText(city.take(80))
        val cc = data.getStringExtra("COUNTRY_CODE").orEmpty().uppercase()
        if (cc.length == 2) setCountry(cc)
        renderMapPoint()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBuyerProfileBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.toolbarBuyerProfile, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.layoutBuyerProfileBottom, applyTop = false, applyBottom = true)

        singleStep = intent.getBooleanExtra(EXTRA_SINGLE_STEP, false)
        binding.toolbarBuyerProfile.setNavigationOnClickListener { onBackPressedCompat() }
        setupPrivacyPanel()
        binding.btnBuyerContinue.setOnClickListener { onContinue() }
        binding.btnBuyerResendSms.setOnClickListener { sendSms(resend = true) }
        binding.btnBuyerPickOnMap.setOnClickListener {
            mapLauncher.launch(Intent(this, BusinessMapSelectorActivity::class.java))
        }
        binding.btnBuyerSkipAddress.setOnClickListener { finishReady() }
        binding.btnBuyerSendEmail.setOnClickListener { sendEmailLink() }
        binding.btnBuyerEmailDone.setOnClickListener { refreshEmailVerified() }
        binding.etBuyerCountry.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, countries.map { it.second }))
        binding.etBuyerCountry.setOnItemClickListener { _, _, pos, _ ->
            val name = binding.etBuyerCountry.adapter.getItem(pos) as String
            countryCode = countries.firstOrNull { it.second == name }?.first.orEmpty()
            binding.tilBuyerCountry.error = null
        }

        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.get()
            setBusy(false)
            if (!r.ok) {
                Toast.makeText(this@BuyerProfileActivity, r.message.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_cargar_tu_perfil) }, Toast.LENGTH_LONG).show()
            }
            profile = r.value ?: BuyerProfile()
            fillFromProfile()
            val requested = intent.getIntExtra(EXTRA_START_STEP, 0)
            showStep(
                when {
                    requested in 1..3 -> requested
                    profile.firstName.isBlank() -> 1
                    !profile.hasVerifiedContact -> 2
                    else -> 3
                }
            )
        }
    }

    private fun onBackPressedCompat() {
        if (step > 1 && !singleStep && !busy) showStep(step - 1) else finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (step > 1 && !singleStep && !busy) showStep(step - 1) else super.onBackPressed()
    }

    private fun setupPrivacyPanel() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        fun apply(hidden: Boolean) {
            binding.cardBuyerPrivacy.visibility = if (hidden) View.GONE else View.VISIBLE
            binding.tvShowBuyerPrivacy.visibility = if (hidden) View.VISIBLE else View.GONE
        }
        apply(prefs.getBoolean(KEY_PRIVACY_HIDDEN, false))
        binding.btnHideBuyerPrivacy.setOnClickListener {
            prefs.edit().putBoolean(KEY_PRIVACY_HIDDEN, true).apply()
            apply(true)
        }
        binding.tvShowBuyerPrivacy.setOnClickListener {
            prefs.edit().putBoolean(KEY_PRIVACY_HIDDEN, false).apply()
            apply(false)
        }
    }

    private fun fillFromProfile() {
        if (binding.etBuyerFirstName.text.isNullOrBlank()) binding.etBuyerFirstName.setText(profile.firstName)
        if (binding.etBuyerLastName.text.isNullOrBlank()) binding.etBuyerLastName.setText(profile.lastName)
        profile.address?.let { a ->
            if (binding.etBuyerStreet.text.isNullOrBlank()) binding.etBuyerStreet.setText(a.street)
            if (binding.etBuyerDistrict.text.isNullOrBlank()) binding.etBuyerDistrict.setText(a.district)
            if (binding.etBuyerReference.text.isNullOrBlank()) binding.etBuyerReference.setText(a.reference)
            if (binding.etBuyerCity.text.isNullOrBlank()) binding.etBuyerCity.setText(a.city)
            if (countryCode.isEmpty() && a.countryCode.length == 2) setCountry(a.countryCode)
            if (mapLat == 0.0 && mapLng == 0.0) {
                mapLat = a.lat
                mapLng = a.lng
            }
        }
        if (profile.phoneVerified) {
            binding.tvBuyerPhoneStatus.visibility = View.VISIBLE
            binding.tvBuyerPhoneStatus.text = tr(com.gomezmart.app.R.string.c_celular_verificado_escribe_otro_numero_s, profile.phoneMasked)
        }
        if (countryCode.isEmpty()) setCountry(Locale.getDefault().country.uppercase().ifBlank { "PE" })
        renderEmail()
        renderMapPoint()
    }

    private fun setCountry(code: String) {
        val name = countries.firstOrNull { it.first == code }?.second ?: return
        countryCode = code
        binding.etBuyerCountry.setText(name, false)
    }

    // ------------------------------------------------------------------ Correo (paso 2)
    private fun renderEmail() {
        val user = FirebaseAuth.getInstance().currentUser
        val email = user?.email.orEmpty()
        when {
            profile.emailVerified -> {
                binding.tvBuyerEmailStatus.text = tr(com.gomezmart.app.R.string.c_tu_correo_esta_verificado_con_eso, profile.emailMasked)
                binding.layoutBuyerEmailActions.visibility = View.GONE
            }
            email.isBlank() -> {
                binding.tvBuyerEmailStatus.text = tr(com.gomezmart.app.R.string.c_tu_cuenta_no_tiene_correo_verifica)
                binding.layoutBuyerEmailActions.visibility = View.GONE
            }
            else -> {
                binding.tvBuyerEmailStatus.text = tr(com.gomezmart.app.R.string.c_tu_correo_aun_no_esta_verificado, email)
                binding.layoutBuyerEmailActions.visibility = View.VISIBLE
            }
        }
    }

    private fun sendEmailLink() {
        setBusy(true)
        lifecycleScope.launch {
            val ok = BuyerProfileApi.sendEmailVerification()
            setBusy(false)
            Toast.makeText(
                this@BuyerProfileActivity,
                if (ok) tr(com.gomezmart.app.R.string.c_te_enviamos_el_enlace_revisa_tu) else tr(com.gomezmart.app.R.string.c_no_se_pudo_enviar_ahora_intenta),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Tras abrir el enlace: se recarga el usuario y el servidor vuelve a mirar si el correo está verificado. */
    private fun refreshEmailVerified() {
        setBusy(true)
        lifecycleScope.launch {
            runCatching { FirebaseAuth.getInstance().currentUser?.reload()?.await() }
            val r = BuyerProfileApi.get()
            setBusy(false)
            profile = r.value ?: profile
            renderEmail()
            refreshPrimaryLabel()
            if (profile.emailVerified) {
                Toast.makeText(this@BuyerProfileActivity, tr(com.gomezmart.app.R.string.c_correo_verificado), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@BuyerProfileActivity, tr(com.gomezmart.app.R.string.c_aun_no_aparece_verificado_abre_el), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun renderMapPoint() {
        binding.tvBuyerMapPoint.text = if (mapLat != 0.0 || mapLng != 0.0) {
            tr(com.gomezmart.app.R.string.c_punto_marcado_en_el_mapa)
        } else {
            tr(com.gomezmart.app.R.string.c_aun_sin_punto_en_el_mapa)
        }
    }

    private fun showStep(n: Int) {
        step = n
        binding.stepBuyerName.visibility = if (n == 1) View.VISIBLE else View.GONE
        binding.stepBuyerPhone.visibility = if (n == 2) View.VISIBLE else View.GONE
        binding.stepBuyerAddress.visibility = if (n == 3) View.VISIBLE else View.GONE
        binding.tvBuyerStep.text = tr(com.gomezmart.app.R.string.c_paso_de_3, n)
        binding.progressBuyerSteps.setProgressCompat(n, true)
        binding.btnBuyerSkipAddress.visibility = if (n == 3 && !singleStep) View.VISIBLE else View.GONE
        refreshPrimaryLabel()
    }

    private fun refreshPrimaryLabel() {
        binding.btnBuyerContinue.text = when {
            busy -> "Un momento…"
            step == 2 && verificationId != null -> tr(com.gomezmart.app.R.string.c_verificar_codigo)
            step == 2 && binding.etBuyerPhone.text.isNullOrBlank() -> "Continuar"
            step == 2 -> tr(com.gomezmart.app.R.string.c_enviar_codigo_por_sms)
            step == 3 || singleStep -> "Guardar"
            else -> "Continuar"
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        binding.btnBuyerContinue.isEnabled = !value
        refreshPrimaryLabel()
    }

    private fun onContinue() {
        if (busy) return
        when (step) {
            1 -> saveNameStep()
            2 -> phoneStep()
            3 -> saveAddressStep()
        }
    }

    // ------------------------------------------------------------------ Paso 1
    private fun saveNameStep() {
        val first = binding.etBuyerFirstName.text?.toString()?.trim().orEmpty()
        val last = binding.etBuyerLastName.text?.toString()?.trim().orEmpty()
        fun check(value: String, empty: String): String? = when {
            value.length < 2 -> empty
            !BuyerProfileApi.looksLikeRealName(value) -> tr(com.gomezmart.app.R.string.c_escribe_tu_nombre_real_sin_apodos)
            else -> null
        }
        binding.tilBuyerFirstName.error = check(first, tr(com.gomezmart.app.R.string.c_escribe_tu_nombre))
        binding.tilBuyerLastName.error = check(last, tr(com.gomezmart.app.R.string.c_escribe_tus_apellidos))
        if (binding.tilBuyerFirstName.error != null || binding.tilBuyerLastName.error != null) return

        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.saveName(first, last)
            if (!r.ok) {
                setBusy(false)
                Toast.makeText(this@BuyerProfileActivity, r.message.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_guardar_tu_nombre) }, Toast.LENGTH_LONG).show()
                return@launch
            }
            profile = r.value ?: profile
            setBusy(false)
            fillFromProfile()
            if (singleStep) finishReady() else showStep(2)
        }
    }

    // ------------------------------------------------------------------ Paso 2
    private fun phoneStep() {
        val typed = binding.etBuyerPhone.text?.toString().orEmpty()
        if (verificationId != null) {
            val code = binding.etBuyerSmsCode.text?.toString()?.trim().orEmpty()
            if (code.length != 6) {
                binding.tilBuyerSmsCode.error = tr(com.gomezmart.app.R.string.c_escribe_los_6_digitos_del_sms)
                return
            }
            binding.tilBuyerSmsCode.error = null
            linkCredential(PhoneAuthProvider.getCredential(verificationId!!, code))
            return
        }
        if (typed.isBlank()) {
            if (profile.hasVerifiedContact) {
                if (singleStep) finishReady() else showStep(3)
            } else {
                showPhoneStatus(tr(com.gomezmart.app.R.string.c_verifica_tu_correo_arriba_o_tu))
            }
            return
        }
        sendSms(resend = false)
    }

    private fun sendSms(resend: Boolean) {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val phone = BuyerProfileApi.normalizePhoneInput(binding.etBuyerPhone.text?.toString().orEmpty())
        if (phone.isEmpty()) {
            binding.tilBuyerPhone.error = tr(com.gomezmart.app.R.string.c_escribe_un_celular_valido_ej_987)
            return
        }
        binding.tilBuyerPhone.error = null
        if (phone == user.phoneNumber) {
            // Ya está enlazado a esta cuenta: solo falta que el servidor lo confirme.
            confirmOnServer()
            return
        }
        pendingPhone = phone
        setBusy(true)
        showPhoneStatus(tr(com.gomezmart.app.R.string.c_enviando_codigo_a, phone))
        val builder = PhoneAuthOptions.newBuilder(FirebaseAuth.getInstance())
            .setPhoneNumber(phone)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(this)
            .setCallbacks(object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                    // Android leyó el SMS solo: se enlaza directo.
                    linkCredential(credential)
                }

                override fun onVerificationFailed(e: FirebaseException) {
                    setBusy(false)
                    showPhoneStatus(
                        when (e) {
                            is FirebaseAuthInvalidCredentialsException -> tr(com.gomezmart.app.R.string.c_ese_numero_no_es_valido_revisalo)
                            is FirebaseTooManyRequestsException -> tr(com.gomezmart.app.R.string.c_demasiados_intentos_desde_este_telefono)
                            else -> tr(com.gomezmart.app.R.string.c_no_se_pudo_enviar_el_sms, e.localizedMessage ?: "intenta de nuevo")
                        }
                    )
                }

                override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                    verificationId = id
                    resendToken = token
                    setBusy(false)
                    binding.tilBuyerSmsCode.visibility = View.VISIBLE
                    binding.btnBuyerResendSms.visibility = View.VISIBLE
                    binding.etBuyerSmsCode.requestFocus()
                    showPhoneStatus(tr(com.gomezmart.app.R.string.c_te_enviamos_un_sms_a_escribe, phone))
                    refreshPrimaryLabel()
                }
            })
        if (resend) resendToken?.let { builder.setForceResendingToken(it) }
        PhoneAuthProvider.verifyPhoneNumber(builder.build())
    }

    private fun linkCredential(credential: PhoneAuthCredential) {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        setBusy(true)
        lifecycleScope.launch {
            try {
                val hasPhone = user.providerData.any { it.providerId == PhoneAuthProvider.PROVIDER_ID }
                if (hasPhone) user.updatePhoneNumber(credential).await() else user.linkWithCredential(credential).await()
                user.reload().await()
                confirmOnServer()
            } catch (e: FirebaseAuthUserCollisionException) {
                setBusy(false)
                showPhoneStatus(tr(com.gomezmart.app.R.string.c_ese_celular_ya_esta_en_otra))
            } catch (e: FirebaseAuthInvalidCredentialsException) {
                setBusy(false)
                binding.tilBuyerSmsCode.error = tr(com.gomezmart.app.R.string.c_codigo_incorrecto_o_vencido)
            } catch (e: Exception) {
                setBusy(false)
                showPhoneStatus(tr(com.gomezmart.app.R.string.c_no_se_pudo_verificar, e.localizedMessage ?: "intenta de nuevo"))
            }
        }
    }

    private fun confirmOnServer() {
        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.confirmPhone()
            setBusy(false)
            if (!r.ok) {
                showPhoneStatus(r.message.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_confirmar_tu_celular) })
                return@launch
            }
            profile = r.value ?: profile
            verificationId = null
            binding.etBuyerPhone.setText("")
            binding.etBuyerSmsCode.setText("")
            binding.tilBuyerSmsCode.visibility = View.GONE
            binding.btnBuyerResendSms.visibility = View.GONE
            fillFromProfile()
            Toast.makeText(this@BuyerProfileActivity, tr(com.gomezmart.app.R.string.c_celular_verificado), Toast.LENGTH_SHORT).show()
            if (singleStep) finishReady() else showStep(3)
        }
    }

    private fun showPhoneStatus(text: String) {
        binding.tvBuyerPhoneStatus.visibility = View.VISIBLE
        binding.tvBuyerPhoneStatus.text = text
    }

    // ------------------------------------------------------------------ Paso 3
    private fun saveAddressStep() {
        val street = binding.etBuyerStreet.text?.toString()?.trim().orEmpty()
        val district = binding.etBuyerDistrict.text?.toString()?.trim().orEmpty()
        val reference = binding.etBuyerReference.text?.toString()?.trim().orEmpty()
        binding.tilBuyerStreet.error = if (street.length < 4) tr(com.gomezmart.app.R.string.c_escribe_la_calle_y_el_numero) else null
        val city = binding.etBuyerCity.text?.toString()?.trim().orEmpty()
        binding.tilBuyerDistrict.error = if (district.length < 2) tr(com.gomezmart.app.R.string.c_escribe_tu_distrito) else null
        binding.tilBuyerCity.error = if (city.length < 2) tr(com.gomezmart.app.R.string.c_escribe_tu_ciudad) else null
        binding.tilBuyerCountry.error = if (countryCode.length != 2) tr(com.gomezmart.app.R.string.c_elige_tu_pais) else null
        if (street.length < 4 || district.length < 2 || city.length < 2 || countryCode.length != 2) return
        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.saveAddress(BuyerAddress(street, district, city, countryCode, reference, mapLat, mapLng))
            setBusy(false)
            if (!r.ok) {
                Toast.makeText(this@BuyerProfileActivity, r.message.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_guardar_la_direccion) }, Toast.LENGTH_LONG).show()
                return@launch
            }
            profile = r.value ?: profile
            finishReady()
        }
    }

    private fun finishReady() {
        if (!profile.ready && !singleStep) {
            AlertDialog.Builder(this)
                .setMessage(tr(com.gomezmart.app.R.string.c_para_hacer_pedidos_falta_tu_nombre))
                .setPositiveButton(tr(com.gomezmart.app.R.string.c_completar)) { _, _ -> showStep(if (profile.firstName.isBlank()) 1 else 2) }
                .setNegativeButton(tr(com.gomezmart.app.R.string.c_salir)) { _, _ -> finish() }
                .show()
            return
        }
        setResult(Activity.RESULT_OK)
        finish()
    }
}
