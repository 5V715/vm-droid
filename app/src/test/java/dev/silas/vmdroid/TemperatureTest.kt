package dev.silas.vmdroid

import dev.silas.vmdroid.vm.Temperature
import org.junit.Assert.assertEquals
import org.junit.Test

class TemperatureTest {
    private val log = mutableListOf<String>()
    private val temperature = Temperature(log::add)

    @Test
    fun everyStatusOfAndroidHasItsName() {
        (0..6).forEach(temperature::changed)
        val names = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
        assertEquals(names.map { "Phone temperature: $it" }, log)
    }

    @Test
    fun aStatusThatIsNotKnownIsGivenByItsNumber() {
        temperature.changed(7)
        temperature.changed(-1)
        assertEquals(listOf("Phone temperature: 7", "Phone temperature: -1"), log)
    }

    /** Android tells a new listener the present status, which was read just before. */
    @Test
    fun theSameStatusIsNotRepeated() {
        for (status in listOf(0, 0, 2, 2, 0)) temperature.changed(status)
        assertEquals(listOf("Phone temperature: none", "Phone temperature: moderate", "Phone temperature: none"), log)
    }

    /** A call that was on its way when the listener was removed. */
    @Test
    fun nothingIsSaidAfterTheRun() {
        temperature.changed(1)
        temperature.end()
        temperature.changed(3)
        assertEquals(listOf("Phone temperature: light"), log)
    }
}
