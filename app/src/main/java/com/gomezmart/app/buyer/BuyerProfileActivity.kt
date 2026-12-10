package com.gomezmart.app.buyer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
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
import java.util.concurrent.TimeUnit

/**
 * Perfil de comprador, una sola vez antes del primer pedido:
 * 1) nombre y apellido reales (+ DNI opcional verificado con RENIEC en el servidor),
 * 2) celular verificado por SMS (Firebase Phone Auth ENLAZADO a la cuenta actual, sin crear otra),
 * 3) dirección (saltable si retira en tienda).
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

    private val mapLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        mapLat = data.getDoubleExtra("LAT", 0.0)
        mapLng = data.getDoubleExtra("LNG", 0.0)
        val addr = data.getStringExtra("ADDRESS").orEmpty()
        if (binding.etBuyerStreet.text.isNullOrBlank() && addr.isNotBlank()) {
            binding.etBuyerStreet.setText(addr.take(200))
        }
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

        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.get()
            setBusy(false)
            if (!r.ok) {
                Toast.makeText(this@BuyerProfileActivity, r.message.ifBlank { "No se pudo cargar tu perfil." }, Toast.LENGTH_LONG).show()
            }
            profile = r.value ?: BuyerProfile()
            fillFromProfile()
            val requested = intent.getIntExtra(EXTRA_START_STEP, 0)
            showStep(
                when {
                    requested in 1..3 -> requested
                    profile.firstName.isBlank() -> 1
                    !profile.phoneVerified -> 2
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
        if (profile.identityVerified) {
            binding.tvBuyerDniHint.text = "✔ Identidad verificada con RENIEC. Si cambias tu nombre, tendrás que verificar de nuevo."
            binding.tilBuyerDni.visibility = View.GONE
        }
        profile.address?.let { a ->
            if (binding.etBuyerStreet.text.isNullOrBlank()) binding.etBuyerStreet.setText(a.street)
            if (binding.etBuyerDistrict.text.isNullOrBlank()) binding.etBuyerDistrict.setText(a.district)
            if (binding.etBuyerReference.text.isNullOrBlank()) binding.etBuyerReference.setText(a.reference)
            if (mapLat == 0.0 && mapLng == 0.0) {
                mapLat = a.lat
                mapLng = a.lng
            }
        }
        if (profile.phoneVerified) {
            binding.tvBuyerPhoneStatus.visibility = View.VISIBLE
            binding.tvBuyerPhoneStatus.text = "✔ Celular verificado: ${profile.phoneMasked}. Escribe otro número solo si quieres cambiarlo."
        }
        renderMapPoint()
    }

    private fun renderMapPoint() {
        binding.tvBuyerMapPoint.text = if (mapLat != 0.0 || mapLng != 0.0) {
            "✔ Punto marcado en el mapa"
        } else {
            "Aún sin punto en el mapa (opcional, ayuda al repartidor)"
        }
    }

    private fun showStep(n: Int) {
        step = n
        binding.stepBuyerName.visibility = if (n == 1) View.VISIBLE else View.GONE
        binding.stepBuyerPhone.visibility = if (n == 2) View.VISIBLE else View.GONE
        binding.stepBuyerAddress.visibility = if (n == 3) View.VISIBLE else View.GONE
        binding.tvBuyerStep.text = "Paso $n de 3"
        binding.progressBuyerSteps.setProgressCompat(n, true)
        binding.btnBuyerSkipAddress.visibility = if (n == 3 && !singleStep) View.VISIBLE else View.GONE
        refreshPrimaryLabel()
    }

    private fun refreshPrimaryLabel() {
        binding.btnBuyerContinue.text = when {
            busy -> "Un momento…"
            step == 2 && verificationId != null -> "Verificar código"
            step == 2 && profile.phoneVerified && binding.etBuyerPhone.text.isNullOrBlank() -> "Continuar"
            step == 2 -> "Enviar código por SMS"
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
        val dni = binding.etBuyerDni.text?.toString()?.trim().orEmpty()
        binding.tilBuyerFirstName.error = if (first.length < 2) "Escribe tu nombre" else null
        binding.tilBuyerLastName.error = if (last.length < 2) "Escribe tus apellidos" else null
        binding.tilBuyerDni.error = if (dni.isNotEmpty() && dni.length != 8) "El DNI tiene 8 dígitos" else null
        if (first.length < 2 || last.length < 2 || (dni.isNotEmpty() && dni.length != 8)) return

        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.saveName(first, last)
            if (!r.ok) {
                setBusy(false)
                Toast.makeText(this@BuyerProfileActivity, r.message.ifBlank { "No se pudo guardar tu nombre." }, Toast.LENGTH_LONG).show()
                return@launch
            }
            profile = r.value ?: profile
            if (dni.isNotEmpty() && !profile.identityVerified) {
                val v = BuyerProfileApi.verifyDni(dni)
                val msg = when {
                    !v.ok -> v.message.ifBlank { "No pudimos verificar tu DNI ahora. Puedes seguir sin él." }
                    v.value?.first == true -> "✔ Identidad verificada con RENIEC"
                    v.value?.second == "NAME_MISMATCH" -> "Tu nombre no coincide con el de ese DNI en RENIEC. Revisa cómo lo escribiste (puedes seguir sin la insignia)."
                    else -> "No encontramos ese DNI en RENIEC. Puedes seguir sin la insignia."
                }
                if (v.value?.first == true) profile = profile.copy(identityVerified = true)
                Toast.makeText(this@BuyerProfileActivity, msg, Toast.LENGTH_LONG).show()
            }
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
                binding.tilBuyerSmsCode.error = "Escribe los 6 dígitos del SMS"
                return
            }
            binding.tilBuyerSmsCode.error = null
            linkCredential(PhoneAuthProvider.getCredential(verificationId!!, code))
            return
        }
        if (typed.isBlank() && profile.phoneVerified) {
            if (singleStep) finishReady() else showStep(3)
            return
        }
        sendSms(resend = false)
    }

    private fun sendSms(resend: Boolean) {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val phone = BuyerProfileApi.normalizePhoneInput(binding.etBuyerPhone.text?.toString().orEmpty())
        if (phone.isEmpty()) {
            binding.tilBuyerPhone.error = "Escribe un celular válido (ej. 987 654 321)"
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
        showPhoneStatus("Enviando código a $phone…")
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
                            is FirebaseAuthInvalidCredentialsException -> "Ese número no es válido. Revísalo."
                            is FirebaseTooManyRequestsException -> "Demasiados intentos desde este teléfono. Prueba más tarde."
                            else -> "No se pudo enviar el SMS: ${e.localizedMessage ?: "intenta de nuevo"}"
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
                    showPhoneStatus("Te enviamos un SMS a $phone. Escribe el código.")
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
                showPhoneStatus("Ese celular ya está en otra cuenta de GoMezMart. Usa otro número o entra con esa cuenta.")
            } catch (e: FirebaseAuthInvalidCredentialsException) {
                setBusy(false)
                binding.tilBuyerSmsCode.error = "Código incorrecto o vencido"
            } catch (e: Exception) {
                setBusy(false)
                showPhoneStatus("No se pudo verificar: ${e.localizedMessage ?: "intenta de nuevo"}")
            }
        }
    }

    private fun confirmOnServer() {
        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.confirmPhone()
            setBusy(false)
            if (!r.ok) {
                showPhoneStatus(r.message.ifBlank { "No se pudo confirmar tu celular." })
                return@launch
            }
            profile = r.value ?: profile
            verificationId = null
            binding.etBuyerPhone.setText("")
            binding.etBuyerSmsCode.setText("")
            binding.tilBuyerSmsCode.visibility = View.GONE
            binding.btnBuyerResendSms.visibility = View.GONE
            fillFromProfile()
            Toast.makeText(this@BuyerProfileActivity, "✔ Celular verificado", Toast.LENGTH_SHORT).show()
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
        binding.tilBuyerStreet.error = if (street.length < 4) "Escribe la calle y el número" else null
        binding.tilBuyerDistrict.error = if (district.length < 2) "Escribe tu distrito" else null
        if (street.length < 4 || district.length < 2) return
        setBusy(true)
        lifecycleScope.launch {
            val r = BuyerProfileApi.saveAddress(BuyerAddress(street, district, reference, mapLat, mapLng))
            setBusy(false)
            if (!r.ok) {
                Toast.makeText(this@BuyerProfileActivity, r.message.ifBlank { "No se pudo guardar la dirección." }, Toast.LENGTH_LONG).show()
                return@launch
            }
            profile = r.value ?: profile
            finishReady()
        }
    }

    private fun finishReady() {
        if (!profile.ready && !singleStep) {
            AlertDialog.Builder(this)
                .setMessage("Para hacer pedidos falta tu nombre y tu celular verificado.")
                .setPositiveButton("Completar") { _, _ -> showStep(if (profile.firstName.isBlank()) 1 else 2) }
                .setNegativeButton("Salir") { _, _ -> finish() }
                .show()
            return
        }
        setResult(Activity.RESULT_OK)
        finish()
    }
}
