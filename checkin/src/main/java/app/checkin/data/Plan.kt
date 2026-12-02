package app.checkin.data

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class Act {
    /** Nothing to do right now. */
    NONE,
    /** Inside the window: check in only if the phone is near the office. */
    CHECK_IF_NEAR,
    /** Deadline reached: check in wherever the phone is. */
    CHECK_IN_ANYWAY,
    /** Deadline reached and "check in anyway" is off: just remind. */
    REMIND,
}

/**
 * The daily schedule, as pure functions of the clock, the settings and today's record.
 *
 * Window start (9:30) → every [Config.pollMin] minutes look for the office → deadline (10:08)
 * check in regardless. A failed deadline check-in retries every few minutes for an hour.
 */
object Plan {
    const val GRACE_MIN = 60L
    const val RETRY_MIN = 3L
    const val MAX_FAILURES = 4

    fun workday(date: LocalDate, cfg: Config) = date.dayOfWeek.value in cfg.days

    fun start(date: LocalDate, cfg: Config): LocalDateTime = date.atStartOfDay().plusMinutes(cfg.startMin.toLong())
    fun deadline(date: LocalDate, cfg: Config): LocalDateTime =
        date.atStartOfDay().plusMinutes(maxOf(cfg.deadlineMin, cfg.startMin + 1).toLong())

    private fun todayOf(now: LocalDateTime, day: Day) =
        if (day.date == now.toLocalDate().toString()) day else Day(date = now.toLocalDate().toString())

    /** Still something to do today. */
    fun open(now: LocalDateTime, cfg: Config, day: Day): Boolean {
        val d = todayOf(now, day)
        return cfg.enabled && workday(now.toLocalDate(), cfg) && !d.done && !d.skipped && d.failures < MAX_FAILURES
    }

    fun action(now: LocalDateTime, cfg: Config, day: Day): Act {
        if (!open(now, cfg, day)) return Act.NONE
        val d = todayOf(now, day)
        val date = now.toLocalDate()
        return when {
            now < start(date, cfg) -> Act.NONE
            now < deadline(date, cfg) -> if (cfg.hasOffice) Act.CHECK_IF_NEAR else Act.NONE
            now < deadline(date, cfg).plusMinutes(GRACE_MIN) ->
                if (cfg.fallback) Act.CHECK_IN_ANYWAY else if (d.reminded) Act.NONE else Act.REMIND
            else -> Act.NONE
        }
    }

    /** When to wake up next, or null when automatic check-in is off. */
    fun nextAlarm(now: LocalDateTime, cfg: Config, day: Day): LocalDateTime? {
        if (!cfg.enabled || cfg.days.isEmpty()) return null
        val date = now.toLocalDate()
        if (open(now, cfg, day)) {
            val d = todayOf(now, day)
            val start = start(date, cfg)
            val deadline = deadline(date, cfg)
            when {
                now < start -> return if (cfg.hasOffice) start else deadline
                now < deadline -> return if (cfg.hasOffice) minOf(now.plusMinutes(cfg.pollMin.toLong()), deadline) else deadline
                now < deadline.plusMinutes(GRACE_MIN) && (cfg.fallback || !d.reminded) ->
                    // first deadline attempt right away (a slow office check can run past the deadline), then retry
                    return if (d.deadlineTries == 0 && !d.reminded) now.plusSeconds(5) else now.plusMinutes(RETRY_MIN)
            }
        }
        for (i in 1L..7L) {
            val next = date.plusDays(i)
            if (workday(next, cfg)) return if (cfg.hasOffice) start(next, cfg) else deadline(next, cfg)
        }
        return null
    }

    /** Metres between two points on Earth. */
    fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    fun metres(m: Double): String = if (m < 1000) "${m.toInt()} m" else "%.1f km".format(m / 1000)
}

/** Finds a Razorpay login OTP in the text of a notification (Gmail shows the email's first lines). */
object Otp {
    private val fromRazorpay = Regex("razorpay|payroll", RegexOption.IGNORE_CASE)
    private val aboutOtp = Regex("\\botp\\b|one[ -]time password|verification code|login code", RegexOption.IGNORE_CASE)
    private val labelled = Regex("(?:password|otp|code)\\b[^0-9]{0,30}?\\b(\\d{4,8})\\b", RegexOption.IGNORE_CASE)
    private val sixDigits = Regex("(?<![\\d.,])\\d{6}(?![\\d.,])")

    fun extract(text: String): String? {
        if (!fromRazorpay.containsMatchIn(text) || !aboutOtp.containsMatchIn(text)) return null
        labelled.findAll(text).lastOrNull()?.let { return it.groupValues[1] }
        return sixDigits.findAll(text).map { it.value }.distinct().singleOrNull()
    }
}
