package com.gomezmart.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.databinding.ActivityListaComprasBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import com.gomezmart.app.util.tr

class ListaComprasActivity : BaseActivity() {

    private lateinit var binding: ActivityListaComprasBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: SimpleProductAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListaComprasBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        applyWindowInsets(binding.headerLista, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        setupRecyclerView()
        setupListeners()
        loadLowStockProducts()
    }

    private fun setupRecyclerView() {
        adapter = SimpleProductAdapter()
        binding.rvListaCompras.layoutManager = LinearLayoutManager(this)
        binding.rvListaCompras.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBackLista.setOnClickListener { finish() }
        binding.btnHelpLista.setOnClickListener { showHelpDialog() }
        binding.btnEnviarPedido.setOnClickListener { sharePurchaseList() }
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_guia_de_lista_de_compras))
            .setMessage(tr(R.string.c_automatizacion_esta_lista_muestra_solo_p) +
                    "• PEDIDO: Toca el botón azul para enviar toda la lista de faltantes a un proveedor por WhatsApp.\n" +
                    "• ACTUALIZACIÓN: En cuanto registres nuevas entradas en Almacén, el producto desaparecerá de esta lista.")
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }

    private fun loadLowStockProducts() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                database.productDao().allProducts.filter { it.stock <= 5 }
            }
            adapter.submitList(list)
            binding.layoutEmptyLista.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            binding.tvCountFaltantes.text = tr(R.string.c_tienes_productos_por_agotarse, list.size)
            binding.btnEnviarPedido.isEnabled = list.isNotEmpty()
        }
    }

    private fun sharePurchaseList() {
        val products = adapter.getList()
        if (products.isEmpty()) return

        val body = StringBuilder()
        body.append("📝 *LISTA DE COMPRAS / PEDIDO* 📝\n")
        body.append("🏪 *GoMezMart*\n")
        body.append("--------------------------------\n\n")
        
        for (p in products) {
            body.append("• *${p.nombre}* (Stock: ${p.stock})\n")
        }
        
        body.append("\n--------------------------------\n")
        body.append("Por favor, enviar cotización. 📦")

        val intent = Intent(Intent.ACTION_SEND)
        intent.type = "text/plain"
        intent.putExtra(Intent.EXTRA_TEXT, body.toString())
        startActivity(Intent.createChooser(intent, tr(R.string.c_enviar_pedido_por)))
    }

    inner class SimpleProductAdapter : RecyclerView.Adapter<SimpleProductAdapter.ViewHolder>() {
        private var list: List<ProductEntity> = emptyList()
        fun submitList(newList: List<ProductEntity>) {
            list = newList
            notifyDataSetChanged()
        }
        fun getList() = list
        inner class ViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            val t1: TextView = v.findViewById(android.R.id.text1)
            val t2: TextView = v.findViewById(android.R.id.text2)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false))
        }
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val p = list[position]
            holder.t1.text = p.nombre
            holder.t1.setTextColor(resources.getColor(R.color.slate_900, theme))
            holder.t2.text = tr(R.string.c_stock_actual_unidades_categoria, p.stock, p.categoria)
            holder.t2.setTextColor(resources.getColor(R.color.red_600, theme))
        }
        override fun getItemCount() = list.size
    }
}
