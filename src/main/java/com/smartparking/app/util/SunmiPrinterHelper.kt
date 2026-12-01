package com.smartparking.app.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import woyou.aidl.IWoyouService
import woyou.aidl.ICallback

class SunmiPrinterHelper(private val context: Context) {
    private var sunmiService: IWoyouService? = null

    private val innerConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            sunmiService = IWoyouService.Stub.asInterface(service)
            println("Sunmi Printer Service Connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            sunmiService = null
            println("Sunmi Printer Service Disconnected")
        }
    }

    fun bindService() {
        val intent = Intent()
        intent.setPackage("com.sunmi.extprinterservice")
        intent.action = "com.sunmi.extprinterservice.PrinterService"
        context.bindService(intent, innerConnection, Context.BIND_AUTO_CREATE)
    }

    fun unbindService() {
        context.unbindService(innerConnection)
    }

    fun printRaw(data: ByteArray) {
        try {
            sunmiService?.sendRAWData(data, object : ICallback.Stub() {
                override fun onRunResult(isSuccess: Boolean) {}
                override fun onReturnString(result: String?) {}
                override fun onRaiseException(code: Int, msg: String?) {}
            })
        } catch (e: RemoteException) {
            e.printStackTrace()
        }
    }
    
    fun initPrinter() {
        try {
            sunmiService?.printerInit(null)
        } catch (e: RemoteException) {
            e.printStackTrace()
        }
    }
}
