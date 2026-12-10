package app.checkin.auto

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.checkin.BuildConfig
import app.checkin.data.Config
import app.checkin.data.Creds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.coroutines.resume

sealed interface Outcome {
    val summary: String
    data class CheckedIn(val already: Boolean, override val summary: String) : Outcome
    /** Test run: the button was found and highlighted, not tapped. */
    data class Found(override val summary: String) : Outcome
    /** [detail]: what the page showed (address, buttons, text), for working out why. */
    data class Failed(override val summary: String, val detail: String = "") : Outcome
}

/** A WebView set up like a normal browser, sharing its login cookies with every other one in the app. */
object Web {
    private const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(web: WebView, cfg: Config) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setGeolocationEnabled(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            if (cfg.desktopSite) userAgentString = DESKTOP_UA
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        // Razorpay may ask for the location when checking in: answer with the phone's own permission
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, Locator.allowed(web.context), false)
            }
        }
        web.webViewClient = WebViewClient()
    }

    /** A WebView that is never on screen, sized like a phone so the page lays out normally. */
    fun offscreen(context: Context, cfg: Config): WebView = WebView(context).also {
        configure(it, cfg)
        val w = 1080
        val h = 2340
        it.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        it.layout(0, 0, w, h)
        it.onResume()
        it.resumeTimers()
    }

    fun onRazorpay(url: String?): Boolean {
        val host = runCatching { Uri.parse(url ?: "").host }.getOrNull()?.lowercase() ?: return false
        return listOf("razorpay.com", "razorpayx.com").any { host == it || host.endsWith(".$it") }
    }
}

/**
 * Drives the Razorpay page to a check-in: logs in if needed, types the OTP from the email
 * notification, taps the check-in button and waits until the page shows it worked.
 */
