package app.checkin.auto

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.checkin.data.Act
import app.checkin.data.Plan
import app.checkin.data.Store
import app.checkin.data.Trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Woken by the alarm (or by "Check in now"). Decides what today needs, looks at the location if
 * that matters, runs the check-in in a WebView no one sees, tells the user, and sets the next alarm.
 * Runs as a foreground service only for as long as that takes (normally under a minute).
 */
class CheckInService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        val manual = intent?.getBooleanExtra(EXTRA_MANUAL, false) == true
        if (job?.isActive != true) {
            job = scope.launch {
                _running.value = true
                val store = Store.get(this@CheckInService)
                val trace = Trace(if (manual) "Check in now" else "Alarm")
                val planned = store.state.value.nextAlarmAt
                trace.add(
                    if (manual) "Started by hand"
                    else if (planned == null) "Woke up (no alarm was recorded)"
                    else "Woke up for the alarm set for ${Trace.time(planned)}, " +
                        "${(System.currentTimeMillis() - planned) / 1000} s late",
                )
                var result = "stopped early"
                try {
                    result = work(manual, trace)
                } catch (e: Exception) {
                    Log.e(TAG, "check-in run failed", e)
                    store.log("Something went wrong: ${e.message}")
                    trace.add("Crashed: ${e.javaClass.simpleName}: ${e.message}")
                    result = "crashed: ${e.javaClass.simpleName}"
                } finally {
                    _running.value = false
                    Scheduler.scheduleNext(applicationContext)
                    trace.add(store.state.value.nextAlarmAt?.let { "Next alarm: ${Trace.time(it)}" } ?: "No next alarm")
                    trace.finish(store, result)
                    ServiceCompat.stopForeground(this@CheckInService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val n = Notifier.working(this, "Getting ready")
        if (Build.VERSION.SDK_INT < 29) { startForeground(Notifier.ID_WORKING, n); return }
        val withLocation = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        try {
            // location type only counts when the app may use location in the background
            val type = if (Locator.allowed(this) && Locator.allowedInBackground(this)) withLocation
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            ServiceCompat.startForeground(this, Notifier.ID_WORKING, n, type)
        } catch (e: Exception) {
            ServiceCompat.startForeground(this, Notifier.ID_WORKING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }

    private suspend fun work(manual: Boolean, trace: Trace): String {
        val store = Store.get(this)
        val cfg = store.state.value.config
        Phone.describe(this).forEach(trace::add)
        if (manual) return checkIn("by hand", null, trace)

        val day = store.today()
        val act = Plan.action(LocalDateTime.now(), cfg, day)
        val start = Plan.start(java.time.LocalDate.now(), cfg).toLocalTime()
        val deadline = Plan.deadline(java.time.LocalDate.now(), cfg).toLocalTime()
        trace.add("Today: window ${hhmm(start)} to ${hhmm(deadline)}, " +
            (if (day.done) "already checked in at ${day.checkedInAt}, " else "") +
            "${day.failures} failed tries so far. Decided: ${act.name.lowercase().replace('_', ' ')}")
        if ((act == Act.CHECK_IF_NEAR || act == Act.CHECK_IN_ANYWAY) && !Phone.locationOn(this) && !day.locationWarned) {
            store.day { it.copy(locationWarned = true) }
            store.log("The phone's Location is off: told you to turn it on")
            trace.add("Phone's Location is off: sent a notification asking you to turn it on")
            Notifier.warn(this, "Turn on Location for check-in",
                "Your phone's Location is off, so the app can't tell when you reach the office, and Razorpay " +
                    "probably needs your location to record a check-in. Without it, the check-in at ${hhmm(deadline)} may not go through.")
        }
        return when (act) {
            Act.NONE -> "nothing to do"
            Act.CHECK_IF_NEAR -> {
                Notifier.updateWorking(this, "Looking for the office")
                val away = distanceFromOffice(trace)
                when {
                    away == null -> { store.log("Couldn't get your location. Will try again."); "no location" }
                    away <= cfg.radiusM -> checkIn("at the office", away, trace)
                    else -> {
                        store.log("${Plan.metres(away)} from the office, not checking in yet")
                        "not near the office (${Plan.metres(away)})"
                    }
                }
            }
            Act.CHECK_IN_ANYWAY -> {
                store.day { it.copy(deadlineTries = it.deadlineTries + 1) }
                val away = distanceFromOffice(trace)
                checkIn(if (away != null && away <= cfg.radiusM) "at the office" else "at the deadline", away, trace)
            }
            Act.REMIND -> {
                store.day { it.copy(reminded = true) }
                store.log("Deadline passed: reminded you to check in")
                Notifier.problem(this, "You haven't checked in yet", "It's past ${hhmm(deadline)}. Tap to check in on Razorpay.")
                "reminded you"
            }
        }
    }

    private suspend fun distanceFromOffice(trace: Trace): Double? {
        val cfg = Store.get(this).state.value.config
        val lat = cfg.officeLat ?: return null.also { trace.add("Office location isn't set") }
        val lng = cfg.officeLng ?: return null
        val asked = System.currentTimeMillis()
        val here = Locator.current(this)
        if (here == null) {
            trace.add("Location: none after ${(System.currentTimeMillis() - asked) / 1000} s " +
                "(location on: ${Phone.locationOn(this)}, allowed in background: ${Locator.allowedInBackground(this)})")
            return null
        }
        val d = Plan.distance(here.latitude, here.longitude, lat, lng)
        val age = (android.os.SystemClock.elapsedRealtimeNanos() - here.elapsedRealtimeNanos) / 1_000_000_000
        trace.add("Location: ${Plan.metres(d)} from the office (counts within ${cfg.radiusM} m), accurate to " +
            "${here.accuracy.toInt()} m, from ${here.provider}, $age s old, took ${(System.currentTimeMillis() - asked) / 1000} s")
        return d
    }

    private suspend fun checkIn(how: String, away: Double?, trace: Trace): String {
        val store = Store.get(this)
        val cfg = store.state.value.config
        val where = away?.let { " (${Plan.metres(it)} from the office)" }.orEmpty()
        store.log("Checking in $how$where")
        trace.add("Checking in $how$where")
        Notifier.updateWorking(this, "Opening Razorpay")

        val web = Web.offscreen(this, cfg)
        val outcome = try {
            Automator(web, cfg, store.creds(), dryRun = false) { line ->
                Log.i(TAG, line)
                trace.add(line)
                Notifier.updateWorking(this, line)
            }.run()
        } finally {
            web.destroy()
        }

        val time = hhmm(LocalTime.now())
        return when (outcome) {
            is Outcome.CheckedIn -> {
                val label = if (outcome.already) "already checked in" else how
                store.day { it.copy(checkedInAt = time, how = label) }
                store.log(if (outcome.already) "Razorpay already had you checked in" else "Checked in at $time $how. ${outcome.summary}")
                Notifier.checkedIn(
                    this,
                    if (outcome.already) "You were already checked in" else "Checked in at $time",
                    if (outcome.already) outcome.summary else "On Razorpay, $how$where",
                )
                if (outcome.already) "already checked in" else "checked in at $time"
            }
            is Outcome.Found -> { store.log(outcome.summary); "found the button" }
            is Outcome.Failed -> {
                store.day { it.copy(failures = it.failures + 1) }
                val fails = store.today().failures
                store.log("Check-in failed: ${outcome.summary}. Open Run details for every step.")
                val more = if (fails >= Plan.MAX_FAILURES) "Stopped trying for today." else "Will try again in a few minutes."
                Notifier.problem(this, "Couldn't check you in", "${outcome.summary.trimEnd('.')}. $more Tap to check in now.")
                "failed: ${outcome.summary}"
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CheckIn"
        private const val EXTRA_MANUAL = "manual"
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context, manual: Boolean) {
            ContextCompat.startForegroundService(context,
                Intent(context, CheckInService::class.java).putExtra(EXTRA_MANUAL, manual))
        }

        fun hhmm(t: LocalTime): String = t.format(DateTimeFormatter.ofPattern("h:mm a"))
    }
}
