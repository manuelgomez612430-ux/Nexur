package com.gomezmart.app.accountswitch

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.LoginActivity
import com.gomezmart.app.R
import com.gomezmart.app.util.GlideHelper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.launch
import com.gomezmart.app.util.tr

/**
 * Hoja "Cambiar de cuenta". Desde la app (perfil / menú) muestra las cuentas guardadas en este
 * teléfono, permite cambiar con un toque, agregar otra cuenta o quitar una. Desde la pantalla de
 * inicio ([fromLoginScreen]) solo permite entrar a una cuenta guardada.
 */
class AccountSwitcherSheet private constructor(
    private val activity: AppCompatActivity,
    private val fromLoginScreen: Boolean
) {

    companion object {
        fun show(activity: AppCompatActivity, fromLoginScreen: Boolean = false) {
            if (activity.isFinishing || activity.isDestroyed) return
            if (!fromLoginScreen && !AccountSwitcher.isAvailable(activity)) {
                Toast.makeText(activity, tr(R.string.c_inicia_sesion_con_una_cuenta_para), Toast.LENGTH_LONG).show()
                return
            }
            AccountSwitcherSheet(activity, fromLoginScreen).open()
        }

        /** Abre LoginActivity para que termine de cargar la cuenta a la que se cambió. */
        fun continueInLogin(activity: AppCompatActivity) {
            activity.startActivity(Intent(activity, LoginActivity::class.java).apply {
                putExtra(LoginActivity.EXTRA_CONTINUE_ACCOUNT_SWITCH, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            activity.finish()
        }

        private fun openLogin(activity: AppCompatActivity, prefillEmail: String? = null) {
            activity.startActivity(Intent(activity, LoginActivity::class.java).apply {
                if (!prefillEmail.isNullOrBlank()) putExtra(LoginActivity.EXTRA_PREFILL_EMAIL, prefillEmail)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            activity.finish()
        }
    }

    private val dialog = BottomSheetDialog(activity)
    private val root: View = LayoutInflater.from(activity).inflate(R.layout.sheet_account_switcher, null)
    private val rows: LinearLayout = root.findViewById(R.id.layoutAccountRows)
    private val rowAdd: View = root.findViewById(R.id.rowAddAccount)
    private val progress: View = root.findViewById(R.id.layoutSwitchProgress)
    private val progressText: TextView = root.findViewById(R.id.tvSwitchProgress)
    private val subtitle: TextView = root.findViewById(R.id.tvAccountSwitcherSubtitle)
    private var busy = false

    private fun open() {
        dialog.setContentView(root)
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let {
                BottomSheetBehavior.from(it).apply {
                    state = BottomSheetBehavior.STATE_EXPANDED
                    skipCollapsed = true
                }
            }
        }
        if (fromLoginScreen) {
            root.findViewById<TextView>(R.id.tvAccountSwitcherTitle).text = tr(R.string.c_cuentas_guardadas)
            subtitle.text = tr(R.string.c_toca_una_cuenta_para_entrar_sin)
            rowAdd.visibility = View.GONE
        } else {
            rowAdd.setOnClickListener { if (!busy) confirmAddAccount() }
        }
        renderRows()
        dialog.show()

        if (!fromLoginScreen) {
            // La cuenta actual se guarda al abrir, para poder volver a ella después.
            val needsSaving = AccountSwitcher.accounts(activity).none {
                it.uid == AccountSwitcher.currentRealUser()?.uid && it.hasKey
            }
            if (needsSaving) setBusy(true, tr(R.string.c_guardando_tu_cuenta_en_este_telefono))
            activity.lifecycleScope.launch {
                val result = AccountSwitcher.ensureCurrentSaved(activity)
                if (needsSaving) setBusy(false)
                result.onFailure {
                    if (needsSaving) {
                        Toast.makeText(activity, AccountSwitcher.friendlyMessage(it), Toast.LENGTH_LONG).show()
                    }
                }
                renderRows()
            }
        }
    }

    private fun setBusy(value: Boolean, message: String? = null) {
        busy = value
        progress.visibility = if (value) View.VISIBLE else View.GONE
        if (message != null) progressText.text = message
        dialog.setCancelable(!value)
        rows.alpha = if (value) 0.5f else 1f
        rowAdd.alpha = if (value) 0.5f else 1f
    }

    private fun renderRows() {
        if (activity.isFinishing || activity.isDestroyed) return
        rows.removeAllViews()
        val activeUid = if (fromLoginScreen) null else AccountSwitcher.currentRealUser()?.uid
        val accounts = AccountSwitcher.orderedAccounts(activity)
            .filter { !fromLoginScreen || it.hasKey }
        val inflater = LayoutInflater.from(activity)
        accounts.forEach { account ->
            val row = inflater.inflate(R.layout.item_saved_account, rows, false)
            val isActive = account.uid == activeUid
            row.findViewById<TextView>(R.id.tvSavedAccountName).text = account.displayName
            row.findViewById<TextView>(R.id.tvSavedAccountEmail).apply {
                text = account.email
                visibility = if (account.email.isBlank() || account.email == account.displayName) View.GONE else View.VISIBLE
            }
            row.findViewById<TextView>(R.id.tvSavedAccountInitial).text =
                account.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            GlideHelper.loadUserAvatar(
                activity,
                account.photoUrl,
                row.findViewById<ImageView>(R.id.ivSavedAccountAvatar),
                row.findViewById(R.id.tvSavedAccountInitial)
            )
            row.findViewById<View>(R.id.tvSavedAccountBadge).visibility = if (isActive) View.VISIBLE else View.GONE
            val more = row.findViewById<View>(R.id.btnSavedAccountMore)
            // La cuenta activa se quita con "Cerrar sesión", no desde aquí.
            more.visibility = if (isActive) View.GONE else View.VISIBLE
            more.setOnClickListener { anchor -> if (!busy) showRowMenu(anchor, account) }
            row.setOnClickListener {
                if (busy) return@setOnClickListener
                if (isActive) {
                    Toast.makeText(activity, tr(R.string.c_ya_estas_en_esta_cuenta), Toast.LENGTH_SHORT).show()
                } else {
                    switchTo(account)
                }
            }
            rows.addView(row)
        }
        if (!fromLoginScreen) {
            val full = !AccountSwitcher.canAddMore(activity) && accounts.any { it.uid == activeUid }
            rowAdd.isEnabled = !full
            root.findViewById<TextView>(R.id.tvAddAccountLabel).text =
                if (full) tr(R.string.c_maximo_cuentas_en_este_telefono, SavedAccountList.MAX_ACCOUNTS) else "Agregar otra cuenta"
        }
    }

    private fun showRowMenu(anchor: View, account: SavedAccount) {
        PopupMenu(activity, anchor).apply {
            menu.add(tr(R.string.c_quitar_de_este_telefono))
            setOnMenuItemClickListener {
                confirmRemove(account)
                true
            }
        }.show()
    }

    private fun confirmRemove(account: SavedAccount) {
        AlertDialog.Builder(activity)
            .setTitle(tr(R.string.c_quitar, account.displayName))
            .setMessage(tr(R.string.c_la_cuenta_no_se_borra_solo))
            .setPositiveButton(tr(R.string.c_quitar_2)) { _, _ ->
                setBusy(true, tr(R.string.c_quitando_la_cuenta))
                activity.lifecycleScope.launch {
                    AccountSwitcher.removeFromPhone(activity, account.uid)
                    setBusy(false)
                    renderRows()
                    if (fromLoginScreen && !AccountSwitcher.hasSwitchableAccounts(activity)) dialog.dismiss()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun confirmAddAccount() {
        if (!rowAdd.isEnabled) {
            Toast.makeText(activity, tr(R.string.c_quita_una_cuenta_para_poder_agregar), Toast.LENGTH_LONG).show()
            return
        }
        val current = AccountSwitcher.orderedAccounts(activity)
            .firstOrNull { it.uid == AccountSwitcher.currentRealUser()?.uid }?.displayName ?: "tu cuenta actual"
        AlertDialog.Builder(activity)
            .setTitle(tr(R.string.c_agregar_otra_cuenta))
            .setMessage(tr(R.string.c_vas_a_iniciar_sesion_con_otra, current))
            .setPositiveButton(tr(R.string.c_continuar)) { _, _ -> addAccount() }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun addAccount() {
        setBusy(true, "Preparando…")
        activity.lifecycleScope.launch {
            val result = AccountSwitcher.prepareAddAccount(activity)
            result.onSuccess {
                dialog.dismiss()
                openLogin(activity)
            }.onFailure {
                setBusy(false)
                showMessage(tr(R.string.c_no_se_pudo_agregar_otra_cuenta), AccountSwitcher.friendlyMessage(it))
            }
        }
    }

    private fun switchTo(account: SavedAccount, allowUnsyncedLoss: Boolean = false) {
        setBusy(true, "Cambiando a ${account.displayName}…")
        activity.lifecycleScope.launch {
            when (val result = AccountSwitcher.switchTo(activity, account, allowUnsyncedLoss)) {
                is AccountSwitcher.SwitchResult.Switched -> {
                    dialog.dismiss()
                    continueInLogin(activity)
                }
                is AccountSwitcher.SwitchResult.AlreadyActive -> {
                    setBusy(false)
                    dialog.dismiss()
                }
                is AccountSwitcher.SwitchResult.PendingLocalChanges -> {
                    setBusy(false)
                    AlertDialog.Builder(activity)
                        .setTitle(tr(R.string.c_cambios_sin_subir))
                        .setMessage(AccountSwitcher.PENDING_SYNC_MESSAGE + tr(R.string.c_si_cambias_igual_esos_cambios_se))
                        .setPositiveButton(tr(R.string.c_reintentar)) { _, _ -> switchTo(account) }
                        .setNeutralButton(tr(R.string.c_cambiar_igual)) { _, _ -> switchTo(account, allowUnsyncedLoss = true) }
                        .setNegativeButton(tr(R.string.c_cancelar), null)
                        .show()
                }
                is AccountSwitcher.SwitchResult.NeedsLogin -> {
                    setBusy(false)
                    renderRows()
                    AlertDialog.Builder(activity)
                        .setTitle(tr(R.string.c_inicia_sesion_otra_vez))
                        .setMessage(tr(R.string.c_cuenta, result.message, result.account.email.ifBlank { result.account.displayName }))
                        .setPositiveButton(tr(R.string.c_iniciar_sesion)) { _, _ -> loginAgain(result.account) }
                        .setNegativeButton(tr(R.string.c_ahora_no), null)
                        .show()
                }
                is AccountSwitcher.SwitchResult.Failed -> {
                    setBusy(false)
                    showMessage(tr(R.string.c_no_se_pudo_cambiar_de_cuenta), result.message)
                }
                is AccountSwitcher.SwitchResult.SignedOut -> {
                    dialog.dismiss()
                    Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                    openLogin(activity, account.email)
                }
            }
        }
    }

    /** La llave ya no sirve: guardar la cuenta actual, salir de ella y abrir el inicio con el correo. */
    private fun loginAgain(account: SavedAccount) {
        if (fromLoginScreen) {
            dialog.dismiss()
            (activity as? LoginActivity)?.prefillEmail(account.email)
            return
        }
        setBusy(true, "Preparando…")
        activity.lifecycleScope.launch {
            AccountSwitcher.prepareAddAccount(activity)
                .onSuccess {
                    dialog.dismiss()
                    openLogin(activity, account.email)
                }
                .onFailure {
                    setBusy(false)
                    showMessage(tr(R.string.c_no_se_pudo_continuar), AccountSwitcher.friendlyMessage(it))
                }
        }
    }

    private fun showMessage(title: String, message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }
}
