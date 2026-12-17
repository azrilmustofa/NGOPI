package kelompok.satu.kopiinggil

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Enkripsi AES-256-GCM untuk data penting transaksi (catatan pesanan / order_item.note).
// Format teks tersimpan: "enc:v1:" + Base64(IV 12 byte + ciphertext + tag 16 byte).
// Kunci 32 byte (Base64) dibaca dari local.properties "aes.key" lewat BuildConfig; admin web memakai kunci yang sama.
object AesCrypto {
    const val PREFIX = "enc:v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    private val key: SecretKeySpec by lazy { keyFrom(BuildConfig.AES_KEY) }

    internal fun keyFrom(base64Key: String): SecretKeySpec {
        val bytes = decodeBase64(base64Key.trim())
        require(bytes.size == 32) { "aes.key harus 32 byte (Base64) di local.properties" }
        return SecretKeySpec(bytes, "AES")
    }

    fun isEncrypted(text: String?): Boolean = text?.startsWith(PREFIX) == true

    fun encrypt(plain: String): String = encrypt(plain, key)

    fun decrypt(stored: String): String = decrypt(stored, key)

    internal fun encrypt(plain: String, key: SecretKeySpec): String {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + encodeBase64(iv + sealed)
    }

    // Data lama (belum terenkripsi) dikembalikan apa adanya.
    internal fun decrypt(stored: String, key: SecretKeySpec): String {
        if (!isEncrypted(stored)) return stored
        val bytes = decodeBase64(stored.removePrefix(PREFIX))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    // Untuk tampilan: jika kunci salah / data rusak, jangan bikin crash.
    fun decryptOrPlaceholder(stored: String?, placeholder: String = "(catatan terenkripsi)"): String? = stored?.let {
        try {
            decrypt(it)
        } catch (e: Exception) {
            android.util.Log.w("AesCrypto", "Gagal mendekripsi data", e)
            placeholder
        }
    }

    // java.util.Base64 tersedia di JVM (unit test) dan Android 26+; android.util.Base64 tidak jalan di unit test JVM.
    private fun encodeBase64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)
    private fun decodeBase64(text: String): ByteArray = java.util.Base64.getDecoder().decode(text)
}

// Data pribadi pelanggan (nama & WhatsApp di private_customer) dienkripsi Edge Function create-payment
// dengan kunci & format yang sama; field-nya didekripsi saat dibaca. Data lama yang belum terenkripsi tetap tampil.
object EncryptedPersonalSerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("EncryptedPersonal", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String =
        AesCrypto.decryptOrPlaceholder(decoder.decodeString(), "(data terenkripsi)").orEmpty()
    // Tidak pernah dikirim balik ke server dalam bentuk objek ini; tulis apa adanya.
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

// Dipasang pada field "note" item pesanan: saat data dibaca dari Supabase, catatan langsung didekripsi.
object EncryptedNoteSerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("EncryptedNote", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String = AesCrypto.decryptOrPlaceholder(decoder.decodeString()).orEmpty()
    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(if (value.isBlank() || AesCrypto.isEncrypted(value)) value else AesCrypto.encrypt(value))
    }
}
