package kelompok.satu.kopiinggil

import android.util.Log
import com.google.firebase.inappmessaging.FirebaseInAppMessaging
import com.google.firebase.installations.FirebaseInstallations

// Firebase In-App Messaging: pesan/pop-up promo dibuat dari Firebase Console (Messaging → In-App),
// tidak perlu update aplikasi. Library menampilkan pesan otomatis saat pemicunya terjadi.
object InAppMessages {
    private const val TAG = "InAppMessaging"

    // Event pemicu kampanye. Pilih event ini di Console: Scheduling → Trigger → "buka_menu".
    const val EVENT_OPEN_MENU = "buka_menu"

    // Installation ID dicetak ke Logcat untuk fitur "Test on device" di Firebase Console.
    fun logInstallationId() {
        FirebaseInstallations.getInstance().id.addOnSuccessListener { id ->
            Log.i(TAG, "Installation ID untuk Test on device: $id")
        }
    }

    fun trigger(event: String) {
        FirebaseInAppMessaging.getInstance().triggerEvent(event)
    }
}
