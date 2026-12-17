package kelompok.satu.kopiinggil

import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.launch

// Chat "Barista AI": LLM Gemini merekomendasikan menu berdasarkan daftar menu asli dari Supabase.
class AiBaristaActivity : AppCompatActivity() {

    private lateinit var chatContainer: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var etMessage: EditText
    private lateinit var btnSend: View
    private val history = mutableListOf<GeminiClient.Turn>()
    private var menuContext: String = ""
    private var typingView: View? = null
    private var sending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ai_barista)
        applyEdgeToEdge(R.id.main)

        chatContainer = findViewById(R.id.chatContainer)
        scroll = findViewById(R.id.chatScroll)
        etMessage = findViewById(R.id.etAiMessage)
        btnSend = findViewById(R.id.btnAiSend)
        findViewById<View>(R.id.btnAiBack).setOnClickListener { finish() }

        btnSend.setOnClickListener { send(etMessage.text.toString()) }
        etMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                send(etMessage.text.toString()); true
            } else false
        }
        listOf(R.id.chipSuggest1, R.id.chipSuggest2, R.id.chipSuggest3).forEach { id ->
            findViewById<TextView>(id).setOnClickListener { v -> send((v as TextView).text.toString()) }
        }

        addBubble(getString(R.string.ai_greeting), fromUser = false)
        if (!GeminiClient.isConfigured) addBubble(getString(R.string.ai_no_key), fromUser = false)
        loadMenu()
    }

    // Menu diambil dari Supabase supaya AI hanya merekomendasikan menu yang benar-benar ada.
    private fun loadMenu() {
        lifecycleScope.launch {
            menuContext = try {
                val menu = supabase.from("menu_item").select().decodeList<DataBarang>().filter { it.isActive }
                buildMenuContext(menu)
            } catch (e: Exception) {
                Log.w(TAG, "Menu gagal dimuat", e)
                addBubble(getString(R.string.ai_menu_failed), fromUser = false)
                ""
            }
        }
    }

    private fun send(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || sending) return
        if (!GeminiClient.isConfigured) {
            addBubble(getString(R.string.ai_no_key), fromUser = false)
            return
        }
        etMessage.setText("")
        addBubble(text, fromUser = true)
        history += GeminiClient.Turn(fromUser = true, text = text)
        setSending(true)

        lifecycleScope.launch {
            try {
                val reply = GeminiClient.chat(systemPrompt(), history.takeLast(MAX_TURNS))
                history += GeminiClient.Turn(fromUser = false, text = reply)
                removeTyping()
                addBubble(reply, fromUser = false)
            } catch (e: Exception) {
                Log.w(TAG, "Gemini gagal", e)
                // Pertanyaan yang gagal dibuang dari riwayat agar giliran user/model tetap berselang-seling.
                history.removeAt(history.lastIndex)
                removeTyping()
                addBubble(getString(R.string.ai_error), fromUser = false)
            } finally {
                setSending(false)
            }
        }
    }

    private fun systemPrompt() = """
        Kamu adalah "Barista AI" di kafe NGOPI (Kopi Inggil). Jawab dalam Bahasa Indonesia yang ramah, singkat (maksimal 5 kalimat atau 4 poin).
        Tugasmu membantu pelanggan memilih menu. Hanya rekomendasikan menu dari daftar di bawah, sebutkan nama persis dan harganya (format Rp).
        Jangan rekomendasikan menu yang ditandai HABIS. Jika pertanyaan di luar urusan kafe/menu, arahkan kembali dengan sopan.
        Jangan memakai format Markdown tebal; boleh memakai poin dengan tanda "-".
        Pelanggan memesan lewat aplikasi: pilih menu di tab Menu lalu tambahkan ke keranjang.

        DAFTAR MENU:
        ${menuContext.ifBlank { "(daftar menu belum tersedia)" }}
    """.trimIndent()

    private fun setSending(value: Boolean) {
        sending = value
        btnSend.isEnabled = !value
        btnSend.alpha = if (value) 0.5f else 1f
        if (value) typingView = addBubble(getString(R.string.ai_typing), fromUser = false, typing = true)
    }

    private fun removeTyping() {
        typingView?.let(chatContainer::removeView)
        typingView = null
    }

    private fun addBubble(text: String, fromUser: Boolean, typing: Boolean = false): View {
        val density = resources.displayMetrics.density
        val bubble = TextView(this).apply {
            this.text = text
            textSize = 14f
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(!typing)
            val pad = (12 * density).toInt()
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
            setBackgroundResource(if (fromUser) R.drawable.bg_chat_user else R.drawable.bg_chat_ai)
            setTextColor(ContextCompat.getColor(context, if (fromUser) R.color.ngopi_surface else R.color.ngopi_ink))
            if (typing) alpha = 0.7f
        }
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = (8 * density).toInt()
            if (fromUser) marginStart = (48 * density).toInt() else marginEnd = (48 * density).toInt()
        }
        chatContainer.addView(bubble, params)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return bubble
    }

    companion object {
        private const val TAG = "AiBarista"
        private const val MAX_TURNS = 12

        internal fun buildMenuContext(menu: List<DataBarang>): String = menu
            .sortedWith(compareBy({ it.categoryId }, { it.nama }))
            .joinToString("\n") { item ->
                val status = if (item.isAvailable) "" else " [HABIS]"
                val desc = item.deskripsi.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                "- ${item.nama} (${item.kategori.label}) Rp${"%,d".format(item.harga).replace(',', '.')}$status$desc"
            }
    }
}
