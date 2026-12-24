package dev.silas.vmdroid.vm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.R
import dev.silas.vmdroid.ui.Wording
import dev.silas.vmdroid.vmDroid
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Keeps the process, the CPU and the Wi-Fi awake while the VM runs, and the [Endpoint] with it. The VM
 * itself lives in [VmController]. Everything here runs on the main thread.
 */
class VmService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vmdroid:vm")
    }
    private val wifiLock by lazy {
        getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "vmdroid:stream")
    }
    private var endpoint: Endpoint? = null
    private var watcher: Job? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForeground(NOTIFICATION, notification(text = null), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (intent?.action == ACTION_STOP) vmDroid.vm.stop() else startVm()
        if (vmDroid.vm.state.value is VmState.Off) stopIfLast() else showBrowser()
        return START_NOT_STICKY
    }

    /** Starts nothing without the keys, which only the activity can get. */
    private fun startVm() {
        val app = vmDroid
        val keys = app.handover.take() ?: return
        if (app.vm.state.value !is VmState.Off || app.imports.state.value.bytes != null) return keys.clear()
        // From a run that has only just ended.
        closeEndpoint()
        val newEndpoint = Endpoint(app, app.vm, app.settings)
        val started = app.vm.start(
            app.settings.current.value.vm, keys,
            onDiskOpened = if (keys.hasNewKey) ::storeKey else ({}),
        ) { main.post { ended(newEndpoint) } }
        if (!started) return newEndpoint.close()
        endpoint = newEndpoint
        app.endpoint.value = newEndpoint
        newEndpoint.start()
        holdLocks()
    }

    /** On the VM's thread. It only waits for a file to be renamed; a failure ends the start with its message. */
    private fun storeKey() = runBlocking { withTimeout(STORE_TIMEOUT_MS) { vmDroid.diskKeys.commit() } }

    private fun ended(ended: Endpoint) {
        // Another run may have begun meanwhile.
        if (endpoint !== ended) return
        closeEndpoint()
        stopIfLast()
    }

    private fun closeEndpoint() {
        val old = endpoint ?: return
        endpoint = null
        vmDroid.endpoint.value = null
        watcher?.cancel()
        watcher = null
        old.close()
    }

    /** Unless another start is waiting to be delivered, which must find the service in the foreground. */
    private fun stopIfLast() {
        stopSelf(lastStartId)
    }

    @android.annotation.SuppressLint("WakelockTimeout") // held for as long as the user runs the VM
    private fun holdLocks() {
        if (!wakeLock.isHeld) wakeLock.acquire()
        if (!wifiLock.isHeld) wifiLock.acquire()
    }

    /** Keeps the notification to who is connected, see [Wording.notification]. */
    private fun showBrowser() {
        val sessions = endpoint?.sessions ?: return
        watcher?.cancel()
        watcher = scope.launch {
            combine(sessions.current, vmDroid.settings.current, vmDroid.inFront) { session, settings, inFront ->
                Wording.notification(session?.takeIf { it.connected }?.summary, settings.keepScreenOn, inFront)
            }.distinctUntilChanged().collect { text ->
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(text))
            }
        }
    }

    override fun onDestroy() {
        closeEndpoint()
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        if (wifiLock.isHeld) wifiLock.release()
        super.onDestroy()
    }

    private fun notification(text: String?): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("vm", "Running Linux", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(this, 1, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(this, R.drawable.ic_notification)
        return Notification.Builder(this, "vm")
            .setSmallIcon(icon)
            .setContentTitle("Linux is running")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(icon, "Shut down", stop).build())
            .build()
    }

    companion object {
        private const val ACTION_STOP = "stop"
        private const val NOTIFICATION = 1
        private const val STORE_TIMEOUT_MS = 10_000L

        private fun intent(context: Context, action: String?) = Intent(context, VmService::class.java).setAction(action)

        /** The keys must wait in the app's [StartHandover]. */
        fun start(context: Context) {
            context.startForegroundService(intent(context, null))
        }
    }
}
