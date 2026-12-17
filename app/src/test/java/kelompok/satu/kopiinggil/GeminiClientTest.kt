package kelompok.satu.kopiinggil

import org.junit.Assert.assertEquals
import org.junit.Test

class GeminiClientTest {
    @Test
    fun cleansMarkdown() {
        assertEquals(
            "Coba Kopi Susu, rasanya creamy!\n• Americano Rp15.000",
            GeminiClient.cleanMarkdown("Coba **Kopi Susu**, rasanya *creamy*!\n* Americano Rp15.000"),
        )
    }

    @Test
    fun skipsThoughtParts() {
        val json = """{"candidates":[{"content":{"parts":[{"text":"mikir","thought":true},{"text":"Jawaban"}]}}]}"""
        assertEquals("Jawaban", GeminiClient.parseReply(json))
    }
}
