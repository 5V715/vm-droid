package dev.silas.vmdroid.web

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/**
 * Announces the web server with mDNS as `vm-droid`, so that it can be found without typing an
 * address. Run it while the server runs. The addresses the phone shows work without it, so a
 * failure is only logged.
 */
class Announcer(context: Context, private val log: (String) -> Unit) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private var listener: NsdManager.RegistrationListener? = null

    @Synchronized
    fun start(port: Int = 8443) {
        if (listener != null) return
        val service = NsdServiceInfo().apply {
            serviceName = "vm-droid"
            serviceType = "_https._tcp"
            setPort(port)
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = log("Announced as ${info.serviceName}")

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                // Forgotten, so that the next start tries again.
                forget(this)
                log("Could not announce the web server: error $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) =
                log("Could not end the announcement: error $errorCode")
        }
        manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration)
        listener = registration
    }

    @Synchronized
    private fun forget(registration: NsdManager.RegistrationListener) {
        if (listener === registration) listener = null
    }

    @Synchronized
    fun stop() {
        val registration = listener ?: return
        listener = null
        // Throws if the registration failed and the callback has not run yet.
        try {
            manager.unregisterService(registration)
        } catch (e: IllegalArgumentException) {
            log("There was no announcement to end")
        }
    }
}
