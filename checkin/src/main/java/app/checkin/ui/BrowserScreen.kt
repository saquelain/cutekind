package app.checkin.ui

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.checkin.auto.Automator
import app.checkin.auto.Outcome
import app.checkin.auto.Web
import app.checkin.data.Config
import app.checkin.data.Creds
import app.checkin.data.Trace

enum class BrowserMode { MANUAL, TEST, RUN }

/**
 * Razorpay on screen. RUN checks in right here, visibly: the one-tap fallback when the background
 * run fails. The other two uses: logging in or checking in by hand (the login stays saved for the
 * background runs, which share these cookies), and a test run that shows each step and stops
 * before tapping the check-in button.
 */
@Composable
fun BrowserScreen(
    cfg: Config,
    mode: BrowserMode,
    creds: () -> Creds?,
    onBack: () -> Unit,
    onCheckedIn: () -> Unit,
    onOutcome: (Outcome) -> Unit = {},
    record: (Trace, String) -> Unit = { _, _ -> },
) {
    val test = mode != BrowserMode.MANUAL
    val context = LocalContext.current
    val web = remember { WebView(context).also { Web.configure(it, cfg) } }
    DisposableEffect(Unit) { onDispose { CookieManager.getInstance().flush(); web.destroy() } }

    val log = remember { mutableStateListOf<String>() }
    var result by remember { mutableStateOf<Outcome?>(null) }
    var running by remember { mutableStateOf(false) }
    var run by remember { mutableIntStateOf(0) }

    if (test) LaunchedEffect(run) {
        running = true
        result = null
        log.clear()
        val trace = Trace(if (mode == BrowserMode.TEST) "Test run" else "Check in on screen")
        val out = Automator(web, cfg, creds(), dryRun = mode == BrowserMode.TEST) { log.add(it); trace.add(it) }.run()
        record(trace, when (out) {
            is Outcome.CheckedIn -> if (out.already) "already checked in" else "checked in"
            is Outcome.Found -> "found the button"
            is Outcome.Failed -> "failed: ${out.summary}"
        })
        result = out
        running = false
        if (mode == BrowserMode.RUN) onOutcome(out)
    } else LaunchedEffect(Unit) { web.loadUrl(cfg.url) }

    BackHandler { if (!test && web.canGoBack()) web.goBack() else onBack() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(
                when (mode) { BrowserMode.TEST -> "Test run"; BrowserMode.RUN -> "Checking in"; BrowserMode.MANUAL -> "Razorpay" },
                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            )
            if (test && !running && result !is Outcome.CheckedIn) TextButton(onClick = { run++ }) { Text(if (mode == BrowserMode.RUN) "Try again" else "Run again") }
            if (mode != BrowserMode.TEST && result !is Outcome.CheckedIn) TextButton(onClick = onCheckedIn) { Text("I checked in") }
        }
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
        if (test) TestPanel(log, result, running, mode == BrowserMode.RUN)
    }
}

@Composable
private fun TestPanel(log: List<String>, result: Outcome?, running: Boolean, real: Boolean) {
    val list = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) list.animateScrollToItem(log.size - 1) }
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val (title, tone) = when (result) {
                null -> (if (running) "Running…" else "Stopped") to scheme.onSurface
                is Outcome.Found -> "It works. ${result.summary}" to scheme.primary
                is Outcome.CheckedIn ->
                    (if (real && !result.already) "Checked in. ${result.summary}" else "You're already checked in today. ${result.summary}") to scheme.primary
                is Outcome.Failed -> "Didn't work: ${result.summary}${if (real) ". Tap I checked in once you've done it on Razorpay." else ""}" to scheme.error
            }
            Text(title, color = tone, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            LazyColumn(Modifier.fillMaxWidth().height(130.dp), state = list) {
                items(log) { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
