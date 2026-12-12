package com.gomezmart.app.businesschat

import android.content.Context
import android.graphics.Color
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.R
import com.gomezmart.app.databinding.FragmentBuyerChatsBinding
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pestañas "Personal | Negocio" de la bandeja Mensajes (opción A que eligió Manuel).
 * Personal = la lista de siempre (layoutChatsSection). Negocio = clientes del negocio que atiende
 * esta cuenta, con filtros Sin responder / Míos / Todos / Terminados.
 */
class BusinessInboxController(
    private val context: Context,
    private val binding: FragmentBuyerChatsBinding
) {
    private var ownerUid: String? = null
    private var reg: ListenerRegistration? = null
    private var all: List<BizThread> = emptyList()
    private var filter = BusinessChat.Filter.UNANSWERED
    private var showingBusiness = false
    private val adapter = ThreadsAdapter()
    private val myUid: String get() = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()

    fun setup() {
        binding.rvBizThreads.layoutManager = LinearLayoutManager(context)
        binding.rvBizThreads.adapter = adapter
        binding.tabChatsPersonal.setOnClickListener { select(false) }
        binding.tabChatsBusiness.setOnClickListener { select(true) }
        binding.chipGroupBiz.setOnCheckedStateChangeListener { _, ids ->
            filter = when (ids.firstOrNull()) {
                R.id.chipBizMine -> BusinessChat.Filter.MINE
                R.id.chipBizAll -> BusinessChat.Filter.ALL
                R.id.chipBizDone -> BusinessChat.Filter.DONE
                else -> BusinessChat.Filter.UNANSWERED
            }
            render()
        }
    }

    /**
     * Al volver a la pantalla: decide si se ven las pestañas y empieza a escuchar. La pestaña Negocio
     * solo aparece si el sistema activo está publicado en el Mercado; se vuelve a preguntar al
     * Mercado cada vez y, si cambió, se redibuja.
     */
    fun start(openBusiness: Boolean = false) {
        val enabled = BusinessChat.isEnabled(context)
        showOwner(if (enabled) BusinessChat.inboxOwnerUid(context) else null, openBusiness)
        val candidate = if (enabled) BusinessChat.inboxCandidateUid(context) else null
        if (candidate != null && !refreshing) {
            refreshing = true
            BusinessChat.refreshPublished(context, candidate) { changed ->
                refreshing = false
                if (changed && started) showOwner(BusinessChat.inboxOwnerUid(context), openBusiness && !showingBusiness)
            }
        }
    }

    private var refreshing = false
    private var started = false

    private fun showOwner(owner: String?, openBusiness: Boolean) {
        started = true
        if (owner != ownerUid) {
            reg?.remove()
            reg = null
            all = emptyList()
        }
        ownerUid = owner
        if (owner == null) {
            binding.segBizTabs.visibility = View.GONE
            select(false)
            return
        }
        binding.segBizTabs.visibility = View.VISIBLE
        if (reg == null) {
            reg = BusinessChat.listenThreads(owner, { list ->
                all = list
                render()
            }, { _ ->
                all = emptyList()
                binding.tvBizEmpty.text = "No tienes permiso para atender el chat de este negocio.\nPídele al dueño que lo active en Mi equipo."
                render(error = true)
            })
        }
        if (openBusiness) select(true) else applyVisibility()
    }

    fun stop() {
        started = false
        reg?.remove()
        reg = null
    }

    private fun select(business: Boolean) {
        showingBusiness = business && ownerUid != null
        val on = R.drawable.bg_biz_segment_on
        binding.tabChatsPersonal.setBackgroundResource(if (showingBusiness) 0 else on)
        binding.tabChatsBusiness.setBackgroundResource(if (showingBusiness) on else 0)
        binding.tabChatsPersonal.setTextColor(if (showingBusiness) Color.WHITE else Color.parseColor("#0F172A"))
        binding.tabChatsBusiness.setTextColor(if (showingBusiness) Color.parseColor("#0F172A") else Color.WHITE)
        applyVisibility()
    }

    private fun applyVisibility() {
        binding.layoutChatsSection.visibility = if (showingBusiness) View.GONE else View.VISIBLE
        binding.layoutBusinessSection.visibility = if (showingBusiness) View.VISIBLE else View.GONE
        binding.fabNewChatCommunity.visibility = if (showingBusiness) View.GONE else View.VISIBLE
        binding.cardSearchUser.visibility = if (showingBusiness) View.GONE else View.VISIBLE
    }

    private fun render(error: Boolean = false) {
        val pending = BusinessChat.countUnanswered(all)
        binding.tabChatsBusiness.text = if (pending > 0) "Negocio · $pending" else "Negocio"
        binding.chipBizUnanswered.text = if (pending > 0) "Sin responder · $pending" else "Sin responder"
        val rows = BusinessChat.filterThreads(all, filter, myUid)
        adapter.submit(rows)
        if (error) {
            binding.tvBizEmpty.visibility = View.VISIBLE
            return
        }
        binding.tvBizEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        binding.tvBizEmpty.text = when {
            all.isEmpty() -> "Aquí llegan los mensajes de tus clientes: los que escriben desde tu página, los pedidos y el delivery.\n\nTus chats personales siguen en la pestaña Personal."
            filter == BusinessChat.Filter.UNANSWERED -> "Todo respondido 👌"
            filter == BusinessChat.Filter.MINE -> "No tienes conversaciones asignadas.\nToca \"Atender yo\" dentro de una conversación."
            filter == BusinessChat.Filter.DONE -> "Aún no hay conversaciones terminadas."
            else -> ""
        }
    }

    private inner class ThreadsAdapter : RecyclerView.Adapter<ThreadsAdapter.Holder>() {
        private var items: List<BizThread> = emptyList()
        private val tints = intArrayOf(0xFF7C3AED.toInt(), 0xFF0E7490.toInt(), 0xFFB45309.toInt(), 0xFF047857.toInt(), 0xFFBE185D.toInt(), 0xFF4338CA.toInt())

        fun submit(list: List<BizThread>) {
            items = list
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val avatar: TextView = v.findViewById(R.id.tvBizAvatar)
            val name: TextView = v.findViewById(R.id.tvBizName)
            val time: TextView = v.findViewById(R.id.tvBizTime)
            val tag: TextView = v.findViewById(R.id.tvBizTag)
            val last: TextView = v.findViewById(R.id.tvBizLast)
            val who: TextView = v.findViewById(R.id.tvBizWho)
            val unread: TextView = v.findViewById(R.id.tvBizUnread)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_business_thread, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val t = items[position]
            h.avatar.text = t.customerName.trim().firstOrNull()?.uppercase() ?: "C"
            h.avatar.background?.mutate()?.setTint(tints[(t.customerUid.hashCode() and 0x7FFFFFFF) % tints.size])
            h.name.text = t.customerName
            h.time.text = formatTime(t.lastMessageAt)
            h.tag.text = BusinessChat.sourceLabel(t)
            h.last.text = if (t.lastSenderSide == BusinessChat.SIDE_BUSINESS) "Negocio: ${t.lastMessage}" else t.lastMessage
            h.who.text = BusinessChat.assigneeLabel(t, myUid)
            h.unread.visibility = if (t.unreadForBusiness > 0 && !t.isDone) View.VISIBLE else View.GONE
            h.unread.text = t.unreadForBusiness.coerceAtMost(99).toString()
            h.itemView.setOnClickListener {
                val owner = ownerUid ?: return@setOnClickListener
                context.startActivity(BusinessChatActivity.intent(context, owner, t.customerUid, t.customerName))
            }
        }

        private fun formatTime(ms: Long): String {
            if (ms <= 0) return ""
            return if (DateUtils.isToday(ms)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
            else SimpleDateFormat("dd/MM", Locale.getDefault()).format(Date(ms))
        }
    }
}