class Automator(
    private val web: WebView,
    private val cfg: Config,
    private val creds: Creds?,
    private val dryRun: Boolean,
    private val say: (String) -> Unit,
) {
    private data class Step(val s: String, val d: String, val b: String, val t: String, val n: String = "", val how: String = "", val ev: String = "", val m: String = "")

    private fun describe(s: String) = when (s) {
        "done" -> "you already checked in"
        "found" -> "the check-in button"
        "clicked" -> "the check-in button (pressing it)"
        "confirm" -> "a confirm dialog"
        "disabled" -> "a greyed-out check-in button"
        "login" -> "the login page"
        "email" -> "the email step of the login"
        "login_wait" -> "the login page (waiting for the login to go through)"
        "otp" -> "the OTP page"
        "otp_sent" -> "the OTP page (entering the OTP)"
        "bad_login" -> "a wrong email or password message"
        "bad_otp" -> "an OTP rejected message"
        "no_creds" -> "a login it has no password for"
        "nav" -> "no check-in button (looking for Attendance)"
        "wait" -> "no check-in button yet"
        "error" -> "a script error"
        else -> s
    }

    private var pageLoads = 0
    private var lastUrl = ""

    private var startScript = false
    private var lastMessage = ""
    /** Razorpay wanted the location and couldn't get it: the likely reason a check-in doesn't go through. */
    private var noLocation = false

    suspend fun run(timeoutMillis: Long = 150_000): Outcome = withContext(Dispatchers.Main) {
        val handler = if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { WebViewCompat.addDocumentStartJavaScript(web, Script.AWAKE, setOf("*")) }.getOrNull()
        } else null
        startScript = handler != null
        val webView = runCatching { WebViewCompat.getCurrentWebViewPackage(web.context)?.versionName }.getOrNull() ?: "unknown"
        say("Browser: Android WebView $webView; " +
            (if (startScript) "keep-awake script runs before the page's code" else "keep-awake script runs after each page loads (older WebView)"))
        try {
            loop(timeoutMillis)
        } finally {
            handler?.remove()
            CookieManager.getInstance().flush()
        }
    }

    private suspend fun loop(timeoutMillis: Long): Outcome {
        val context = web.context
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val allowed = Locator.allowed(context)
                val on = Phone.locationOn(context)
                if (!allowed || !on) noLocation = true
                say("Razorpay asked to use your location: " +
                    (if (allowed) "allowed" else "refused, because the app has no location permission") +
                    (if (on) "" else "; the phone's Location is OFF, so there is none to give"))
                callback.invoke(origin, allowed, false)
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!startScript) view.evaluateJavascript(Script.AWAKE, null)
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (!startScript) view.evaluateJavascript(Script.AWAKE, null)
                pageLoads++
                if (url != lastUrl) { lastUrl = url; say("Page: ${short(url)}") }
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) say("Page failed to load: ${error.description} (${short(request.url.toString())})")
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                if (request.isForMainFrame) say("Razorpay answered HTTP ${response.statusCode} for ${short(request.url.toString())}")
            }
        }
        say(if (dryRun) "Test run: opening ${short(cfg.url)} (won't tap Check in)" else "Opening ${short(cfg.url)}")
        web.loadUrl(cfg.url)

        val started = System.currentTimeMillis()
        var until = started + timeoutMillis
        var clicks = 0
        var logins = 0
        var otps = 0
        var idle = 0
        var greyed = 0
        var goneAfterClick = 0
        var reloaded = false
        var navTries = 0
        var loginAt = 0L
        var lastButtons = ""
        var lastText = ""
        var lastPage = ""
        var seenState = ""
        var seenHere = ""
        val described = HashSet<String>()

        while (System.currentTimeMillis() < until) {
            delay(1500)
            if (pageLoads == 0) continue
            val hold = loginAt > 0 && System.currentTimeMillis() - loginAt < 12_000
            val r = step(otp = null, hold = hold, clicked = clicks > 0, nav = navTries < 4 && clicks == 0 && idle >= 3, tries = logins, navTries = navTries)
            // the run record: every change of what the page shows, and a summary the first time a page is seen
            val here = short(web.url ?: "")
            if (r.s != seenState || here != seenHere) {
                say("Sees ${describe(r.s)} on $here (${r.n})")
                if ((r.s == "wait" || r.s == "nav") && described.add(here)) {
                    say("Buttons there: ${r.b.ifBlank { "none with text" }.take(240)}")
                    if (r.t.isNotBlank()) say("Text there: ${r.t.take(240)}")
                }
                if (r.s == "disabled" && r.t.isNotBlank()) say("Next to the button: ${r.t.take(200)}")
                seenState = r.s
                seenHere = here
            }
            if (r.s == "error") say("Script error detail: ${r.d.take(200)}")
            when (r.s) {
                "done" -> {
                    say(r.d)
                    return Outcome.CheckedIn(already = clicks == 0, summary = r.d)
                }
                "found" -> return Outcome.Found("Found the \"${r.d}\" button (${r.how}, outlined in red). A real run would tap it.")
                "clicked" -> {
                    clicks++
                    say("Pressed \"${r.d}\" (${r.how})")
                    if (clicks > 3) return Outcome.Failed("Tapped \"${r.d}\" 3 times but Razorpay never showed you as checked in")
                    goneAfterClick = 0
                    greyed = 0
                    delay(2500)
                }
                "confirm" -> { say("Confirmed with \"${r.d}\""); delay(2500) }
                "disabled" -> {
                    // a greyed-out button after the press is NOT proof: on 8-11 Dec it stayed greyed and
                    // Razorpay never recorded the check-in. Only "Check Out" (or Razorpay saying so) counts.
                    greyed++
                    if (clicks > 0 && greyed >= 12) {
                        if (!reloaded) {
                            reloaded = true
                            greyed = 0
                            reload(); until = maxOf(until, System.currentTimeMillis() + 45_000)
                        } else return Outcome.Failed(notDone("Pressed Check In, but Razorpay only greyed the button out and never showed Check Out"))
                    }
                    if (clicks == 0 && greyed >= 8) return Outcome.Failed("Razorpay's \"${r.d}\" button is greyed out, so it can't be tapped")
                }
                "login", "email" -> {
                    logins++
                    loginAt = System.currentTimeMillis()
                    say((if (r.s == "login") "Filled in email and password, " else "Filled in the email, ") + r.how.ifBlank { "submitted" })
                    if (logins > 4) return Outcome.Failed("Logged in several times but Razorpay kept showing the login page")
                    delay(3000)
                }
                "no_creds" -> return Outcome.Failed(
                    if (!Web.onRazorpay(web.url)) "The login page is on ${Uri.parse(web.url ?: "").host}, not razorpay.com, so your password was not typed there"
                    else "Razorpay wants a login and there is no email and password saved in the app",
                )
                "bad_login" -> return Outcome.Failed("Razorpay says the email or password is wrong")
                "bad_otp" -> return Outcome.Failed("Razorpay rejected the OTP")
                "otp" -> {
                    if (otps >= 2) return Outcome.Failed("Razorpay asked for the OTP again after it was entered")
                    val since = if (loginAt > 0) loginAt - 15_000 else started - 120_000
                    val reader = BuildConfig.OTP_READER && OtpListener.enabled(web.context)
                    var code: String? = null
                    val login = creds
                    val gmail = login?.gmailAppPassword
                    if (login != null && gmail != null) {
                        say("Razorpay wants the OTP. Reading it from Gmail…")
                        code = GmailOtp.await(login.email, gmail, since, 90_000, say)
                        if (code == null) say("No new OTP email found in Gmail")
                    }
                    if (code == null && reader) {
                        say("Razorpay wants the OTP. Waiting for the email notification…")
                        code = OtpBox.await(since, 20_000)
                    }
                    if (code == null) {
                        // no automatic reader (or it saw nothing): ask in a notification you can type into
                        say("Razorpay wants the OTP. Type it into the notification.")
                        Notifier.askOtp(web.context)
                        code = OtpBox.await(since, 240_000)
                    }
                    Notifier.cancelOtp(web.context)
                    if (code == null) return Outcome.Failed("Razorpay asked for the OTP and none came in within 4 minutes")
                    otps++
                    say("Got the OTP (${code.length} digits)")
                    val sent = step(otp = code, clicked = false, nav = false, tries = logins, navTries = navTries)
                    say(if (sent.s == "otp_sent") "Entered the OTP, ${sent.how.ifBlank { "submitted" }}" else "Couldn't enter the OTP: the page showed ${describe(sent.s)}")
                    until = maxOf(until, System.currentTimeMillis() + 90_000)
                    delay(3000)
                }
                "otp_sent" -> { say("Entered the OTP, ${r.how.ifBlank { "submitted" }}"); delay(2000) }
                "login_wait" -> Unit
                "nav" -> {
                    navTries++
                    idle = 0
                    say("Looking for the Attendance page: opening ${r.d}")
                    until = maxOf(until, System.currentTimeMillis() + 30_000)
                    delay(2000)
                }
                "wait" -> {
                    idle++
                    lastButtons = r.b
                    lastText = r.t
                    lastPage = r.d
                    if (clicks > 0 && ++goneAfterClick >= 3) {
                        if (!reloaded) {
                            reloaded = true
                            goneAfterClick = 0
                            reload(); until = maxOf(until, System.currentTimeMillis() + 45_000)
                        } else return Outcome.Failed(notDone("Pressed Check In; the button went away but Razorpay never showed Check Out"))
                    }
                }
                "error" -> say("Page script error: ${r.d}")
            }
        }
        val detail = "Page: ${short(lastPage)}. Buttons: ${lastButtons.ifBlank { "none" }}. Text: ${lastText.ifBlank { "none" }}"
        return Outcome.Failed(
            when {
                clicks > 0 -> notDone("Tapped Check in but Razorpay never showed Check Out")
                navTries > 0 -> "Opened the Attendance page but couldn't find a check-in button on it"
                else -> "Couldn't find a check-in button or the Attendance page"
            },
            detail,
        ).also { say("What the page showed: $detail") }
    }

    private suspend fun reload() {
        say("Reloading the Attendance page to see whether the check-in went through")
        web.reload()
        delay(3000)
    }

    private fun notDone(what: String) =
        if (noLocation) "$what. Razorpay couldn't get your location: turn on Location on the phone" else "$what. Please check Razorpay"

    private suspend fun step(otp: String?, clicked: Boolean, nav: Boolean, tries: Int, navTries: Int = 0, hold: Boolean = false): Step {
        // never type the password anywhere but Razorpay's own site
        val safe = Web.onRazorpay(web.url)
        val c: JsonObject = buildJsonObject {
            put("email", if (safe) creds?.email.orEmpty() else "")
            put("password", if (safe) creds?.password.orEmpty() else "")
            put("otp", if (safe) otp.orEmpty() else "")
            putJsonArray("buttons") { cfg.buttons.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) } }
            put("dryRun", dryRun)
            put("clicked", clicked)
            put("nav", nav)
            put("tries", tries)
            put("navTries", navTries)
            put("hold", hold)
        }
        val raw = suspendCancellableCoroutine<String?> { cont ->
            web.evaluateJavascript(Script.STEP.replace("__CFG__", c.toString())) { if (cont.isActive) cont.resume(it) }
        }
        return runCatching {
            val o = Json.parseToJsonElement(raw ?: "null").jsonObject
            fun f(k: String) = o[k]?.jsonPrimitive?.contentOrNull.orEmpty()
            Step(f("s"), f("d"), f("b"), f("t"), f("n"), f("how"), f("ev"), f("m"))
        }.getOrElse { Step("wait", "", "", "") }.also { r ->
            r.ev.lines().filter { it.isNotBlank() }.forEach { line ->
                if (line.startsWith("Razorpay could not get your location")) noLocation = true
                say("Page did: $line")
            }
            if (r.m != lastMessage) {
                lastMessage = r.m
                if (r.m.isNotBlank()) say("On screen: ${r.m}")
            }
        }
    }

    private fun short(url: String) = url.removePrefix("https://").removePrefix("http://").take(60)
}
