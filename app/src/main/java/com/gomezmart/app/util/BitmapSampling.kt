package com.gomezmart.app.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Carga fotos sin ocupar más memoria de la necesaria (requisito de memoria de Google Play,
 * vigente desde el 15 de febrero de 2027).
 *
 * Primero lee solo las medidas de la imagen y luego la decodifica con `inSampleSize` (potencia
 * de 2) de forma que su lado mayor siga siendo >= [maxDim]. Así una foto de cámara de 12-50 MP
 * ya no se carga entera (50-200 MB); quien llama sigue escalando al tamaño exacto como antes,
 * por lo que la calidad final no cambia.
 */
object BitmapSampling {

    fun sampleSizeFor(width: Int, height: Int, maxDim: Int): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        val longest = maxOf(width, height)
        var sample = 1
        while (longest / (sample * 2) >= maxDim) {
            sample *= 2
        }
        return sample
    }

    fun decodeFile(path: String, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
        }
        return BitmapFactory.decodeFile(path, opts)
    }

    fun decodeByteArray(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
