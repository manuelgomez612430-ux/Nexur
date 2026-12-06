package com.gomezmart.app.team

import android.graphics.Color
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.databinding.BottomSheetTeamJoinBinding
import com.gomezmart.app.databinding.BottomSheetTeamJoinedSuccessBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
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

    private fun formatCodeDisplay(raw: String): String {
        val clean = raw.uppercase().filter { it.isLetterOrDigit() }.take(8)
        return if (clean.length > 4) "${clean.substring(0, 4)}-${clean.substring(4)}" else clean
    }

    private fun createStyledBottomSheet(
        activity: AppCompatActivity,
        contentView: View,
        bottomInsetTarget: View = contentView
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(contentView)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            if (sheet != null) {
                val behavior = BottomSheetBehavior.from(sheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        val baseBottom = bottomInsetTarget.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(bottomInsetTarget) { v, insets ->
            val bottomInset = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + bottomInset)
            insets
        }
        return dialog
    }

    /** @param onJoined se llama tras unirse (p. ej. para recargar la lista de negocios). */
    fun start(activity: AppCompatActivity, onJoined: (TeamRepository.JoinedTeam) -> Unit) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null || user.isAnonymous) {
            Toast.makeText(activity, "Crea tu cuenta para unirte a un equipo.", Toast.LENGTH_LONG).show()
            return
        }

        val sheetBinding = BottomSheetTeamJoinBinding.inflate(activity.layoutInflater)
        val dialog = createStyledBottomSheet(activity, sheetBinding.root, sheetBinding.contentTeamJoin)
        // Un toque fuera no debe borrar el código ya escrito.
        dialog.setCanceledOnTouchOutside(false)

        sheetBinding.etJoinCode.filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(9))
        var formatting = false
        sheetBinding.etJoinCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (formatting) return
                val current = s?.toString().orEmpty()
                val formatted = formatCodeDisplay(current)
                if (formatted != current) {
                    formatting = true
                    sheetBinding.etJoinCode.setText(formatted)
                    sheetBinding.etJoinCode.setSelection(formatted.length)
                    formatting = false
                }
                if (sheetBinding.tilJoinCode.error != null) {
                    sheetBinding.tilJoinCode.error = null
                }
            }
        })

        fun submit(code: String) {
            val clean = code.uppercase().filter { it.isLetterOrDigit() }
            if (clean.length != 8) {
                sheetBinding.tilJoinCode.error = "El código tiene 8 letras y números."
                return
            }
            sheetBinding.tilJoinCode.error = null
            sheetBinding.btnSubmitJoinCode.isEnabled = false
            sheetBinding.btnScanJoinQr.isEnabled = false
            sheetBinding.btnSubmitJoinCode.text = "Validando código..."

            activity.lifecycleScope.launch {
                val out = TeamRepository.acceptInvite(clean)
                sheetBinding.btnSubmitJoinCode.isEnabled = true
                sheetBinding.btnScanJoinQr.isEnabled = true
                sheetBinding.btnSubmitJoinCode.text = "Unirme al equipo"

                val joined = out.value
                if (joined == null) {
                    sheetBinding.tilJoinCode.error = out.message.ifBlank { "No se pudo unir. Inténtalo de nuevo." }
                    return@launch
                }
                // Token nuevo: trae el claim `stores` para subir fotos al negocio (Supabase).
                runCatching { FirebaseAuth.getInstance().currentUser?.getIdToken(true)?.await() }
                dialog.dismiss()
                showJoinedSuccessSheet(activity, joined, onJoined)
            }
        }

        sheetBinding.btnCloseTeamJoin.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnSubmitJoinCode.setOnClickListener {
            submit(sheetBinding.etJoinCode.text?.toString().orEmpty())
        }
        sheetBinding.etJoinCode.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit(sheetBinding.etJoinCode.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }

        sheetBinding.btnScanJoinQr.setOnClickListener {
            val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { barcode ->
                    val code = codeFromQr(barcode.rawValue.orEmpty())
                    if (code == null) {
                        sheetBinding.tilJoinCode.error = "Ese QR no es una invitación de equipo."
                    } else {
                        sheetBinding.etJoinCode.setText(formatCodeDisplay(code))
                        submit(code)
                    }
                }
                .addOnFailureListener {
                    Toast.makeText(activity, "No se pudo abrir el escáner. Escribe el código.", Toast.LENGTH_SHORT).show()
                }
        }

        dialog.show()
    }

    private fun showJoinedSuccessSheet(
        activity: AppCompatActivity,
        joined: TeamRepository.JoinedTeam,
        onJoined: (TeamRepository.JoinedTeam) -> Unit
    ) {
        val successBinding = BottomSheetTeamJoinedSuccessBinding.inflate(activity.layoutInflater)
        successBinding.tvJoinedBusinessName.text = joined.businessName.ifBlank { "Negocio" }
        successBinding.tvJoinedSystemBadge.text = TeamPermissions.businessLabel(joined.businessType)

        var delivered = false
        fun deliverOnce() {
            if (delivered) return
            delivered = true
            onJoined(joined)
        }

        val successDialog = createStyledBottomSheet(activity, successBinding.root, successBinding.contentTeamJoined)
        successBinding.btnJoinedDone.setOnClickListener {
            successDialog.dismiss()
            deliverOnce()
        }
        successDialog.setOnDismissListener { deliverOnce() }
        successDialog.show()
    }
}
