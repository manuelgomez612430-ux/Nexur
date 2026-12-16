package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.gomezmart.app.databinding.ActivityTutorialBinding
import com.gomezmart.app.databinding.ItemTutorialSlideBinding
import com.gomezmart.app.util.tr

data class TutorialSlide(
    val title: String,
    val description: String,
    val imageRes: Int
)

class TutorialActivity : BaseActivity() {

    private lateinit var binding: ActivityTutorialBinding
    private var slides = listOf<TutorialSlide>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Soporte para Edge-to-Edge (Estabilizado)
        enableEdgeToEdge()
        
        binding = ActivityTutorialBinding.inflate(layoutInflater)
        setContentView(binding.root)
        
        // Aplicar padding para evitar que los controles se oculten tras las barras del sistema
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        initializeSlides()
        setupViewPager()
        setupListeners()
        setupDots(0)
    }

    private fun initializeSlides() {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS")

        slides = if (businessType == "LOANS") {
            listOf(
                TutorialSlide(
                    tr(R.string.c_bienvenido_a_gomezmart_prestamos),
                    tr(R.string.c_tu_aliado_inteligente_para_la_gestion),
                    R.drawable.gomezmart_logo
                ),
                TutorialSlide(
                    tr(R.string.c_cartera_de_clientes),
                    tr(R.string.c_organiza_a_tus_clientes_guarda_sus),
                    android.R.drawable.ic_menu_my_calendar
                ),
                TutorialSlide(
                    tr(R.string.c_prestamos_rapidos),
                    tr(R.string.c_registra_nuevos_creditos_en_segundos_cal),
                    android.R.drawable.ic_menu_add
                ),
                TutorialSlide(
                    tr(R.string.c_control_de_cobros),
                    tr(R.string.c_visualiza_cuanto_has_prestado_cuanto_has),
                    android.R.drawable.ic_menu_compass
                ),
                TutorialSlide(
                    tr(R.string.c_respaldo_en_la_nube),
                    tr(R.string.c_nunca_pierdas_tus_cuentas_sincronizamos),
                    android.R.drawable.ic_lock_lock
                )
            )
        } else {
            listOf(
                TutorialSlide(
                    tr(R.string.c_bienvenido_a_gomezmart_2),
                    tr(R.string.c_tu_sistema_inteligente_de_gestion_comerc),
                    R.drawable.gomezmart_logo
                ),
                TutorialSlide(
                    tr(R.string.c_gestion_de_inventario),
                    tr(R.string.c_registra_tus_productos_controla_el_stock),
                    android.R.drawable.ic_menu_save
                ),
                TutorialSlide(
                    tr(R.string.c_ventas_rapidas),
                    tr(R.string.c_realiza_ventas_usando_el_escaner_de),
                    android.R.drawable.ic_menu_add
                ),
                TutorialSlide(
                    tr(R.string.c_analisis_de_rendimiento),
                    tr(R.string.c_mide_el_crecimiento_de_tu_negocio),
                    android.R.drawable.ic_menu_compass
                ),
                TutorialSlide(
                    tr(R.string.c_sincronizacion_segura),
                    tr(R.string.c_tus_datos_estan_protegidos_en_la),
                    android.R.drawable.ic_lock_lock
                )
            )
        }
    }

    private fun setupViewPager() {
        binding.viewPagerTutorial.adapter = TutorialAdapter(slides)
        binding.viewPagerTutorial.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                setupDots(position)
                if (position == slides.size - 1) {
                    binding.btnNextTutorial.text = tr(R.string.c_comenzar)
                } else {
                    binding.btnNextTutorial.text = tr(R.string.c_siguiente)
                }
            }
        })
    }

    private fun setupListeners() {
        binding.btnSkipTutorial.setOnClickListener { finishTutorial() }
        binding.btnNextTutorial.setOnClickListener {
            if (binding.viewPagerTutorial.currentItem < slides.size - 1) {
                binding.viewPagerTutorial.currentItem += 1
            } else {
                finishTutorial()
            }
        }
    }

    private fun setupDots(position: Int) {
        binding.layoutDots.removeAllViews()
        for (i in slides.indices) {
            val dot = View(this)
            val params = LinearLayout.LayoutParams(24, 24)
            params.setMargins(8, 0, 8, 0)
            dot.layoutParams = params
            dot.background = ContextCompat.getDrawable(this, if (i == position) R.drawable.badge_dot else android.R.drawable.btn_radio)
            binding.layoutDots.addView(dot)
        }
    }

    private fun finishTutorial() {
        val prefs = getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("tutorial_shown", true).apply()
        finish()
    }

    inner class TutorialAdapter(private val items: List<TutorialSlide>) : RecyclerView.Adapter<TutorialAdapter.ViewHolder>() {
        inner class ViewHolder(val b: ItemTutorialSlideBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemTutorialSlideBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            holder.b.tvTutorialTitle.text = item.title
            holder.b.tvTutorialDesc.text = item.description
            holder.b.ivTutorialImage.setImageResource(item.imageRes)
            if (item.imageRes == R.drawable.gomezmart_logo) {
                holder.b.ivTutorialImage.scaleType = ImageView.ScaleType.FIT_CENTER
            } else {
                holder.b.ivTutorialImage.scaleType = ImageView.ScaleType.CENTER_INSIDE
                holder.b.ivTutorialImage.alpha = 0.5f
            }
        }
        override fun getItemCount() = items.size
    }
}
