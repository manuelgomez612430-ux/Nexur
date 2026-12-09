package com.gomezmart.app.util

import android.view.View
import android.widget.TextView
import android.widget.Toast
import com.gomezmart.app.R
import com.google.android.material.button.MaterialButton
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Tarjeta "Prueba gratis del Estudio IA" (layout include_ai_free_trial_card): 3 créditos una sola
 * vez por cuenta. Solo se muestra cuando el servidor confirma en ai_wallets que aún no se usó
 * (freeTrialClaimed == false); el saldo lo concede la función claimAiFreeTrial, nunca la app.
 */
class AiFreeTrialCard(private val card: View) {
    private val button = card.findViewById<MaterialButton>(R.id.btnAiFreeTrialClaim)
    private val body = card.findViewById<TextView>(R.id.tvAiFreeTrialBody)
    private var claiming = false
    private var claimedLocally = false

    init {
        button.setOnClickListener { claim() }
    }

    fun render(wallet: AiCreditsManager.Wallet?) {
        val user = FirebaseAuth.getInstance().currentUser
        val eligible = user != null && !user.isAnonymous && !claimedLocally &&
            wallet?.freeTrialClaimed == false
        card.visibility = if (eligible || claiming) View.VISIBLE else View.GONE
    }

    private fun claim() {
        if (claiming) return
        claiming = true
        button.isEnabled = false
        val ctx = card.context
        CoroutineScope(Dispatchers.Main).launch {
            val res = runCatching { AiCreditsApi.claimFreeTrial() }.getOrNull()
            claiming = false
            val status = res?.result?.optString("status").orEmpty()
            val msg = when {
                res?.ok == true && status == "GRANTED" -> ctx.getString(R.string.ai_free_trial_granted)
                res?.ok == true && status == "ALREADY_CLAIMED" -> ctx.getString(R.string.ai_free_trial_already)
                else -> res?.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.ai_free_trial_error)
            }
            if (res?.ok == true && (status == "GRANTED" || status == "ALREADY_CLAIMED")) {
                claimedLocally = true
                card.visibility = View.GONE
            } else {
                button.isEnabled = true
                body.text = ctx.getString(R.string.ai_free_trial_body)
            }
            if (card.isAttachedToWindow) Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }
}
