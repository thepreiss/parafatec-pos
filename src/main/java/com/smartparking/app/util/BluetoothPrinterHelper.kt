package com.smartparking.app.util

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.OutputStream
import java.util.*

class BluetoothPrinterHelper(private val context: android.content.Context) {
    @Suppress("DEPRECATION")
    private var bluetoothAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var bluetoothSocket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private val SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

    fun isBluetoothEnabled(): Boolean {
        return bluetoothAdapter?.isEnabled ?: false
    }

    fun getPairedPrinters(): List<BluetoothDevice> {
        val pairedDevices = bluetoothAdapter?.bondedDevices ?: emptySet()
        return pairedDevices.filter { device ->
            // Filtro simples por nome ou classe de dispositivo (opcional)
            device.name?.contains("Printer", ignoreCase = true) == true || 
            device.bluetoothClass?.deviceClass == 1664 // 1664 is often a printer
        }
    }

    fun connect(device: BluetoothDevice): Boolean {
        return try {
            close()
            bluetoothSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            bluetoothSocket?.connect()
            outputStream = bluetoothSocket?.outputStream
            true
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }
    }

    fun sendData(data: ByteArray): Boolean {
        val stream = outputStream ?: return false
        return try {
            stream.write(data)
            stream.flush()
            true
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }
    }

    fun close() {
        try {
            outputStream?.close()
            bluetoothSocket?.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        outputStream = null
        bluetoothSocket = null
    }
}
