package com.oregonradiocompany.orcpixelstv.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

class MdnsAdvertiser(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var listener: NsdManager.RegistrationListener? = null

    fun start(deviceId: String, port: Int, paired: Boolean) {
        val mgr = nsd ?: return
        stop()
        val info = NsdServiceInfo().apply {
            serviceName = "OrcPixelsTV-${deviceId.take(6)}"
            serviceType = "_orcpixels-tv._tcp."
            setPort(port)
            setAttribute("id", deviceId)
            setAttribute("ver", "0.1.0")
            setAttribute("paired", if (paired) "1" else "0")
        }
        val reg = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        listener = reg
        try {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)
        } catch (_: Exception) {
            listener = null
        }
    }

    fun stop() {
        val mgr = nsd ?: return
        val reg = listener ?: return
        listener = null
        try {
            mgr.unregisterService(reg)
        } catch (_: Exception) {
        }
    }
}
