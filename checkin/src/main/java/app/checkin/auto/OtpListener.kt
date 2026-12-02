package app.checkin.auto

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import app.checkin.data.Otp
import app.checkin.data.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Razorpay emails the login OTP. Gmail's notification for that email carries the first lines of
 * the message, which include the code, so reading notifications is enough: no Google sign-in.
 * SMS notifications work the same way if Razorpay ever texts the code instead.
 */
class OtpListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val e = sbn.notification?.extras ?: return
        val parts = listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUB_TEXT, Notification.EXTRA_SUMMARY_TEXT, Notification.EXTRA_INFO_TEXT,
        ).mapNotNull { e.getCharSequence(it)?.toString() } +
            e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().map { it.toString() }
        val code = Otp.extract(parts.joinToString("\n")) ?: return
        OtpBox.offer(code)
        Store.get(this).update { it.copy(lastOtpAt = System.currentTimeMillis()) }
    }

    companion object {
        fun enabled(context: Context) =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        fun component(context: Context) = ComponentName(context, OtpListener::class.java)
    }
}

/** The latest OTP seen, with when it arrived. */
object OtpBox {
    private val latest = MutableStateFlow<Pair<String, Long>?>(null)

    fun offer(code: String) { latest.value = code to System.currentTimeMillis() }

    /** Waits for a code that arrived at or after [sinceMillis]. */
    suspend fun await(sinceMillis: Long, timeoutMillis: Long): String? = withTimeoutOrNull(timeoutMillis) {
        latest.first { it != null && it.second >= sinceMillis }!!.first
    }
}
