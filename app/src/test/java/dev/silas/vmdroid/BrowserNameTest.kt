package dev.silas.vmdroid

import dev.silas.vmdroid.web.browserName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserNameTest {
    private val webkit = "AppleWebKit/537.36 (KHTML, like Gecko)"
    private val windows = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"
    private val mac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)"
    private val android = "Mozilla/5.0 (Linux; Android 16; Pixel 9a)"
    private val iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko)"

    @Test
    fun browserAndSystemAreRecognized() {
        for ((agent, name) in listOf(
            "$windows $webkit Chrome/140.0.0.0 Safari/537.36" to "Chrome on Windows",
            "$windows $webkit Chrome/140.0.0.0 Safari/537.36 Edg/140.0.0.0" to "Edge on Windows",
            "$mac $webkit Chrome/140.0.0.0 Safari/537.36 OPR/120.0.0.0" to "Opera on macOS",
            "$mac AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15" to "Safari on macOS",
            "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0" to "Firefox on Linux",
            "Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) $webkit Chrome/140.0.0.0 Safari/537.36" to "Chrome on ChromeOS",
            "$android $webkit Chrome/140.0.0.0 Mobile Safari/537.36" to "Chrome on Android",
            "$android $webkit SamsungBrowser/28.0 Chrome/130.0.0.0 Mobile Safari/537.36" to "Samsung Internet on Android",
            "$android $webkit Chrome/140.0.0.0 Mobile Safari/537.36 EdgA/140.0.0.0" to "Edge on Android",
            "Mozilla/5.0 (Android 16; Mobile; rv:140.0) Gecko/140.0 Firefox/140.0" to "Firefox on Android",
            "$iphone Version/18.5 Mobile/15E148 Safari/604.1" to "Safari on iOS",
            "$iphone CriOS/140.0.0.0 Mobile/15E148 Safari/604.1" to "Chrome on iOS",
            "$iphone FxiOS/140.0 Mobile/15E148 Safari/605.1.15" to "Firefox on iOS",
            "$iphone Version/18.0 EdgiOS/140.0.0.0 Mobile/15E148 Safari/604.1" to "Edge on iOS",
            iphone.replace("iPhone; CPU iPhone OS", "iPad; CPU OS") + " Version/18.5 Mobile/15E148 Safari/604.1" to "Safari on iPadOS",
        )) assertEquals(agent, name, browserName(agent))
    }

    @Test
    fun whatIsNotKnownIsSaidSo() {
        assertEquals("Browser on unknown system", browserName(null))
        assertEquals("Browser on unknown system", browserName("curl/8.5"))
        assertEquals("Browser on Linux", browserName("Something (X11; Linux)"))
        assertEquals("Firefox on unknown system", browserName("Firefox/140.0"))
    }

    @Test
    fun nothingOfTheTextItselfIsShown() {
        val name = browserName("é\r\n\u0000<b>Firefox/1 Windows " + "x".repeat(5_000))
        assertEquals("Firefox on Windows", name)
        assertTrue(name.length <= 80 && name.all { it in ' '..'~' })
    }
}
