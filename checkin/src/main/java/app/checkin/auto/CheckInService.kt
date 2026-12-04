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
                try {
                    work(manual)
                } catch (e: Exception) {
                    Log.e(TAG, "check-in run failed", e)
                    Store.get(this@CheckInService).log("Something went wrong: ${e.message}")
                } finally {
                    _running.value = false
                    Scheduler.scheduleNext(applicationContext)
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

    private suspend fun work(manual: Boolean) {
        val store = Store.get(this)
        val cfg = store.state.value.config
        if (manual) { checkIn("by hand", null); return }

        when (Plan.action(LocalDateTime.now(), cfg, store.today())) {
            Act.NONE -> Unit
            Act.CHECK_IF_NEAR -> {
                Notifier.updateWorking(this, "Looking for the office")
                val away = distanceFromOffice()
                when {
                    away == null -> store.log("Couldn't get your location. Will try again.")
                    away <= cfg.radiusM -> checkIn("at the office", away)
                    else -> store.log("${Plan.metres(away)} from the office, not checking in yet")
                }
            }
            Act.CHECK_IN_ANYWAY -> {
                store.day { it.copy(deadlineTries = it.deadlineTries + 1) }
                val away = distanceFromOffice()
                checkIn(if (away != null && away <= cfg.radiusM) "at the office" else "at the deadline", away)
            }
            Act.REMIND -> {
                store.day { it.copy(reminded = true) }
                store.log("Deadline passed: reminded you to check in")
                Notifier.problem(this, "You haven't checked in yet", "It's past ${hhmm(Plan.deadline(java.time.LocalDate.now(), cfg).toLocalTime())}. Tap to check in on Razorpay.")
            }
        }
    }

    private suspend fun distanceFromOffice(): Double? {
        val cfg = Store.get(this).state.value.config
        val lat = cfg.officeLat ?: return null
        val lng = cfg.officeLng ?: return null
        val here = Locator.current(this) ?: return null
        return Plan.distance(here.latitude, here.longitude, lat, lng)
    }

    private suspend fun checkIn(how: String, away: Double?) {
        val store = Store.get(this)
        val cfg = store.state.value.config
        val where = away?.let { " (${Plan.metres(it)} from the office)" }.orEmpty()
        store.log("Checking in $how$where")
        Notifier.updateWorking(this, "Opening Razorpay")

        val web = Web.offscreen(this, cfg)
        val outcome = try {
            Automator(web, cfg, store.creds(), dryRun = false) { line ->
                Log.i(TAG, line)
                Notifier.updateWorking(this, line)
            }.run()
        } finally {
            web.destroy()
        }

        val time = hhmm(LocalTime.now())
        when (outcome) {
            is Outcome.CheckedIn -> {
                val label = if (outcome.already) "already checked in" else how
                store.day { it.copy(checkedInAt = time, how = label) }
                store.log(if (outcome.already) "Razorpay already had you checked in" else "Checked in at $time $how. ${outcome.summary}")
                Notifier.checkedIn(
                    this,
                    if (outcome.already) "You were already checked in" else "Checked in at $time",
                    if (outcome.already) outcome.summary else "On Razorpay, $how$where",
                )
            }
            is Outcome.Found -> store.log(outcome.summary)
            is Outcome.Failed -> {
                store.day { it.copy(failures = it.failures + 1) }
                val fails = store.today().failures
                store.log("Check-in failed: ${outcome.summary}")
                if (outcome.detail.isNotBlank()) store.log("Details: ${outcome.detail}")
                val more = if (fails >= Plan.MAX_FAILURES) "Stopped trying for today." else "Will try again in a few minutes."
                Notifier.problem(this, "Couldn't check you in", "${outcome.summary.trimEnd('.')}. $more Tap to do it yourself.")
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
