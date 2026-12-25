package dev.silas.vmdroid.vm

import android.content.Context
import android.os.PowerManager

/** Android's thermal status. Needs no permission. Changes come on the main thread. */
class PhoneThermometer(context: Context) : Thermometer {
    private val power = context.getSystemService(PowerManager::class.java)
    private var listener: PowerManager.OnThermalStatusChangedListener? = null

    override val status: Int get() = power.currentThermalStatus

    override fun listen(onChange: (Int) -> Unit) {
        val listener = PowerManager.OnThermalStatusChangedListener(onChange)
        power.addThermalStatusListener(listener)
        this.listener = listener
    }

    override fun stopListening() {
        listener?.let(power::removeThermalStatusListener)
        listener = null
    }
}
