package app.checkin

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.checkin.auto.CheckInService
import app.checkin.auto.GmailOtp
import app.checkin.auto.Notifier
import app.checkin.auto.Outcome
import app.checkin.auto.Locator
import app.checkin.auto.OtpListener
import app.checkin.auto.Scheduler
import app.checkin.data.Config
import app.checkin.data.Store
import app.checkin.data.Trace
import app.checkin.ui.BrowserMode
import app.checkin.ui.BrowserScreen
import app.checkin.ui.CheckinTheme
import app.checkin.ui.HomeActions
import app.checkin.ui.HomeScreen
import app.checkin.ui.HomeUi
import app.checkin.ui.Perms
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.LocalTime

class MainActivity : ComponentActivity() {
    private sealed interface Screen {
        data object Home : Screen
        data class Browser(val mode: BrowserMode) : Screen
    }

    private val store by lazy { Store.get(this) }
    private var screen by mutableStateOf<Screen>(Screen.Home)
    private var perms by mutableStateOf(Perms())
    private var locating by mutableStateOf(false)
    private var testingGmail by mutableStateOf(false)

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    private val askBackground = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) openAppSettings()
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        Scheduler.scheduleNext(this)
        setContent {
            CheckinTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val state by store.state.collectAsState()
                    val running by CheckInService.running.collectAsState()
                    var now by remember { mutableStateOf(LocalDateTime.now()) }
                    LaunchedEffect(Unit) { while (true) { delay(20_000); now = LocalDateTime.now() } }
                    when (val s = screen) {
                        Screen.Home -> HomeScreen(
                            HomeUi(state, store.today(), now, perms, running, locating, autoOtp = BuildConfig.OTP_READER, testingGmail = testingGmail),
                            actions(),
                        )
                        is Screen.Browser -> BrowserScreen(
                            cfg = state.config, mode = s.mode, creds = { store.creds() },
                            onBack = { screen = Screen.Home },
                            onCheckedIn = {
                                store.day { it.copy(checkedInAt = CheckInService.hhmm(LocalTime.now()), how = "by hand on Razorpay") }
                                store.log("Marked as checked in by hand")
                                Scheduler.scheduleNext(this)
                                screen = Screen.Home
                            },
                            onOutcome = ::recordVisibleRun,
                            record = { trace, result -> trace.finish(store, result) },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun handle(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_RAZORPAY, false) == true) screen = Screen.Browser(BrowserMode.RUN)
    }

    private fun refresh() {
        perms = Perms(
            notifications = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            location = Locator.allowed(this),
            backgroundLocation = Locator.allowedInBackground(this),
            otpReader = !BuildConfig.OTP_READER || OtpListener.enabled(this),
            battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
        )
    }

    private fun setConfig(change: (Config) -> Config) {
        store.config(change)
        Scheduler.scheduleNext(this)
    }

    private fun actions() = HomeActions(
        checkInNow = { screen = Screen.Browser(BrowserMode.RUN) },
        toggleSkip = {
            store.day { it.copy(skipped = !it.skipped) }
            store.log(if (store.today().skipped) "Skipping today" else "Not skipping today after all")
            Scheduler.scheduleNext(this)
        },
        testRun = { screen = Screen.Browser(BrowserMode.TEST) },
        openRazorpay = { screen = Screen.Browser(BrowserMode.MANUAL) },
        setConfig = ::setConfig,
        savePassword = { store.savePassword(it); store.log("Razorpay password saved") },
        saveGmailPassword = {
            store.saveGmailPassword(it)
            store.log(if (it.isBlank()) "Gmail app password removed" else "Gmail app password saved")
            if (it.isNotBlank()) testGmail()
        },
        testGmail = ::testGmail,
        shareRuns = {
            val text = Trace.text(store.state.value.runs)
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Check-in run details")
                    .putExtra(Intent.EXTRA_TEXT, text.ifBlank { "No runs recorded yet" }),
                "Share run details",
            ))
        },
        setOfficeHere = ::setOfficeHere,
        askNotifications = { if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
        askLocation = {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        },
        askBackgroundLocation = {
            if (Build.VERSION.SDK_INT >= 29) askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        },
        openOtpAccess = {
            val detail = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, OtpListener.component(this).flattenToString()) else null
            runCatching { startActivity(detail ?: Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                .onFailure { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        },
        askBattery = {
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        },
    )

    private fun setOfficeHere() {
        if (!Locator.allowed(this)) {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        if (locating) return
        locating = true
        lifecycleScope.launch {
            val here = Locator.current(this@MainActivity, 40_000)
            locating = false
            if (here == null) {
                Toast.makeText(this@MainActivity, "Couldn't get your location. Is location turned on?", Toast.LENGTH_LONG).show()
                return@launch
            }
            setConfig { it.copy(officeLat = here.latitude, officeLng = here.longitude) }
            store.log("Office location set (accurate to about ${here.accuracy.toInt()} m)")
        }
    }

    /** A check-in run on screen ("Check in now", or tapping the "Couldn't check you in" notification). */
    private fun recordVisibleRun(outcome: Outcome) {
        val time = CheckInService.hhmm(LocalTime.now())
        when (outcome) {
            is Outcome.CheckedIn -> {
                store.day { it.copy(checkedInAt = time, how = if (outcome.already) "already checked in" else "from the app") }
                store.log(if (outcome.already) "Razorpay already had you checked in. ${outcome.summary}" else "Checked in at $time from the app. ${outcome.summary}")
                Notifier.clearProblem(this)
                Scheduler.scheduleNext(this)
            }
            is Outcome.Failed -> {
                store.log("Check-in on screen failed: ${outcome.summary}")
                if (outcome.detail.isNotBlank()) store.log("Details: ${outcome.detail}")
            }
            is Outcome.Found -> Unit
        }
    }

    private fun testGmail() {
        val email = store.state.value.config.email
        val pass = store.gmailPassword() ?: return
        if (testingGmail) return
        testingGmail = true
        lifecycleScope.launch {
            val msg = try {
                val f = GmailOtp.latest(email, pass)
                "Gmail works. " + (if (f.code != null) "Found Razorpay's OTP email from the last hour." else "No Razorpay OTP email in the last hour, which is fine.")
            } catch (e: GmailOtp.Problem) {
                e.message ?: "Gmail error"
            } catch (e: Exception) {
                "Couldn't reach Gmail: ${e.javaClass.simpleName}"
            }
            testingGmail = false
            store.log(msg)
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    companion object {
        const val EXTRA_OPEN_RAZORPAY = "open_razorpay"
    }
}
