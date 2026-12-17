package kelompok.satu.kopiinggil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class AesCryptoTest {
    private val key = AesCrypto.keyFrom(java.util.Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }))
    private val otherKey = AesCrypto.keyFrom(java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 7 }))

    @Test
    fun roundTrip() {
        val plain = "Less sugar, es dipisah ☕"
        val enc = AesCrypto.encrypt(plain, key)
        assertTrue(enc.startsWith(AesCrypto.PREFIX))
        assertTrue(!enc.contains("sugar"))
        assertEquals(plain, AesCrypto.decrypt(enc, key))
    }

    @Test
    fun randomIvMakesDifferentCiphertext() {
        assertNotEquals(AesCrypto.encrypt("sama", key), AesCrypto.encrypt("sama", key))
    }

    @Test
    fun plainLegacyNotePassesThrough() {
        assertEquals("less ice", AesCrypto.decrypt("less ice", key))
    }

    @Test(expected = AEADBadTagException::class)
    fun wrongKeyIsRejected() {
        AesCrypto.decrypt(AesCrypto.encrypt("rahasia", key), otherKey)
    }

    @Test
    fun maxLengthNoteFitsServerLimit() {
        // EditText catatan dibatasi 120 karakter; create-payment memotong di 1000.
        assertTrue(AesCrypto.encrypt("😀".repeat(120), key).length <= 1000)
    }
}

@kotlinx.serialization.Serializable
private data class NoteDto(
    @kotlinx.serialization.Serializable(with = EncryptedNoteSerializer::class) val note: String? = null,
)

class EncryptedNoteSerializerTest {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    @Test
    fun encryptsOnSendAndDecryptsOnRead() {
        val sent = json.encodeToString(NoteDto.serializer(), NoteDto("tanpa gula"))
        assertTrue(sent.contains(AesCrypto.PREFIX))
        assertTrue(!sent.contains("tanpa gula"))
        assertEquals("tanpa gula", json.decodeFromString(NoteDto.serializer(), sent).note)
        // Cetak contoh untuk uji silang dekripsi admin web (WebCrypto)
        println("SAMPLE_CIPHERTEXT=" + AesCrypto.encrypt("Catatan uji: es dipisah ☕"))
    }

    @Test
    fun nullAndLegacyPlainNotes() {
        assertEquals(null, json.decodeFromString(NoteDto.serializer(), """{"note":null}""").note)
        assertEquals("less ice", json.decodeFromString(NoteDto.serializer(), """{"note":"less ice"}""").note)
    }
}

class EncryptedPersonalSerializerTest {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    // Bentuk respons get_order_receipt: nama & WA terenkripsi oleh Edge Function, didekripsi saat dibaca.
    @Test
    fun receiptDecryptsCustomerData() {
        val name = AesCrypto.encrypt("Samid")
        val phone = AesCrypto.encrypt("+6287736117128")
        val receipt = json.decodeFromString(
            OrderReceipt.serializer(),
            """{"order_id":"o1","public_id":"NG-1","table_label":"Meja 1","status":"PAID","total_rp":1,"subtotal_rp":1,
               "tax_rp":0,"service_charge_rp":0,"customer_name":"$name","phone_e164":"$phone","items":[]}""",
        )
        assertEquals("Samid", receipt.customerName)
        assertEquals("+6287736117128", receipt.phoneE164)
    }

    @Test
    fun legacyPlainCustomerDataStillReadable() {
        val receipt = json.decodeFromString(
            OrderReceipt.serializer(),
            """{"order_id":"o1","public_id":"NG-1","table_label":"Meja 1","status":"PAID","total_rp":1,"subtotal_rp":1,
               "tax_rp":0,"service_charge_rp":0,"customer_name":"Budi","phone_e164":"+628123456789","items":[]}""",
        )
        assertEquals("Budi", receipt.customerName)
        assertEquals("+628123456789", receipt.phoneE164)
    }
}
