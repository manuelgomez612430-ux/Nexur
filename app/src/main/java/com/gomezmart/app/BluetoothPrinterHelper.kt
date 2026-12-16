package com.gomezmart.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.io.OutputStream
import java.util.UUID
import com.gomezmart.app.util.tr

class BluetoothPrinterHelper(context: Context) {

    private val appContext = context.applicationContext
    private val SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var bluetoothSocket: BluetoothSocket? = null
    @Volatile private var outputStream: OutputStream? = null

    /** En Android 12+ listar o conectar impresoras exige el permiso BLUETOOTH_CONNECT. */
    fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDevice> {
        if (!hasConnectPermission()) return emptyList()
        return try {
            val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bluetoothManager?.adapter
            adapter?.bondedDevices?.toList() ?: emptyList()
        } catch (e: SecurityException) {
            Log.w(TAG, "Sin permiso para listar dispositivos Bluetooth", e)
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun deviceName(device: BluetoothDevice): String =
        try { device.name ?: "Desconocido" } catch (_: SecurityException) { "Desconocido" }

    /**
     * Conecta e imprime en un hilo aparte: connect() bloquea varios segundos y en el hilo
     * principal provocaba un ANR. Los avisos al usuario se muestran en el hilo principal.
     */
    @SuppressLint("MissingPermission")
    fun connectAndPrint(device: BluetoothDevice, content: String) {
        Thread({
            try {
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                bluetoothSocket = socket
                socket.connect()
                val stream = socket.outputStream
                outputStream = stream

                val cleanContent = content.replace("á", "a").replace("é", "e").replace("í", "i")
                    .replace("ó", "o").replace("ú", "u").replace("ñ", "n")

                // Comandos ESC/POS (Inicializar + Centrar)
                writeInChunks(stream, byteArrayOf(0x1B, 0x40, 0x1B, 0x61, 0x01))

                // Cuerpo del ticket en paquetes para evitar desbordamiento del búfer
                writeInChunks(stream, cleanContent.toByteArray(Charsets.UTF_8))

                // Alimentación de papel (3 líneas)
                writeInChunks(stream, byteArrayOf(0x1B, 0x64, 0x03))

                stream.flush()
                showToast(tr(R.string.c_imprimiendo_comprobante), Toast.LENGTH_SHORT)

                // Cerrar el socket tras dar tiempo a la impresora a vaciar su búfer
                Thread.sleep(1500)
                disconnect()
            } catch (e: SecurityException) {
                Log.w(TAG, "Sin permiso de Bluetooth para imprimir", e)
                showToast(tr(R.string.c_permite_el_acceso_a_dispositivos_cercano), Toast.LENGTH_LONG)
                disconnect()
            } catch (e: Exception) {
                Log.e(TAG, "Error de impresión", e)
                showToast(tr(R.string.c_error_de_impresion, e.message ?: "no se pudo conectar"), Toast.LENGTH_LONG)
                disconnect()
            }
        }, "BluetoothPrinter").start()
    }

    private fun showToast(message: String, duration: Int) {
        mainHandler.post { Toast.makeText(appContext, message, duration).show() }
    }

    private fun writeInChunks(stream: OutputStream, bytes: ByteArray) {
        val chunkSize = 256
        var offset = 0
        while (offset < bytes.size) {
            val count = Math.min(chunkSize, bytes.size - offset)
            stream.write(bytes, offset, count)
            stream.flush()
            offset += count
            if (offset < bytes.size) {
                try { Thread.sleep(30) } catch (_: Exception) {}
            }
        }
    }

    fun disconnect() {
        try {
            outputStream?.flush()
            outputStream?.close()
            bluetoothSocket?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error al cerrar la conexión Bluetooth", e)
        } finally {
            outputStream = null
            bluetoothSocket = null
        }
    }

    private companion object {
        const val TAG = "BluetoothPrinter"
    }
}
