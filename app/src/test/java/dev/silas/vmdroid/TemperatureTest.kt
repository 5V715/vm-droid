package dev.silas.vmdroid

import dev.silas.vmdroid.vm.Temperature
import dev.silas.vmdroid.vm.Thermometer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    /** Android refuses to remove a listener that it does not have. */
    private class Phone(val broken: Set<String> = emptySet()) : Thermometer {
        var listener: ((Int) -> Unit)? = null
        private fun check(what: String) = check(what !in broken) { "$what\nis broken" }

        override val status: Int get() = 1.also { check("status") }
        override fun listen(onChange: (Int) -> Unit) {
            check("listen")
            listener = onChange
        }

        override fun stopListening() {
            check("stop")
            requireNotNull(listener) { "Listener was not added" }
            listener = null
        }
    }

    @Test
    fun changesAreSaidWhileTheVmRuns() {
        val phone = Phone()
        val result = temperature.during(phone) {
            val listener = phone.listener!!
            listener(1)
            listener(2)
            listener
        }
        assertNull("the listener is removed", phone.listener)
        result(3)
        assertEquals(listOf("Phone temperature: light", "Phone temperature: moderate"), log)
    }

    @Test
    fun aPhoneThatDoesNotSayStillRunsTheVm() {
        assertEquals("ran", temperature.during(Phone(setOf("status"))) { "ran" })
        assertEquals(listOf("Phone temperature: not available"), log)
    }

    @Test
    fun aPhoneThatTakesNoListenerStillRunsTheVm() {
        assertEquals("ran", temperature.during(Phone(setOf("listen"))) { "ran" })
        assertEquals(listOf("Phone temperature: light", "Phone temperature: not available"), log)
    }

    @Test
    fun aListenerThatCannotBeRemovedDoesNotHideHowTheVmEnded() {
        assertEquals("ran", temperature.during(Phone(setOf("stop"))) { "ran" })
        val phone = Phone()
        val problem = assertThrows(IllegalStateException::class.java) { temperature.during(phone) { error("the VM") } }
        assertEquals("the VM", problem.message)
        assertNull(phone.listener)
    }
}
