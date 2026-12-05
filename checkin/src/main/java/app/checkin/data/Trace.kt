package app.checkin.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Collects one run's steps with their times; saved to the [Store] when the run ends. */
class Trace(val kind: String) {
    private val started = System.currentTimeMillis()
    private val lines = ArrayList<LogLine>()

    @Synchronized
    fun add(text: String) { lines += LogLine(System.currentTimeMillis(), text) }

    @Synchronized
    fun finish(store: Store, result: String) = store.saveRun(Run(started, kind, lines.toList(), result))

    companion object {
        private val clock = DateTimeFormatter.ofPattern("h:mm:ss a")
        private val day = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a")

        fun time(at: Long): String = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()).format(clock)

        /** Plain text of the given runs, for sharing. */
        fun text(runs: List<Run>): String = runs.reversed().joinToString("\n\n") { r ->
            val head = LocalDateTime.ofInstant(Instant.ofEpochMilli(r.at), ZoneId.systemDefault()).format(day)
            "== ${r.kind}, $head: ${r.result.ifBlank { "unfinished" }}\n" +
                r.lines.joinToString("\n") { "${time(it.at)}  ${it.text}" }
        }
    }
}
