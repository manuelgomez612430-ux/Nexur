package com.gomezmart.app.team

import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * "Unirme a un equipo": el colaborador escribe o escanea el código que le dio el dueño.
 * El servidor valida el código (un solo uso, 48 h) y lo agrega con los permisos del rol.
 */
object TeamJoinFlow {

    /** Contenido del QR que muestra el dueño. */
    const val QR_PREFIX = "gomezmart://team?code="

    fun codeFromQr(raw: String): String? {
        val value = raw.trim()
        if (!value.startsWith(QR_PREFIX)) return null
        return value.removePrefix(QR_PREFIX).substringBefore("&").takeIf { it.isNotBlank() }
    }

    /** @param onJoined se llama tras unirse (p. ej. para recargar la lista de negocios). */
    fun start(activity: AppCompatActivity, onJoined: (TeamRepository.JoinedTeam) -> Unit) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null || user.isAnonymous) {
            Toast.makeText(activity, "Crea tu cuenta para unirte a un equipo.", Toast.LENGTH_LONG).show()
            return
        }
        val dp = activity.resources.displayMetrics.density
        val input = TextInputEditText(activity).apply {
            hint = "Ej.: HX7K-29AB"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(12))
            gravity = Gravity.CENTER
            textSize = 22f
            letterSpacing = 0.1f
        }
        val til = TextInputLayout(activity).apply { addView(input) }
        val scan = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Escanear QR"
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * dp).toInt()
            setPadding(pad, (8 * dp).toInt(), pad, 0)
            addView(til)
            addView(scan, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            })
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Unirme a un equipo")
            .setMessage("Escribe el código que te dio el dueño del negocio. Vence a las 48 horas y sirve una sola vez.")
            .setView(box)
            .setPositiveButton("Unirme", null)
            .setNegativeButton("Cancelar", null)
            .create()
        // Un toque fuera no debe borrar el código ya escrito.
        dialog.setCanceledOnTouchOutside(false)

        fun submit(code: String) {
            val clean = code.uppercase().filter { it.isLetterOrDigit() }
            if (clean.length != 8) {
                til.error = "El código tiene 8 letras y números."
                return
            }
            til.error = null
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive?.isEnabled = false
            activity.lifecycleScope.launch {
                val out = TeamRepository.acceptInvite(clean)
                positive?.isEnabled = true
                val joined = out.value
                if (joined == null) {
                    til.error = out.message.ifBlank { "No se pudo unir. Inténtalo de nuevo." }
                    return@launch
                }
                // Token nuevo: trae el claim `stores` para subir fotos al negocio (Supabase).
                runCatching { FirebaseAuth.getInstance().currentUser?.getIdToken(true)?.await() }
                dialog.dismiss()
                AlertDialog.Builder(activity)
                    .setTitle("¡Listo!")
                    .setMessage("Ya eres parte del equipo de ${joined.businessName} (${TeamPermissions.businessLabel(joined.businessType)}). Lo verás en \"Equipos donde colaboras\".")
                    .setPositiveButton("Entendido") { _, _ -> onJoined(joined) }
                    .setOnCancelListener { onJoined(joined) }
                    .show()
            }
        }

        scan.setOnClickListener {
            val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { barcode ->
                    val code = codeFromQr(barcode.rawValue.orEmpty())
                    if (code == null) {
                        til.error = "Ese QR no es una invitación de equipo."
                    } else {
                        input.setText(code)
                        submit(code)
                    }
                }
                .addOnFailureListener {
                    Toast.makeText(activity, "No se pudo abrir el escáner. Escribe el código.", Toast.LENGTH_SHORT).show()
                }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit(input.text?.toString().orEmpty()) }
        }
        dialog.show()
    }
}
