package app.checkin.auto

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import app.checkin.MainActivity
import app.checkin.R

object Notifier {
    private const val DONE = "checked-in"
    private const val PROBLEM = "needs-you"
    private const val WORKING = "working"
    private const val ID_DONE = 1
    private const val ID_PROBLEM = 2
    const val ID_WORKING = 3
    private const val ID_OTP = 4
    private const val ID_WARN = 5
    const val OTP_KEY = "otp"

    private fun channels(context: Context): NotificationManager {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(DONE, "Checked in", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Tells you when the app has checked you in on Razorpay"
        })
        nm.createNotificationChannel(NotificationChannel(PROBLEM, "Needs you", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "The app could not check you in and you should do it yourself"
        })
        nm.createNotificationChannel(NotificationChannel(WORKING, "Checking in", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown for the minute or so while a check-in runs"
            setShowBadge(false)
        })
        return nm
    }

    private fun open(context: Context, browser: Boolean) = PendingIntent.getActivity(
        context, if (browser) 1 else 0,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_RAZORPAY, browser)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun working(context: Context, text: String): Notification {
        channels(context)
        return NotificationCompat.Builder(context, WORKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Checking you in")
            .setContentText(text)
            .setContentIntent(open(context, false))
            .setOngoing(true).setSilent(true)
            .setProgress(0, 0, true)
            .build()
    }

    fun updateWorking(context: Context, text: String) {
        if (allowed(context)) channels(context).notify(ID_WORKING, working(context, text))
    }

    fun checkedIn(context: Context, title: String, text: String) {
        if (!allowed(context)) return
        val nm = channels(context)
        nm.cancel(ID_PROBLEM)
        nm.notify(ID_DONE, NotificationCompat.Builder(context, DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(open(context, false)).setAutoCancel(true)
            .build())
    }

    /** "Razorpay wants the OTP": a notification with a reply box, so the code can be typed without opening anything. */
    fun askOtp(context: Context) {
        if (!allowed(context)) return
        val reply = PendingIntent.getBroadcast(
            context, 3, Intent(context, OtpReplyReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val action = NotificationCompat.Action.Builder(0, "Enter OTP", reply)
            .addRemoteInput(RemoteInput.Builder(OTP_KEY).setLabel("6-digit OTP from Razorpay's email").build())
            .setAllowGeneratedReplies(false)
            .build()
        channels(context).notify(ID_OTP, NotificationCompat.Builder(context, PROBLEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Razorpay wants the OTP")
            .setContentText("Check your email and type the code here")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setTimeoutAfter(240_000)
            .addAction(action)
            .build())
    }

    fun clearProblem(context: Context) = channels(context).cancel(ID_PROBLEM)

    fun cancelOtp(context: Context) = channels(context).cancel(ID_OTP)

    /** Something you should fix before the app can do its job (opens the app, not Razorpay). */
    fun warn(context: Context, title: String, text: String) {
        if (!allowed(context)) return
        channels(context).notify(ID_WARN, NotificationCompat.Builder(context, PROBLEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(context, false)).setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build())
    }

    fun problem(context: Context, title: String, text: String) {
        if (!allowed(context)) return
        channels(context).notify(ID_PROBLEM, NotificationCompat.Builder(context, PROBLEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open(context, true)).setAutoCancel(true)
            .addAction(0, "Check in now", open(context, true))
            .setOnlyAlertOnce(true)
            .build())
    }
}
