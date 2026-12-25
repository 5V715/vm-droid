package dev.silas.vmdroid.vm

/** Where the phone's temperature comes from: Android's PowerManager. Its status is a `THERMAL_STATUS_…` number. */
interface Thermometer : Watched<Int>

private val TEMPERATURES = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")

/** The lines in the log about how warm the phone is. */
class Temperature(log: (String) -> Unit) :
    PhoneReport<Int>("Phone temperature", { TEMPERATURES.getOrNull(it) ?: it.toString() }, log)
