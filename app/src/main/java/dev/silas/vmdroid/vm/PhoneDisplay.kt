package dev.silas.vmdroid.vm

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display

/**
 * The state of the phone's default display. Needs no permission. Changes come on the main thread.
 *
 * Only "on" counts as on: the always-on display is dozing, not on.
 */
class PhoneDisplay(context: Context) : ScreenSensor {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private var listener: DisplayManager.DisplayListener? = null

    override val status: Boolean
        get() = checkNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY)).state == Display.STATE_ON

    override fun listen(onChange: (Boolean) -> Unit) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) runCatching { status }.onSuccess(onChange)
            }
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        this.listener = listener
    }

    override fun stopListening() {
        listener?.let(displays::unregisterDisplayListener)
        listener = null
    }
}
