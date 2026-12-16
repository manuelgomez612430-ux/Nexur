package com.gomezmart.app.businesschat

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.ActivityBusinessChatBinding
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Una conversación del chat del negocio: la ven igual el dueño y los colaboradores con permiso.
 * Arriba quién atiende ("Atender yo", "Terminado"); abajo se responde como el negocio.
 */
class BusinessChatActivity : BaseActivity() {

    companion object {
        private const val EXTRA_OWNER = "BIZ_OWNER_UID"
        private const val EXTRA_CUSTOMER = "BIZ_CUSTOMER_UID"
        private const val EXTRA_NAME = "BIZ_CUSTOMER_NAME"

        fun intent(context: Context, ownerUid: String, customerUid: String, customerName: String = ""): Intent =
            Intent(context, BusinessChatActivity::class.java)
                .putExtra(EXTRA_OWNER, ownerUid)
                .putExtra(EXTRA_CUSTOMER, customerUid)
                .putExtra(EXTRA_NAME, customerName)

        /** El chat que está abierto ahora (para no avisar con notificación de lo que ya se ve). */
        @Volatile var openCustomerUid: String? = null
            private set
    }

    private lateinit var binding: ActivityBusinessChatBinding
    private lateinit var ownerUid: String
    private lateinit var customerUid: String
    private val myUid: String get() = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
    private val adapter = MessagesAdapter()
    private var threadReg: ListenerRegistration? = null
    private var messagesReg: ListenerRegistration? = null
    private var thread: BizThread? = null
    private var lastReadMarkedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBusinessChatBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.headerBizChat, applyTop = true, applyBottom = false, applyHorizontal = true)
        applyWindowInsets(binding.footerBizChat, applyTop = false, applyBottom = true, applyHorizontal = true)

        ownerUid = intent.getStringExtra(EXTRA_OWNER).orEmpty()
        customerUid = intent.getStringExtra(EXTRA_CUSTOMER).orEmpty()
        if (ownerUid.isBlank() || customerUid.isBlank() || myUid.isBlank()) {
            finish()
            return
        }
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Cliente" }
        showName(name)

        binding.btnBizBack.setOnClickListener { finish() }
        binding.rvBizMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.rvBizMessages.adapter = adapter

        binding.btnBizSend.setOnClickListener { send() }
        binding.btnBizTake.setOnClickListener {
            BusinessChat.assignToMe(this, ownerUid, customerUid)
            Toast.makeText(this, tr(R.string.c_ahora_atiendes_tu_esta_conversacion), Toast.LENGTH_SHORT).show()
        }
        binding.btnBizDone.setOnClickListener {
            val done = thread?.isDone != true
            BusinessChat.setDone(ownerUid, customerUid, done)
            if (done) {
                Toast.makeText(this, tr(R.string.c_conversacion_terminada), Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::ownerUid.isInitialized || ownerUid.isBlank()) return
        openCustomerUid = customerUid
        // Sin ningún sistema publicado en el Mercado no se responde desde el chat del negocio
        // (las reglas lo rechazan): se puede leer el historial, pero no escribir.
        renderReplyAllowed(BusinessChat.ownerHasPublishedBusiness(this, ownerUid) != false)
        BusinessChat.refreshPublished(this, ownerUid) {
            if (!isFinishing && !isDestroyed) renderReplyAllowed(BusinessChat.ownerHasPublishedBusiness(this, ownerUid) != false)
        }
        threadReg = BusinessChat.listenThread(ownerUid, customerUid) { t ->
            thread = t
            renderThread(t)
        }
        messagesReg = BusinessChat.listenMessages(ownerUid, customerUid, { list ->
            adapter.submit(list)
            binding.tvBizChatEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            binding.tvBizChatEmpty.text = tr(R.string.c_aun_no_hay_mensajes)
            if (list.isNotEmpty()) binding.rvBizMessages.scrollToPosition(list.size - 1)
            markReadIfNeeded(list)
        }, { _ ->
            binding.tvBizChatEmpty.visibility = View.VISIBLE
            binding.tvBizChatEmpty.text = tr(R.string.c_no_tienes_permiso_para_ver_el)
            binding.footerBizChat.visibility = View.GONE
        })
    }

    override fun onStop() {
        threadReg?.remove(); threadReg = null
        messagesReg?.remove(); messagesReg = null
        if (openCustomerUid == customerUid) openCustomerUid = null
        super.onStop()
    }

    private fun renderReplyAllowed(allowed: Boolean) {
        binding.etBizReply.isEnabled = allowed
        binding.btnBizSend.isEnabled = allowed
        binding.btnBizSend.alpha = if (allowed) 1f else 0.4f
        binding.etBizReply.hint =
            if (allowed) tr(R.string.c_responder_como_el_negocio) else tr(R.string.c_publica_tu_negocio_en_el_mercado)
    }

    private fun showName(name: String) {
        binding.tvBizChatName.text = name
        binding.tvBizChatAvatar.text = name.trim().firstOrNull()?.uppercase() ?: "C"
    }

    private fun renderThread(t: BizThread?) {
        if (t == null) {
            binding.tvBizAssignee.text = tr(R.string.c_sin_asignar)
            return
        }
        showName(t.customerName)
        val subtitle = BusinessChat.sourceLabel(t).let { if (it == "Pregunta") "Cliente" else "Cliente · $it" }
        binding.tvBizChatSubtitle.text = subtitle
        binding.tvBizAssignee.text = BusinessChat.assigneeLabel(t, myUid)
        binding.btnBizTake.visibility = if (t.assignedTo == myUid && !t.isDone) View.GONE else View.VISIBLE
        binding.btnBizDone.text = if (t.isDone) "Reabrir" else "Terminado"
    }

    private fun markReadIfNeeded(list: List<BizMessage>) {
        val lastCustomer = list.lastOrNull { !it.fromBusiness } ?: return
        val unread = thread?.unreadForBusiness ?: 1
        if (unread <= 0 && lastReadMarkedAt >= lastCustomer.timestamp) return
        if (lastReadMarkedAt >= lastCustomer.timestamp) return
        lastReadMarkedAt = lastCustomer.timestamp
        BusinessChat.markRead(this, ownerUid, customerUid)
    }

    private fun send() {
        val text = binding.etBizReply.text?.toString().orEmpty()
        if (text.isBlank()) return
        if (BusinessChat.sendReply(this, ownerUid, customerUid, text) != null) {
            binding.etBizReply.setText("")
        } else {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_enviar_revisa_tu), Toast.LENGTH_SHORT).show()
        }
    }

    private inner class MessagesAdapter : RecyclerView.Adapter<MessagesAdapter.Holder>() {
        private var items: List<BizMessage> = emptyList()
        private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

        fun submit(list: List<BizMessage>) {
            items = list
            notifyDataSetChanged()
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val row: LinearLayout = view.findViewById(R.id.rowBizMessage)
            val bubble: LinearLayout = view.findViewById(R.id.boxBizBubble)
            val label: TextView = view.findViewById(R.id.tvBizOrderLabel)
            val text: TextView = view.findViewById(R.id.tvBizText)
            val meta: TextView = view.findViewById(R.id.tvBizMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_business_message, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val m = items[position]
            val mine = m.fromBusiness
            h.row.gravity = if (mine) Gravity.END else Gravity.START
            val isOrder = m.messageType == "ORDER_ALERT"
            val isProduct = m.messageType == "PRODUCT_CARD"
            h.bubble.setBackgroundResource(
                when {
                    isOrder || isProduct -> R.drawable.bg_biz_order_card
                    mine -> R.drawable.bg_biz_bubble_me
                    else -> R.drawable.bg_biz_bubble_other
                }
            )
            h.label.visibility = if (isOrder || isProduct) View.VISIBLE else View.GONE
            h.label.text = if (isOrder) "PEDIDO" else "PRODUCTO"
            h.text.setTextColor(if (mine && !isOrder && !isProduct) Color.WHITE else Color.parseColor("#1F1A2E"))
            h.text.text = when {
                m.messageType == "IMAGE" && m.message.isBlank() -> "📷 Foto"
                else -> m.message
            }
            val time = if (m.timestamp > 0) timeFmt.format(Date(m.timestamp)) else ""
            h.meta.text = if (mine) listOf(m.senderName, time).filter { it.isNotBlank() }.joinToString(" · ") else time
        }
    }
}
