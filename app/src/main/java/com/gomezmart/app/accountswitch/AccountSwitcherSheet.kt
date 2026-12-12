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
                Toast.makeText(activity, "Inicia sesión con una cuenta para usar esta opción.", Toast.LENGTH_LONG).show()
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
            root.findViewById<TextView>(R.id.tvAccountSwitcherTitle).text = "Cuentas guardadas"
            subtitle.text = "Toca una cuenta para entrar sin escribir la contraseña."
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
            if (needsSaving) setBusy(true, "Guardando tu cuenta en este teléfono…")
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
                    Toast.makeText(activity, "Ya estás en esta cuenta.", Toast.LENGTH_SHORT).show()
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
                if (full) "Máximo ${SavedAccountList.MAX_ACCOUNTS} cuentas en este teléfono" else "Agregar otra cuenta"
        }
    }

    private fun showRowMenu(anchor: View, account: SavedAccount) {
        PopupMenu(activity, anchor).apply {
            menu.add("Quitar de este teléfono")
            setOnMenuItemClickListener {
                confirmRemove(account)
                true
            }
        }.show()
    }

    private fun confirmRemove(account: SavedAccount) {
        AlertDialog.Builder(activity)
            .setTitle("¿Quitar ${account.displayName}?")
            .setMessage("La cuenta no se borra: solo deja de aparecer en este teléfono. Para volver a usarla aquí tendrás que iniciar sesión otra vez.")
            .setPositiveButton("Quitar") { _, _ ->
                setBusy(true, "Quitando la cuenta…")
                activity.lifecycleScope.launch {
                    AccountSwitcher.removeFromPhone(activity, account.uid)
                    setBusy(false)
                    renderRows()
                    if (fromLoginScreen && !AccountSwitcher.hasSwitchableAccounts(activity)) dialog.dismiss()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmAddAccount() {
        if (!rowAdd.isEnabled) {
            Toast.makeText(activity, "Quita una cuenta para poder agregar otra.", Toast.LENGTH_LONG).show()
            return
        }
        val current = AccountSwitcher.orderedAccounts(activity)
            .firstOrNull { it.uid == AccountSwitcher.currentRealUser()?.uid }?.displayName ?: "tu cuenta actual"
        AlertDialog.Builder(activity)
            .setTitle("Agregar otra cuenta")
            .setMessage("Vas a iniciar sesión con otra cuenta. $current queda guardada en este teléfono y podrás volver a ella con un toque, sin contraseña.")
            .setPositiveButton("Continuar") { _, _ -> addAccount() }
            .setNegativeButton("Cancelar", null)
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
                showMessage("No se pudo agregar otra cuenta", AccountSwitcher.friendlyMessage(it))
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
                        .setTitle("Cambios sin subir")
                        .setMessage(AccountSwitcher.PENDING_SYNC_MESSAGE + "\n\nSi cambias igual, esos cambios se perderán.")
                        .setPositiveButton("Reintentar") { _, _ -> switchTo(account) }
                        .setNeutralButton("Cambiar igual") { _, _ -> switchTo(account, allowUnsyncedLoss = true) }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
                is AccountSwitcher.SwitchResult.NeedsLogin -> {
                    setBusy(false)
                    renderRows()
                    AlertDialog.Builder(activity)
                        .setTitle("Inicia sesión otra vez")
                        .setMessage("${result.message}\n\nCuenta: ${result.account.email.ifBlank { result.account.displayName }}")
                        .setPositiveButton("Iniciar sesión") { _, _ -> loginAgain(result.account) }
                        .setNegativeButton("Ahora no", null)
                        .show()
                }
                is AccountSwitcher.SwitchResult.Failed -> {
                    setBusy(false)
                    showMessage("No se pudo cambiar de cuenta", result.message)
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
                    showMessage("No se pudo continuar", AccountSwitcher.friendlyMessage(it))
                }
        }
    }

    private fun showMessage(title: String, message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Entendido", null)
            .show()
    }
}
