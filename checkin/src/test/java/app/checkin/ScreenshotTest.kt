package app.checkin

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.checkin.data.Config
import app.checkin.data.Day
import app.checkin.data.LogLine
import app.checkin.data.Run
import app.checkin.data.State
import app.checkin.ui.CheckinTheme
import app.checkin.ui.HomeActions
import app.checkin.ui.HomeScreen
import app.checkin.ui.HomeUi
import app.checkin.ui.Perms
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val monday = LocalDate.of(2026, 12, 7)
    private fun millis(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val ready = Config(email = "me@example.com", officeLat = 12.97160, officeLng = 77.59460)
    private val log = listOf(
        LogLine(millis(monday.atTime(9, 30)), "2.4 km from the office, not checking in yet"),
        LogLine(millis(monday.atTime(9, 35)), "1.1 km from the office, not checking in yet"),
        LogLine(millis(monday.atTime(9, 40)), "Checking in at the office (120 m from the office)"),
        LogLine(millis(monday.atTime(9, 41)), "Checked in at 9:41 AM at the office. Razorpay now shows \"Check Out\""),
    )

    private fun shot(name: String, ui: HomeUi, dark: Boolean = false, act: HomeActions = HomeActions()) {
        compose.setContent { CheckinTheme(dark = dark) { HomeScreen(ui, act) } }
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    @Test @RoboConfig(qualifiers = "w411dp-h1700dp-xhdpi")
    fun firstRun() = shot(
        "01_first_run",
        HomeUi(State(), Day(date = monday.toString()), monday.atTime(8, 50),
            Perms(notifications = false, location = false, backgroundLocation = false, otpReader = false, battery = false)),
    )

    @Test fun checkedIn() = shot(
        "02_checked_in",
        HomeUi(
            State(config = ready, passwordEnc = "x", log = log, nextAlarmAt = millis(monday.plusDays(1).atTime(9, 30))),
            Day(date = monday.toString(), checkedInAt = "9:41 AM", how = "at the office"),
            monday.atTime(9, 45), Perms(),
        ),
    )

    @Test fun lookingForTheOffice() = shot(
        "03_looking",
        HomeUi(
            State(config = ready, passwordEnc = "x", log = log.take(2), nextAlarmAt = millis(monday.atTime(9, 40))),
            Day(date = monday.toString()), monday.atTime(9, 36), Perms(),
        ),
    )

    @Test fun failedDark() = shot(
        "04_failed_dark",
        HomeUi(
            State(config = ready, passwordEnc = "x",
                log = listOf(LogLine(millis(monday.atTime(10, 8)), "Check-in failed: Razorpay asked for the OTP, but no OTP email notification arrived within 2 minutes")),
                runs = listOf(Run(millis(monday.atTime(10, 8)), "Alarm", listOf(
                    LogLine(millis(monday.atTime(10, 8)), "Woke up for the alarm set for 10:08:00 AM, 2 s late"),
                    LogLine(millis(monday.atTime(10, 8)), "Location: 40 m from the office (counts within 300 m), accurate to 12 m"),
                    LogLine(millis(monday.atTime(10, 9)), "Sees the OTP page on payroll.razorpay.com/verify-2fa-otp (3 of 5 buttons visible, page visible)"),
                ), "failed: Razorpay asked for the OTP and none came in within 4 minutes"))),
            Day(date = monday.toString(), failures = 4, deadlineTries = 4), monday.atTime(10, 30), Perms(),
        ),
        dark = true,
    )

    @Test fun buttonsReachTheirActions() {
        var checkIns = 0
        var config = ready
        val act = HomeActions(checkInNow = { checkIns++ }, setConfig = { change -> config = change(config) })
        compose.setContent {
            CheckinTheme { HomeScreen(HomeUi(State(config = ready, passwordEnc = "x"), Day(date = monday.toString()), monday.atTime(9, 36), Perms()), act) }
        }
        compose.onNodeWithText("Check in now").performClick()
        assertEquals(1, checkIns)
        compose.onNodeWithText("At the deadline, check in anyway").performScrollTo().performClick()
        assertEquals(false, config.fallback)
    }
}
