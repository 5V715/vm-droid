package dev.silas.vmdroid.vm

/** Whether the phone's screen is on: Android's state of the default display. */
interface ScreenSensor : Watched<Boolean>

/** The lines in the log about the phone's screen, so that the frame rate can be compared with it. */
class PhoneScreen(log: (String) -> Unit) : PhoneReport<Boolean>("Phone screen", { if (it) "on" else "off" }, log)
