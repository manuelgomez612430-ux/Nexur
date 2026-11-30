package com.gomezmart.app

import android.os.Bundle
import com.gomezmart.app.databinding.ActivityInstruccionesBinding

class InstruccionesActivity : BaseActivity() {

    private lateinit var binding: ActivityInstruccionesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInstruccionesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        binding.root.clipToPadding = false // la raíz es un ScrollView: sin esto recorta el contenido bajo el margen
        applyWindowInsets(binding.root, applyTop = true, applyBottom = true)

        binding.btnBackInstrucciones.setOnClickListener {
            finish()
        }
    }
}
