package com.gomezmart.app.fragment

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.launch
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.LoginActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.FragmentBuyerAccountBinding
import com.gomezmart.app.util.AccountRoleResolver
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.ChatMediaStorageHelper
import com.gomezmart.app.util.CourtesyExperienceManager
import com.gomezmart.app.util.NexiCharacterAnimator
import com.gomezmart.app.util.NexiQuotaManager
import com.gomezmart.app.util.UserPlanVisualHelper
import com.gomezmart.app.util.tr

class BuyerAccountFragment : Fragment() {

    private var _binding: FragmentBuyerAccountBinding? = null
    private val binding get() = _binding!!
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }
    private var miniNexiAnimator: NexiCharacterAnimator? = null
    private var isCourtesyReceiverRegistered = false
    private var roleListenerRegistration: ListenerRegistration? = null
    private var latestIdentityState: UserPlanVisualHelper.IdentityPlanState? = null
    /** null = aún no se sabe; evita que la tarjeta parpadee al volver a la pantalla. */
    private var belongsToTeam: Boolean? = null

    private val courtesyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (_binding != null && isAdded) {
                updateAccountUI()
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBuyerAccountBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? BaseActivity)?.applyWindowInsets(binding.headerBuyerAccount, applyTop = true, applyBottom = false)

        binding.btnGuestLoginAccount.setOnClickListener {
            val intent = Intent(requireContext(), LoginActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            activity?.finish()
        }

        binding.cardDownloadedModulesAccount.setOnClickListener {
            val intent = Intent(requireContext(), com.gomezmart.app.DownloadedModulesActivity::class.java)
            (activity as? BaseActivity)?.startActivityWithFade(intent)
        }

        binding.cardGuestSettings.setOnClickListener {
            val intent = Intent(requireContext(), com.gomezmart.app.NotificationSettingsActivity::class.java)
            (activity as? BaseActivity)?.startActivityWithFade(intent)
        }

        binding.cardAccountSettings.setOnClickListener {
            val intent = Intent(requireContext(), com.gomezmart.app.AccountSettingsActivity::class.java)
            (activity as? BaseActivity)?.startActivityWithFade(intent)
        }

        binding.cardJoinTeamAccount.setOnClickListener { onJoinTeamClicked() }

        miniNexiAnimator = NexiCharacterAnimator(binding.nexiAccountMiniAvatar, sleepTimeoutMs = 90_000L)
        binding.nexiAccountMiniAvatar.setOnClickListener {
            miniNexiAnimator?.playTapReaction()
            binding.cardAccountCourtesyBanner.performClick()
        }

        registerCourtesyReceiver()
        startCanonicalRoleListener()
        updateAccountUI()
    }

    private fun startCanonicalRoleListener() {
        val user = auth.currentUser ?: return
        val baseActivity = activity as? BaseActivity
        if (baseActivity?.isGuestUser() == true || user.isAnonymous) return
        roleListenerRegistration?.remove()
        roleListenerRegistration = db.collection("users").document(user.uid)
            .addSnapshotListener { snapshot, _ ->
                if (_binding == null || !isAdded || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                val ctx = context ?: return@addSnapshotListener
                AccountRoleResolver.cacheFromFirestoreDoc(ctx, snapshot)
                BillingManager.syncFromUserDocument(ctx, snapshot)
                latestIdentityState = UserPlanVisualHelper.resolveFromDocument(snapshot)
                updateAccountUI()
            }
    }

    private fun registerCourtesyReceiver() {
        if (isCourtesyReceiverRegistered) return
        val ctx = context ?: return
        try {
            ContextCompat.registerReceiver(
                ctx,
                courtesyReceiver,
                IntentFilter(CourtesyExperienceManager.ACTION_COURTESY_GRANTED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isCourtesyReceiverRegistered = true
        } catch (_: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        updateAccountUI()
        refreshJoinTeamCard()
    }

    override fun onPause() {
        miniNexiAnimator?.stop()
        super.onPause()
    }

    private fun updateAccountUI() {
        if (_binding == null) return
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val user = auth.currentUser
        val baseActivity = activity as? BaseActivity
        val isGuest = baseActivity?.isGuestUser() == true || user == null || user.isAnonymous

        if (isGuest) {
            binding.tvGuestName.text = "Modo Invitado"
            binding.tvAccountEmail.visibility = View.GONE
            binding.tvAccountBadge.text = tr(R.string.c_sesion_local_anonima)
            binding.tvAccountBadge.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
            binding.cardAccountBadgeContainer.setCardBackgroundColor(Color.parseColor("#F3E8FF"))
            binding.viewAccountGoldRing.visibility = View.GONE
            binding.ivAccountVerifiedBadge.visibility = View.GONE
            binding.tvAccountPlanBadge.visibility = View.GONE
            binding.cardAccountAvatarRing.strokeColor = ContextCompat.getColor(ctx, R.color.purple_200)
            binding.cardAccountAvatarRing.strokeWidth = (1.5f * density).toInt()
            binding.tvAccountPrivateBizHint.visibility = View.GONE
            binding.cardAccountCourtesyBanner.visibility = View.GONE
            miniNexiAnimator?.stop()
            binding.tvHeaderAccountSummary.text = tr(R.string.c_modo_invitado_sesion_local)
            binding.tvAccountProfileInitial.text = "👤"
            binding.ivAccountProfilePhoto.visibility = View.GONE
            binding.cardGuestActionPrompt.visibility = View.VISIBLE
            return
        }

        binding.cardGuestActionPrompt.visibility = View.GONE

        val prefs = ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val userName = prefs.getString("user_full_name", user.displayName ?: "Usuario registrado")
        val userPhoto = prefs.getString("user_photo_url", user.photoUrl?.toString())
        val userEmail = user.email ?: prefs.getString("user_email", "") ?: ""

        binding.tvGuestName.text = if (!userName.isNullOrBlank()) userName else "Usuario registrado"

        val roleSnapshot = AccountRoleResolver.readCachedRole(ctx)
        val roleStyle = AccountRoleResolver.getVisualStyle(roleSnapshot.accountRole)

        if (userEmail.isNotEmpty()) {
            binding.tvAccountEmail.visibility = View.VISIBLE
            binding.tvAccountEmail.text = userEmail
            binding.tvHeaderAccountSummary.text = userEmail
        } else {
            binding.tvAccountEmail.visibility = View.GONE
            binding.tvHeaderAccountSummary.text = tr(R.string.c_gomezmart, roleSnapshot.roleLabel)
        }

        // Badge principal SIEMPRE muestra el rol canónico de la cuenta (nunca cambia por estar en Mercado)
        binding.cardAccountBadgeContainer.setCardBackgroundColor(roleStyle.backgroundColor)
        binding.tvAccountBadge.setTextColor(roleStyle.textColor)
        binding.tvAccountBadge.text = roleSnapshot.badgeText

        if (roleSnapshot.accountRole == AccountRoleResolver.AccountRole.BUYER && roleSnapshot.privateBusinessCount > 0) {
            binding.tvAccountPrivateBizHint.visibility = View.VISIBLE
            binding.tvAccountPrivateBizHint.text = if (roleSnapshot.privateBusinessCount > 1) {
                "🔒 Gestionas ${roleSnapshot.privateBusinessCount} negocios en modo privado · Publica uno para activar el rol Dueño"
            } else {
                "🔒 Gestionas un negocio en modo privado · Publica tu página para activar el rol Dueño"
            }
        } else {
            binding.tvAccountPrivateBizHint.visibility = View.GONE
        }

        val activeTier = BillingManager.getActiveTier(ctx)
        val hasCourtesy = BillingManager.hasActiveCourtesyPlan(ctx)
        val liveState = latestIdentityState ?: UserPlanVisualHelper.resolveFromLocalCache(
            rawPlanTier = activeTier,
            planExpiresAt = if (hasCourtesy) BillingManager.getCourtesyExpiresAt(ctx) else 0L,
            rawVerificationStatus = prefs.getString("user_verification_status", null),
            rawIsVerified = prefs.getBoolean("user_is_verified", false)
        )
        val planTier = liveState.planTier
        val isVip = planTier == UserPlanVisualHelper.PlanTier.PREMIUM
        val isPro = planTier == UserPlanVisualHelper.PlanTier.PRO

        // Identidad visual consistente: Normal (morado), Pro (azul), Premium (dorado) + sello oficial solo si aprobado
        UserPlanVisualHelper.applyAvatarRing(
            avatarCard = binding.cardAccountAvatarRing,
            planTier = planTier,
            size = UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
            outerGoldRingView = binding.viewAccountGoldRing
        )
        UserPlanVisualHelper.applyPlanBadge(binding.tvAccountPlanBadge, planTier, compact = true)
        UserPlanVisualHelper.applyVerifiedBadge(binding.ivAccountVerifiedBadge, liveState.isOfficiallyVerified)

        if (isPro || isVip) {
            binding.cardAccountCourtesyBanner.visibility = View.VISIBLE
            miniNexiAnimator?.startLivingLoop()

            val accent = if (isVip) Color.parseColor("#D97706") else Color.parseColor("#2563EB")
            val bg = if (isVip) Color.parseColor("#FFFBEB") else Color.parseColor("#EFF6FF")
            val softBorder = if (isVip) Color.parseColor("#FDE68A") else Color.parseColor("#BFDBFE")

            binding.cardAccountCourtesyBanner.strokeColor = accent
            binding.cardAccountCourtesyBanner.setCardBackgroundColor(bg)
            binding.cardAccountMiniNexiHalo.strokeColor = softBorder
            binding.tvAccountCourtesyTitle.setTextColor(if (isVip) Color.parseColor("#92400E") else Color.parseColor("#1D4ED8"))
            binding.tvAccountCourtesyArrow.setTextColor(accent)

            if (hasCourtesy) {
                miniNexiAnimator?.playFullHotelCrown()
                val time = CourtesyExperienceManager.computeTimeRemaining(
                    BillingManager.getCourtesyExpiresAt(ctx),
                    BillingManager.getCourtesyGrantedAt(ctx)
                )
                binding.tvAccountCourtesyTitle.text = if (isVip) {
                    "👑 Plan Empresarial · Cortesía"
                } else {
                    "🎁 Plan Profesional · Cortesía"
                }
                if (time.isExpiringSoon) {
                    val cloudStr = ChatMediaStorageHelper.formatSize(
                        BillingManager.getUsedCloudBytes(ctx).coerceAtLeast(prefs.getLong("chat_backup_bytes", 0L))
                    )
                    val nexiCount = NexiQuotaManager.getTotalLifetimeQueries(ctx)
                    binding.tvAccountCourtesySub.text = tr(R.string.c_vence_en_h_y_consultas_ia, time.hoursLeft, time.formattedExpiryDate, cloudStr, nexiCount)
                } else {
                    val remLabel = if (time.daysLeft == 1) "1 día" else "${time.daysLeft} días"
                    val totalSuffix = if (time.totalGrantedDays > 0) " de ${time.totalGrantedDays}" else ""
                    binding.tvAccountCourtesySub.text = tr(R.string.c_te_quedan_vence_el_ver_uso, remLabel, totalSuffix, time.formattedExpiryDate)
                }
                binding.cardAccountCourtesyBanner.setOnClickListener {
                    val act = activity ?: return@setOnClickListener
                    CourtesyExperienceManager.showActivePlanDashboardSheet(act, isFirstCelebration = false)
                }
            } else {
                miniNexiAnimator?.playGreetingWave()
                val limitStr = if (isVip) "1.5 GB Nube · 50 Nexi/día · +20% IA" else "250 MB Nube · 10 Nexi/día · +10% IA"
                binding.tvAccountCourtesyTitle.text = if (isVip) "👑 Plan Empresarial Activo" else "🛡️ Plan Profesional Activo"
                binding.tvAccountCourtesySub.text = tr(R.string.c_toca_para_ver_tu_uso_de, limitStr)
                binding.cardAccountCourtesyBanner.setOnClickListener {
                    val act = activity ?: return@setOnClickListener
                    CourtesyExperienceManager.showActivePlanDashboardSheet(act, isFirstCelebration = false)
                }
            }
        } else {
            binding.cardAccountCourtesyBanner.visibility = View.GONE
            miniNexiAnimator?.stop()
        }

        if (!userPhoto.isNullOrEmpty()) {
            binding.ivAccountProfilePhoto.visibility = View.VISIBLE
            Glide.with(this).load(userPhoto).circleCrop().into(binding.ivAccountProfilePhoto)
        } else {
            binding.ivAccountProfilePhoto.visibility = View.GONE
            val initial = if (!userName.isNullOrEmpty()) userName[0].uppercaseChar().toString() else "👤"
            binding.tvAccountProfileInitial.text = initial
        }
    }

    fun scrollToCardForTour(viewId: Int, onReady: () -> Unit) {
        val currentBinding = _binding
        if (currentBinding == null || !isAdded) {
            onReady()
            return
        }
        val target = currentBinding.root.findViewById<View>(viewId)
        if (target == null) {
            onReady()
            return
        }
        currentBinding.nsvBuyerAccount.post {
            val b = _binding
            if (b == null || !isAdded) {
                onReady()
                return@post
            }
            val targetY = (target.top - (48 * resources.displayMetrics.density).toInt()).coerceAtLeast(0)
            b.nsvBuyerAccount.smoothScrollTo(0, targetY)
            b.nsvBuyerAccount.postDelayed({ onReady() }, 240L)
        }
    }

    private fun isGuestAccount(): Boolean {
        val user = auth.currentUser
        return (activity as? BaseActivity)?.isGuestUser() == true || user == null || user.isAnonymous
    }

    /** Invitados la ven siempre; con cuenta, solo si todavía no trabaja en ningún equipo. */
    private fun refreshJoinTeamCard() {
        if (_binding == null) return
        if (isGuestAccount()) {
            binding.cardJoinTeamAccount.visibility = View.VISIBLE
            return
        }
        val uid = auth.currentUser?.uid ?: return
        binding.cardJoinTeamAccount.visibility = if (belongsToTeam == false) View.VISIBLE else View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            val inTeam = com.gomezmart.app.team.TeamRepository.loadMyMemberships(db, uid).isNotEmpty()
            belongsToTeam = inTeam
            if (_binding != null) {
                binding.cardJoinTeamAccount.visibility = if (inTeam) View.GONE else View.VISIBLE
            }
        }
    }

    private fun onJoinTeamClicked() {
        val host = activity as? androidx.appcompat.app.AppCompatActivity ?: return
        if (isGuestAccount()) {
            androidx.appcompat.app.AlertDialog.Builder(host)
                .setTitle(R.string.account_join_team_guest_title)
                .setMessage(R.string.account_join_team_guest_msg)
                .setPositiveButton(R.string.account_join_team_guest_login) { _, _ ->
                    val intent = Intent(host, LoginActivity::class.java)
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    startActivity(intent)
                    host.finish()
                }
                .setNegativeButton(R.string.account_join_team_guest_close, null)
                .show()
            return
        }
        com.gomezmart.app.team.TeamJoinFlow.start(host) {
            belongsToTeam = true
            if (_binding != null) binding.cardJoinTeamAccount.visibility = View.GONE
            startActivity(Intent(host, com.gomezmart.app.WelcomeRoleActivity::class.java))
        }
    }

    override fun onDestroyView() {
        roleListenerRegistration?.remove()
        roleListenerRegistration = null
        if (isCourtesyReceiverRegistered) {
            try {
                context?.unregisterReceiver(courtesyReceiver)
            } catch (_: Exception) {}
            isCourtesyReceiverRegistered = false
        }
        miniNexiAnimator?.stop()
        miniNexiAnimator = null
        super.onDestroyView()
        _binding = null
    }
}
