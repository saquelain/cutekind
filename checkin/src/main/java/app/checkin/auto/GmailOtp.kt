package app.checkin.auto

import app.checkin.data.Otp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.text.SimpleDateFormat
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Reads Razorpay's OTP email straight from Gmail over IMAP, signed in with a Gmail app password
 * (myaccount.google.com/apppasswords). No notification access is needed, so Play Protect has
 * nothing to object to. Only Razorpay's newest OTP email is looked at; nothing is changed or marked
 * read (BODY.PEEK).
 */
object GmailOtp {
    class Problem(message: String) : Exception(message)

    data class Found(val code: String?, val receivedAt: Long?)

    /** The newest Razorpay OTP email from the last hour: its code and when Gmail received it. */
    suspend fun latest(email: String, appPassword: String): Found = withContext(Dispatchers.IO) {
        val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        socket.connect(InetSocketAddress("imap.gmail.com", 993), 15_000)
        socket.soTimeout = 20_000
        socket.use { s ->
            val input = BufferedReader(InputStreamReader(s.inputStream, Charsets.UTF_8))
            val output = OutputStreamWriter(s.outputStream, Charsets.UTF_8)
            var n = 0
            fun cmd(line: String): List<String> {
                val tag = "a${++n}"
                output.write("$tag $line\r\n")
                output.flush()
                val lines = ArrayList<String>()
                while (true) {
                    val l = input.readLine() ?: throw Problem("Gmail closed the connection")
                    if (l.startsWith("$tag ")) {
                        if (!l.startsWith("$tag OK")) throw Problem(l.removePrefix("$tag ").take(120))
                        return lines
                    }
                    lines += l
                }
            }
            input.readLine() // greeting
            try {
                cmd("LOGIN ${quote(email)} ${quote(appPassword.filterNot { it.isWhitespace() })}")
            } catch (e: Problem) {
                throw Problem("Gmail didn't accept the app password (${e.message})")
            }
            cmd("EXAMINE INBOX")
            val ids = cmd("SEARCH X-GM-RAW ${quote("from:noreply@razorpay.com subject:(one time password) newer_than:1h")}")
                .firstOrNull { it.startsWith("* SEARCH") }
                ?.removePrefix("* SEARCH")?.trim()?.split(' ')?.filter { it.isNotBlank() }.orEmpty()
            val newest = ids.lastOrNull() ?: return@use Found(null, null).also { runCatching { cmd("LOGOUT") } }
            val lines = cmd("FETCH $newest (INTERNALDATE BODY.PEEK[TEXT])")
            runCatching { cmd("LOGOUT") }
            val all = lines.joinToString("\n")
            val received = Regex("INTERNALDATE \"([^\"]+)\"").find(all)?.groupValues?.get(1)?.let {
                runCatching { SimpleDateFormat("dd-MMM-yyyy HH:mm:ss Z", Locale.US).parse(it)?.time }.getOrNull()
            }
            Found(Otp.extract("RazorpayX Payroll one time password\n" + readable(all)), received)
        }
    }

    /** Polls Gmail until an OTP email received at or after [sinceMillis] shows up. */
    suspend fun await(email: String, appPassword: String, sinceMillis: Long, timeoutMillis: Long, say: (String) -> Unit): String? {
        val until = System.currentTimeMillis() + timeoutMillis
        var checks = 0
        while (System.currentTimeMillis() < until) {
            try {
                val f = latest(email, appPassword)
                checks++
                // allow for the phone's clock and Gmail's differing by up to a minute
                val fresh = f.code != null && (f.receivedAt ?: 0) >= sinceMillis - 60_000
                if (fresh) {
                    say("Gmail: found the OTP email (received ${f.receivedAt?.let { app.checkin.data.Trace.time(it) }}, check $checks)")
                    return f.code
                }
                if (checks == 1) say(
                    if (f.code == null) "Gmail: no Razorpay OTP email from the last hour yet, checking every 5 s"
                    else "Gmail: newest OTP email is older (received ${f.receivedAt?.let { app.checkin.data.Trace.time(it) }}), waiting for a new one",
                )
            } catch (e: Problem) {
                say(e.message ?: "Gmail error")
                if (e.message?.contains("app password") == true) return null
            } catch (e: Exception) {
                say("Couldn't reach Gmail: ${e.javaClass.simpleName}")
            }
            kotlinx.coroutines.delay(5_000)
        }
        return null
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** Email body (maybe quoted-printable HTML) to plain words, so the OTP sits next to its label. */
    internal fun readable(body: String): String {
        // base64 MIME parts: decode them and add their text
        val decoded = Regex("(?i)Content-Transfer-Encoding:\\s*base64[^\\n]*\\n(?:[^\\n]+\\n)*?\\s*\\n([A-Za-z0-9+/=\\s]{8,})")
            .findAll(body)
            .mapNotNull { runCatching { String(java.util.Base64.getMimeDecoder().decode(it.groupValues[1].trim()), Charsets.UTF_8) }.getOrNull() }
            .joinToString("\n")
        val unQp = (body + "\n" + decoded).replace(Regex("=\\r?\\n"), "")
            .replace(Regex("=([0-9A-Fa-f]{2})")) { it.groupValues[1].toInt(16).toChar().toString() }
        return unQp
            .replace(Regex("(?is)<(style|script|head)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
    }
}
