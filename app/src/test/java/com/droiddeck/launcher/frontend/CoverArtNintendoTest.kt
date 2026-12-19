package com.droiddeck.launcher.frontend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URLDecoder

@RunWith(RobolectricTestRunner::class)
class CoverArtNintendoTest {
    private val answer = """
        {"response":{"numFound":2,"docs":[
          {"title":"The Legend of Zelda: Tears of the Kingdom – Nintendo Switch 2 Edition","image_url_sq_s":"https://www.nintendo.com/eu/totk.jpg"},
          {"title":"The Legend of Zelda™: Ocarina of Time","image_url_sq_s":"https://www.nintendo.com/eu/oot.jpg"}
        ]}}
    """.trimIndent()

    @Test fun theReleaseWithTheSameNameIsPicked() {
        assertEquals("https://www.nintendo.com/eu/oot.jpg", CoverArt.nintendoMatch(answer, "The Legend of Zelda: Ocarina of Time"))
        assertNull(CoverArt.nintendoMatch(answer, "The Legend of Zelda: Majora's Mask"))
        assertNull(CoverArt.nintendoMatch("""{"response":{"docs":[]}}""", "Anything"))
    }

    @Test fun theSearchIsForTheGamesPlatform() {
        val switch2 = URLDecoder.decode(CoverArt.nintendoQuery("switch2", "The Legend of Zelda: Ocarina of Time")!!, "UTF-8")
        assertTrue(switch2, switch2.contains("q=The Legend of Zelda Ocarina of Time&"))
        assertTrue(switch2, switch2.contains("system_type:nintendoswitch2&"))
        val switch = URLDecoder.decode(CoverArt.nintendoQuery("switch", "Super Mario Odyssey")!!, "UTF-8")
        assertTrue(switch, switch.contains("system_type:nintendoswitch_*&"))
        assertNull(CoverArt.nintendoQuery("switch", "0100000000010000"))
        assertNull(CoverArt.nintendoQuery("switch", "™"))
    }
}
