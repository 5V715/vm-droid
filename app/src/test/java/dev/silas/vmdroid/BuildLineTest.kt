package dev.silas.vmdroid

import dev.silas.vmdroid.vm.buildLine
import org.junit.Assert.assertEquals
import org.junit.Test

class BuildLineTest {
    @Test
    fun itNamesVersionCommitAndType() {
        assertEquals("VM Droid 0.1.0 (6b47c33), release", buildLine("0.1.0", "6b47c33", "release"))
        assertEquals("VM Droid 0.2.0 (0123abc), debug", buildLine("0.2.0", "0123abc", "debug"))
    }

    @Test
    fun aBuildWithoutACommitSaysSo() {
        assertEquals("VM Droid 0.1.0 (unknown), debug", buildLine("0.1.0", "unknown", "debug"))
    }

    @Test
    fun aBuildWithChangesThatAreNotCommittedKeepsThePlus() {
        assertEquals("VM Droid 0.1.0 (6b47c33+), debug", buildLine("0.1.0", "6b47c33+", "debug"))
    }
}
