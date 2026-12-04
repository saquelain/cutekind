package app.checkin

import app.checkin.auto.GmailOtp
import app.checkin.data.Act
import app.checkin.data.Config
import app.checkin.data.Day
import app.checkin.data.Otp
import app.checkin.data.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class PlanTest {
    private val monday = LocalDate.of(2026, 12, 7)
    private val office = Config(officeLat = 12.9716, officeLng = 77.5946)
    private fun at(h: Int, m: Int, s: Int = 0, date: LocalDate = monday) = date.atTime(h, m, s)
    private fun day(date: LocalDate = monday) = Day(date = date.toString())

    @Test fun mondayIsMonday() = assertEquals(DayOfWeek.MONDAY, monday.dayOfWeek)

    @Test fun beforeTheWindowWaitsForItsStart() {
        assertEquals(Act.NONE, Plan.action(at(8, 0), office, day()))
        assertEquals(at(9, 30), Plan.nextAlarm(at(8, 0), office, day()))
    }

    @Test fun insideTheWindowLooksForTheOfficeEveryFewMinutes() {
        assertEquals(Act.CHECK_IF_NEAR, Plan.action(at(9, 30), office, day()))
        assertEquals(at(9, 45), Plan.nextAlarm(at(9, 40), office, day()))
        // never sleeps past the deadline
        assertEquals(at(10, 8), Plan.nextAlarm(at(10, 5), office, day()))
    }

    @Test fun atTheDeadlineChecksInAnywayRightAwayThenRetries() {
        assertEquals(Act.CHECK_IN_ANYWAY, Plan.action(at(10, 8), office, day()))
        assertEquals(at(10, 8, 25), Plan.nextAlarm(at(10, 8, 20), office, day()))
        val tried = day().copy(deadlineTries = 1, failures = 1)
        assertEquals(at(10, 12), Plan.nextAlarm(at(10, 9), office, tried))
    }

    @Test fun withoutFallbackTheDeadlineOnlyRemindsOnce() {
        val cfg = office.copy(fallback = false)
        assertEquals(Act.REMIND, Plan.action(at(10, 8), cfg, day()))
        val reminded = day().copy(reminded = true)
        assertEquals(Act.NONE, Plan.action(at(10, 9), cfg, reminded))
        assertEquals(at(9, 30, date = monday.plusDays(1)), Plan.nextAlarm(at(10, 9), cfg, reminded))
    }

    @Test fun doneOrSkippedMovesToTheNextWorkday() {
        val done = day().copy(checkedInAt = "9:42 AM")
        assertEquals(Act.NONE, Plan.action(at(9, 50), office, done))
        assertEquals(at(9, 30, date = monday.plusDays(1)), Plan.nextAlarm(at(9, 50), office, done))
        val friday = monday.plusDays(4)
        val skipped = day(friday).copy(skipped = true)
        assertEquals(at(9, 30, date = monday.plusDays(7)), Plan.nextAlarm(at(9, 0, date = friday), office, skipped))
    }

    @Test fun yesterdaysRecordDoesNotCountToday() {
        val yesterday = day(monday.minusDays(1)).copy(checkedInAt = "9:40 AM")
        assertEquals(Act.CHECK_IF_NEAR, Plan.action(at(9, 35), office, yesterday))
    }

    @Test fun withoutAnOfficeItOnlyChecksInAtTheDeadline() {
        val cfg = Config()
        assertEquals(at(10, 8), Plan.nextAlarm(at(8, 0), cfg, day()))
        assertEquals(Act.NONE, Plan.action(at(9, 40), cfg, day()))
        assertEquals(at(10, 8), Plan.nextAlarm(at(9, 40), cfg, day()))
        assertEquals(Act.CHECK_IN_ANYWAY, Plan.action(at(10, 8), cfg, day()))
    }

    @Test fun givesUpAfterAnHourOrTooManyFailures() {
        assertEquals(Act.NONE, Plan.action(at(11, 9), office, day()))
        assertEquals(Act.NONE, Plan.action(at(10, 20), office, day().copy(failures = Plan.MAX_FAILURES)))
        assertEquals(at(9, 30, date = monday.plusDays(1)), Plan.nextAlarm(at(11, 9), office, day()))
    }

    @Test fun offOrNoDaysMeansNoAlarm() {
        assertNull(Plan.nextAlarm(at(8, 0), office.copy(enabled = false), day()))
        assertNull(Plan.nextAlarm(at(8, 0), office.copy(days = emptySet()), day()))
        assertEquals(Act.NONE, Plan.action(at(9, 40, date = monday.plusDays(5)), office, day(monday.plusDays(5))))
    }

    @Test fun distanceIsInMetres() {
        val d = Plan.distance(12.9716, 77.5946, 12.9806, 77.5946)
        assertTrue("was $d", d in 995.0..1005.0)
        assertEquals("1.0 km", Plan.metres(d))
        assertEquals("250 m", Plan.metres(250.4))
    }
}

class OtpTest {
    private val gmailTitle = "ACME PRIVATE LIMITED [RazorpayX Payroll]"
    private val subject = "One Time Password (OTP) for Login"

    @Test fun readsTheCodeFromAnExpandedGmailNotification() {
        val text = "$gmailTitle\n$subject\n$subject\nHey Alex, Please find your one time password below 363700 Regards, Team"
        assertEquals("363700", Otp.extract(text))
    }

    @Test fun aCollapsedNotificationWithoutTheBodyGivesNothing() {
        assertNull(Otp.extract("$gmailTitle\n$subject"))
    }

    @Test fun otherSendersAreIgnored() {
        assertNull(Otp.extract("Bank\nYour OTP is 112233"))
        assertNull(Otp.extract("RazorpayX Payroll\nYour leave request was approved on 261126"))
    }

    @Test fun readsTheCodeFromTheRawEmailBody() {
        val html = "Content-Type: text/html; charset=3DUTF-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n" +
            "<html><head><style>.x{color:#333333;width:600px}</style></head><body><table><tr><td style=3D\"font-size:24px\">" +
            "Hey Alex,</td></tr><tr><td>Please find your one time password below</td></tr><tr><td style=3D\"col=\r\nor:#111111\">" +
            "<b>363700</b></td></tr></table></body></html>"
        assertEquals("363700", Otp.extract("RazorpayX Payroll one time password\n" + GmailOtp.readable(html)))
        val b64 = java.util.Base64.getMimeEncoder().encodeToString("Mail from RazorpayX Payroll. Please find your one time password below 482913 Regards".toByteArray())
        val mime = "--b1\nContent-Type: text/plain\nContent-Transfer-Encoding: base64\n\n$b64\n--b1--"
        assertEquals("482913", Otp.extract(GmailOtp.readable(mime)))
    }

    @Test fun smsStyleWorksToo() {
        assertEquals("482913", Otp.extract("482913 is your OTP to log in to RazorpayX Payroll. Do not share it."))
        assertEquals("482913", Otp.extract("Razorpay: payout of 150000.00 pending. OTP 482913"))
    }
}
