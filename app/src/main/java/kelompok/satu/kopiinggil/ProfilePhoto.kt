package kelompok.satu.kopiinggil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream

// Foto profil disimpan di Supabase Storage: bucket publik "avatars", path "<uid>/avatar.jpg".
// URL publiknya disimpan di user metadata "avatar_url" (dengan ?v= agar cache gambar diperbarui).
object ProfilePhoto {
    const val BUCKET = "avatars"
    private const val MAX_SIZE_PX = 512

    fun avatarUrl(metadata: JsonObject?): String? =
        metadata?.get("avatar_url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    // Kecilkan & kompres gambar di thread background, unggah ke Storage, lalu simpan URL ke akun.
    suspend fun upload(context: Context, uri: Uri): String {
        val uid = supabase.auth.currentUserOrNull()?.id ?: error("auth session missing")
        val bytes = withContext(Dispatchers.Default) { compress(context, uri) }
        val path = "$uid/avatar.jpg"
        val bucket = supabase.storage.from(BUCKET)
        withContext(Dispatchers.IO) {
            bucket.upload(path, bytes) {
                upsert = true
                contentType = ContentType.Image.JPEG
            }
        }
        val url = "${bucket.publicUrl(path)}?v=${System.currentTimeMillis()}"
        supabase.auth.updateUser {
            data = buildJsonObject { put("avatar_url", url) }
        }
        return url
    }

    private fun compress(context: Context, uri: Uri): ByteArray {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val scale = MAX_SIZE_PX.toFloat() / maxOf(w, h)
            if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
        }
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }
}
