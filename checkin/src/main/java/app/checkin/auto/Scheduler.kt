package app.checkin.auto

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.checkin.MainActivity
import app.checkin.data.Plan
import app.checkin.data.Store
import java.time.LocalDateTime
import java.time.ZoneId

/** Keeps exactly one alarm set: the next moment [Plan] wants to look at the clock again. */
object Scheduler {
    fun scheduleNext(context: Context) {
        val app = context.applicationContext
        val store = Store.get(app)
        val cfg = store.state.value.config
        val next = Plan.nextAlarm(LocalDateTime.now(), cfg, store.today())
        val am = app.getSystemService(AlarmManager::class.java)
        val fire = PendingIntent.getBroadcast(app, 0, Intent(app, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.cancel(fire)
        val at = next?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        store.update { it.copy(nextAlarmAt = at) }
        if (next == null || at == null) return

        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        val isDeadline = next.toLocalTime() == Plan.deadline(next.toLocalDate(), cfg).toLocalTime()
        when {
            !exact -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
            // the deadline must not slip, even in deep sleep: an alarm-clock alarm is never delayed
            isDeadline -> am.setAlarmClock(AlarmManager.AlarmClockInfo(at, PendingIntent.getActivity(app, 2,
                Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)), fire)
            else -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            CheckInService.start(context, manual = false)
        } catch (e: Exception) {
            // Android refused to start the background run: don't fail silently
            Store.get(context).log("Android blocked the background run: ${e.javaClass.simpleName}")
            Notifier.problem(context, "Check-in couldn't run", "Android blocked the app in the background. Tap to check in yourself.")
            Scheduler.scheduleNext(context)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Scheduler.scheduleNext(context)
}
