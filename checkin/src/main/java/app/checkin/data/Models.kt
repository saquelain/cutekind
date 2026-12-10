package app.checkin.data

import kotlinx.serialization.Serializable

/** Everything the user sets. Times are minutes after midnight, days are 1 = Monday … 7 = Sunday. */
@Serializable
data class Config(
    val enabled: Boolean = true,
    val email: String = "",
    val officeLat: Double? = null,
    val officeLng: Double? = null,
    val radiusM: Int = 300,
    val startMin: Int = 9 * 60 + 30,
    val deadlineMin: Int = 10 * 60 + 8,
    val pollMin: Int = 5,
    val days: Set<Int> = setOf(1, 2, 3, 4, 5),
    /** At the deadline, check in even when not near the office. */
    val fallback: Boolean = true,
    val url: String = "https://payroll.razorpay.com/",
    /** The words on Razorpay's check-in button, comma separated. Matching ignores case, spaces and dashes. */
    val buttons: String = "Check in, Clock in, Punch in",
    val desktopSite: Boolean = false,
) {
    val hasOffice get() = officeLat != null && officeLng != null
}

/** What happened today. A new [date] starts a fresh day. */
@Serializable
data class Day(
    val date: String = "",
    /** "09:42" once checked in. */
    val checkedInAt: String? = null,
    /** "at the office", "at the deadline", "by hand", "already checked in" */
    val how: String = "",
    val skipped: Boolean = false,
    val failures: Int = 0,
    val deadlineTries: Int = 0,
    val reminded: Boolean = false,
    /** Already told you today that the phone's Location is off. */
    val locationWarned: Boolean = false,
) {
    val done get() = checkedInAt != null
}

@Serializable
data class LogLine(val at: Long, val text: String)

/** Everything one run did, step by step, so a failure can be explained afterwards. */
@Serializable
data class Run(val at: Long, val kind: String, val lines: List<LogLine> = emptyList(), val result: String = "")

@Serializable
data class State(
    val config: Config = Config(),
    val day: Day = Day(),
    val log: List<LogLine> = emptyList(),
    /** The latest runs, newest last. */
    val runs: List<Run> = emptyList(),
    /** The Razorpay password, encrypted with a key that never leaves the phone's keystore. */
    val passwordEnc: String? = null,
    /** Optional Gmail app password, encrypted the same way, for reading the OTP email over IMAP. */
    val gmailPassEnc: String? = null,
    /** When the next alarm is set for, epoch millis. Only for showing on screen. */
    val nextAlarmAt: Long? = null,
    /** The last time an OTP was read from a notification, to show that OTP reading works. */
    val lastOtpAt: Long? = null,
)

data class Creds(val email: String, val password: String, val gmailAppPassword: String? = null)
