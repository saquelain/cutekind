package app.checkin.auto

import android.app.AlarmManager
import android.content.Context
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.location.LocationManagerCompat

/** The phone's state at the start of a run, in words: what can stop a background check-in. */
object Phone {
    fun locationOn(context: Context): Boolean =
        context.getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } ?: false

    fun network(context: Context): String {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return "none"
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "other"
        }
        val works = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return if (works) kind else "$kind (no internet)"
    }

    fun describe(context: Context): List<String> {
        val pm = context.getSystemService(PowerManager::class.java)
        val am = context.getSystemService(AlarmManager::class.java)
        fun yn(b: Boolean) = if (b) "yes" else "NO"
        return listOf(
            "Phone: Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}; screen ${if (pm.isInteractive) "on" else "off"}; " +
                "deep sleep ${if (pm.isDeviceIdleMode) "on" else "off"}; battery saver ${if (pm.isPowerSaveMode) "on" else "off"}; " +
                "network: ${network(context)}",
            "App: battery unrestricted ${yn(pm.isIgnoringBatteryOptimizations(context.packageName))}; " +
                "location on ${yn(locationOn(context))}; location allowed ${yn(Locator.allowed(context))}; " +
                "all the time ${yn(Locator.allowedInBackground(context))}; " +
                "exact alarms ${yn(Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())}; " +
                "notifications ${yn(NotificationManagerCompat.from(context).areNotificationsEnabled())}",
        )
    }
}
