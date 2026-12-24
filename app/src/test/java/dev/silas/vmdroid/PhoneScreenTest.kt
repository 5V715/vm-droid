package dev.silas.vmdroid

import dev.silas.vmdroid.vm.PhoneScreen
import dev.silas.vmdroid.vm.ScreenSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneScreenTest {
    private val lines = mutableListOf<String>()

    private class Sensor(override var status: Boolean) : ScreenSensor {
        var listener: ((Boolean) -> Unit)? = null
        override fun listen(onChange: (Boolean) -> Unit) {
            listener = onChange
        }
        override fun stopListening() {
            listener = null
        }
    }

    @Test
    fun `says the state at the start and every change while the VM runs`() {
        val sensor = Sensor(true)
        var late: ((Boolean) -> Unit)? = null
        val result = PhoneScreen { lines += it }.during(sensor) {
            late = sensor.listener
            // Android reports other changes of the display too.
            for (on in listOf(true, false, false, true)) sensor.listener!!.invoke(on)
            "ended"
        }
        late!!.invoke(false)
        assertEquals("ended", result)
        assertNull(sensor.listener)
        assertEquals(listOf("Phone screen: on", "Phone screen: off", "Phone screen: on"), lines)
    }

    @Test
    fun `a state that cannot be read does not keep the VM from running`() {
        val sensor = object : ScreenSensor {
            override val status: Boolean get() = throw IllegalStateException()
            override fun listen(onChange: (Boolean) -> Unit) = Unit
            override fun stopListening() = Unit
        }
        assertEquals(1, PhoneScreen { lines += it }.during(sensor) { 1 })
        assertEquals(listOf("Phone screen: not available"), lines)
    }
}
