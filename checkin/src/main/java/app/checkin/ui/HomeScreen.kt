@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.checkin.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.checkin.data.Config
import app.checkin.data.Day
import app.checkin.data.Plan
import app.checkin.data.State
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

data class Perms(
    val notifications: Boolean = true,
    val location: Boolean = true,
    val backgroundLocation: Boolean = true,
    val otpReader: Boolean = true,
    val battery: Boolean = true,
)

data class HomeUi(
    val state: State,
    val day: Day,
    val now: LocalDateTime,
    val perms: Perms,
    val running: Boolean = false,
    val locating: Boolean = false,
    /** Full build: the OTP is read from Gmail's notification. Lite: you type it into a notification. */
    val autoOtp: Boolean = true,
    val testingGmail: Boolean = false,
)

class HomeActions(
    val checkInNow: () -> Unit = {},
    val toggleSkip: () -> Unit = {},
    val testRun: () -> Unit = {},
    val openRazorpay: () -> Unit = {},
    val setConfig: ((Config) -> Config) -> Unit = {},
    val savePassword: (String) -> Unit = {},
    val saveGmailPassword: (String) -> Unit = {},
    val testGmail: () -> Unit = {},
    val shareRuns: () -> Unit = {},
    val setOfficeHere: () -> Unit = {},
    val askNotifications: () -> Unit = {},
    val askLocation: () -> Unit = {},
    val askBackgroundLocation: () -> Unit = {},
    val openOtpAccess: () -> Unit = {},
    val askBattery: () -> Unit = {},
)

private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")
private fun minutes(m: Int): String = LocalTime.of(m / 60, m % 60).format(timeFmt)

@Composable
fun HomeScreen(ui: HomeUi, act: HomeActions) {
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Razorpay check-in", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            TodayCard(ui, act)
            SetupCard(ui, act)
            AccountCard(ui, act)
            OfficeCard(ui, act)
            ScheduleCard(ui, act)
            ActivityCard(ui)
            RunsCard(ui, act)
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ---------- today ----------

private data class Status(val title: String, val detail: String, val tone: Tone)
private enum class Tone { GOOD, WAIT, BAD, OFF }

private fun statusOf(ui: HomeUi): Status {
    val cfg = ui.state.config
    val d = ui.day
    val date = ui.now.toLocalDate()
    val start = minutes(cfg.startMin)
    val deadline = minutes(maxOf(cfg.deadlineMin, cfg.startMin + 1))
    return when {
        ui.running -> Status("Checking you in…", "Opening Razorpay in the background", Tone.WAIT)
        d.done -> Status("Checked in at ${d.checkedInAt}", d.how.replaceFirstChar { it.uppercase() }, Tone.GOOD)
        !cfg.enabled -> Status("Automatic check-in is off", "Turn it on under Schedule", Tone.OFF)
        d.skipped -> Status("Skipping today", "No automatic check-in today", Tone.OFF)
        !Plan.workday(date, cfg) -> Status("No check-in today", "Not one of your work days", Tone.OFF)
        d.failures >= Plan.MAX_FAILURES -> Status("Couldn't check you in", "Tried ${d.failures} times. Check in yourself on Razorpay.", Tone.BAD)
        ui.now < Plan.start(date, cfg) -> Status(
            "Not checked in yet",
            if (cfg.hasOffice) "From $start it looks for the office every ${cfg.pollMin} min" +
                (if (cfg.fallback) ", and checks in at $deadline wherever you are" else " until $deadline")
            else "Checks in at $deadline (set the office location to check in on arrival)",
            Tone.WAIT,
        )
        ui.now < Plan.deadline(date, cfg) -> Status(
            "Looking for the office",
            if (cfg.fallback) "Checks in as soon as you're there, or at $deadline wherever you are" else "Checks in as soon as you're there, until $deadline",
            Tone.WAIT,
        )
        else -> Status("Not checked in", if (cfg.fallback) "Retrying for a while after $deadline" else "The deadline has passed", Tone.BAD)
    }
}

@Composable
private fun TodayCard(ui: HomeUi, act: HomeActions) {
    val s = statusOf(ui)
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (s.tone) {
        Tone.GOOD -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        Tone.BAD -> scheme.errorContainer to scheme.onErrorContainer
        Tone.WAIT -> scheme.primaryContainer to scheme.onPrimaryContainer
        Tone.OFF -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Card(colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg), shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Today, ${ui.now.toLocalDate().format(DateTimeFormatter.ofPattern("EEE d MMM"))}", style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (s.tone) {
                    Tone.GOOD -> Icon(Icons.Filled.CheckCircle, null, Modifier.size(28.dp))
                    Tone.BAD -> Icon(Icons.Filled.Warning, null, Modifier.size(28.dp))
                    Tone.WAIT -> if (ui.running) CircularProgressIndicator(Modifier.size(24.dp), color = fg, strokeWidth = 3.dp)
                    else Icon(Icons.Filled.DateRange, null, Modifier.size(28.dp))
                    Tone.OFF -> Icon(Icons.Filled.Info, null, Modifier.size(28.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(s.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(s.detail, style = MaterialTheme.typography.bodyMedium)
            ui.state.nextAlarmAt?.let { at ->
                val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault())
                val whenText = if (t.toLocalDate() == ui.now.toLocalDate()) t.format(timeFmt)
                else t.format(DateTimeFormatter.ofPattern("EEE h:mm a"))
                Text("Next look: $whenText", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = act.checkInNow, enabled = !ui.running) { Text(if (ui.day.done) "Check in again" else "Check in now") }
                if (!ui.day.done) OutlinedButton(onClick = act.toggleSkip) { Text(if (ui.day.skipped) "Don't skip today" else "Skip today") }
            }
        }
    }
}

// ---------- setup ----------

@Composable
private fun SetupCard(ui: HomeUi, act: HomeActions) {
    val cfg = ui.state.config
    val p = ui.perms
    val todo = buildList<Triple<String, String, Pair<String, () -> Unit>?>> {
        if (cfg.email.isBlank() || ui.state.passwordEnc == null)
            add(Triple("Add your Razorpay login", "Email and password, below. They stay on this phone.", null))
        if (!cfg.hasOffice)
            add(Triple("Set the office location", "Do this once while you're at the office.", "I'm at the office" to act.setOfficeHere))
        if (!p.notifications)
            add(Triple("Allow notifications", "To tell you when you're checked in, or when it needs you.", "Allow" to act.askNotifications))
        if (!p.location)
            add(Triple("Allow location", "To know when you've reached the office.", "Allow" to act.askLocation))
        else if (!p.backgroundLocation)
            add(Triple("Allow location all the time", "The check runs while the app is closed. Pick \"Allow all the time\".", "Open" to act.askBackgroundLocation))
        if (!p.otpReader)
            add(Triple("Let it read the OTP", "Turn on notification access so it can read Razorpay's OTP from the Gmail notification. " +
                "If Android says it's restricted: App info → ⋮ → Allow restricted settings, then try again.", "Turn on" to act.openOtpAccess))
        if (!p.battery)
            add(Triple("Don't let Android pause it", "Battery optimisation can delay the morning alarms.", "Allow" to act.askBattery))
    }
    if (todo.isEmpty()) return
    Section("Finish setting up", Icons.Filled.Warning) {
        todo.forEachIndexed { i, (title, why, button) ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (button != null) {
                    Spacer(Modifier.width(8.dp))
                    if (button.first == "I'm at the office" && ui.locating) CircularProgressIndicator(Modifier.size(24.dp))
                    else FilledTonalButton(onClick = button.second) { Text(button.first) }
                }
            }
        }
    }
}

// ---------- account ----------

@Composable
private fun AccountCard(ui: HomeUi, act: HomeActions) {
    val cfg = ui.state.config
    var email by remember(cfg.email) { mutableStateOf(cfg.email) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    val saved = ui.state.passwordEnc != null
    Section("Razorpay login", Icons.Filled.Lock) {
        OutlinedTextField(
            value = email, onValueChange = { email = it; act.setConfig { c -> c.copy(email = it.trim()) } },
            label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        )
        if (saved && !editing) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Password saved, encrypted on this phone", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { editing = true }) { Text("Change") }
            }
        } else {
            OutlinedTextField(
                value = password, onValueChange = { password = it },
                label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { act.savePassword(password); password = ""; editing = false }, enabled = password.isNotEmpty()) { Text("Save password") }
                if (saved) TextButton(onClick = { password = ""; editing = false }) { Text("Cancel") }
            }
        }
        GmailOtpRows(ui, act)
        Text(
            when {
                ui.state.gmailPassEnc != null -> "When Razorpay asks for an OTP, it's read from your Gmail inbox. "
                ui.autoOtp -> "The OTP is read from Razorpay's email notification. "
                else -> "If Razorpay asks for an OTP, a notification pops up: type the code from the email into it. "
            } + "A test run logs in and finds the check-in button without tapping it.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = act.testRun) { Text("Test run") }
            OutlinedButton(onClick = act.openRazorpay) { Text("Open Razorpay") }
        }
    }
}

@Composable
private fun GmailOtpRows(ui: HomeUi, act: HomeActions) {
    var gmail by remember { mutableStateOf("") }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Read the OTP from Gmail", style = MaterialTheme.typography.titleSmall)
    if (ui.state.gmailPassEnc != null) {
        Text("Gmail app password saved, encrypted on this phone", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = act.testGmail, enabled = !ui.testingGmail) { Text(if (ui.testingGmail) "Checking…" else "Check Gmail") }
            TextButton(onClick = { act.saveGmailPassword("") }) { Text("Remove") }
        }
    } else {
        Text(
            "Optional. Turn on 2-Step Verification, create an app password at myaccount.google.com/apppasswords " +
                "and paste it here. The email above must be that Gmail address.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = gmail, onValueChange = { gmail = it },
            label = { Text("Gmail app password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Button(onClick = { act.saveGmailPassword(gmail); gmail = "" }, enabled = gmail.isNotBlank()) { Text("Save app password") }
    }
}

// ---------- office ----------

@Composable
private fun OfficeCard(ui: HomeUi, act: HomeActions) {
    val cfg = ui.state.config
    Section("Office", Icons.Filled.LocationOn) {
        Text(
            if (cfg.hasOffice) "Set to %.5f, %.5f".format(Locale.US, cfg.officeLat, cfg.officeLng)
            else "Not set. Until it is, check-in happens only at the deadline.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = act.setOfficeHere, enabled = !ui.locating) {
                Text(if (cfg.hasOffice) "Move it to where I am now" else "I'm at the office: set it here")
            }
            if (ui.locating) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(Modifier.size(22.dp)) }
        }
        Text("Counts as at the office within ${cfg.radiusM} m", style = MaterialTheme.typography.bodyMedium)
        var radius by remember(cfg.radiusM) { mutableStateOf(cfg.radiusM.toFloat()) }
        Slider(
            value = radius, onValueChange = { radius = it },
            onValueChangeFinished = { act.setConfig { c -> c.copy(radiusM = (radius / 50).toInt() * 50) } },
            valueRange = 100f..1000f, steps = 17,
        )
    }
}

// ---------- schedule ----------

@Composable
private fun ScheduleCard(ui: HomeUi, act: HomeActions) {
    val cfg = ui.state.config
    var picking by remember { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    Section("Schedule", Icons.Filled.DateRange) {
        SwitchRow("Automatic check-in", "Look for the office every morning", cfg.enabled) { on -> act.setConfig { it.copy(enabled = on) } }
        TimeRow("Start looking at", minutes(cfg.startMin)) { picking = "start" }
        TimeRow("Deadline", minutes(cfg.deadlineMin)) { picking = "deadline" }
        SwitchRow(
            "At the deadline, check in anyway",
            "Even if you're not near the office. Off: just remind you.",
            cfg.fallback,
        ) { on -> act.setConfig { it.copy(fallback = on) } }
        Text("Work days", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DayOfWeek.values().forEach { dow ->
                val on = dow.value in cfg.days
                FilterChip(
                    selected = on,
                    onClick = { act.setConfig { c -> c.copy(days = if (on) c.days - dow.value else c.days + dow.value) } },
                    label = { Text(dow.getDisplayName(TextStyle.SHORT, Locale.getDefault())) },
                )
            }
        }

        Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Advanced", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(if (advanced) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
        }
        if (advanced) {
            Text("Look every ${cfg.pollMin} min", style = MaterialTheme.typography.bodyMedium)
            var poll by remember(cfg.pollMin) { mutableStateOf(cfg.pollMin.toFloat()) }
            Slider(value = poll, onValueChange = { poll = it }, onValueChangeFinished = { act.setConfig { c -> c.copy(pollMin = poll.toInt()) } },
                valueRange = 2f..15f, steps = 12)
            var url by remember(cfg.url) { mutableStateOf(cfg.url) }
            OutlinedTextField(url, { url = it; act.setConfig { c -> c.copy(url = it.trim()) } }, Modifier.fillMaxWidth(),
                label = { Text("Razorpay page to open") }, singleLine = true)
            var words by remember(cfg.buttons) { mutableStateOf(cfg.buttons) }
            OutlinedTextField(words, { words = it; act.setConfig { c -> c.copy(buttons = it) } }, Modifier.fillMaxWidth(),
                label = { Text("Check-in button says") }, supportingText = { Text("Comma separated. Case and dashes don't matter.") })
            SwitchRow("Use the desktop site", "Try this if the test run can't find the button", cfg.desktopSite) { on ->
                act.setConfig { it.copy(desktopSite = on) }
            }
        }
    }

    picking?.let { which ->
        val m = if (which == "start") cfg.startMin else cfg.deadlineMin
        val state = rememberTimePickerState(m / 60, m % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    val v = state.hour * 60 + state.minute
                    act.setConfig { c -> if (which == "start") c.copy(startMin = v) else c.copy(deadlineMin = v) }
                    picking = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
            title = { Text(if (which == "start") "Start looking at" else "Deadline") },
            text = { TimePicker(state = state) },
        )
    }
}

// ---------- activity ----------

@Composable
private fun ActivityCard(ui: HomeUi) {
    val lines = ui.state.log.takeLast(15).reversed()
    if (lines.isEmpty()) return
    Section("Activity", Icons.Filled.Info) {
        val today = LocalDate.now()
        lines.forEach { line ->
            val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(line.at), ZoneId.systemDefault())
            val stamp = if (t.toLocalDate() == today) t.format(timeFmt) else t.format(DateTimeFormatter.ofPattern("d MMM h:mm a"))
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(stamp, Modifier.width(92.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(line.text, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// ---------- run details ----------

/** Every step of the latest runs, to work out exactly what went wrong. Tap a run to open it. */
@Composable
private fun RunsCard(ui: HomeUi, act: HomeActions) {
    val runs = ui.state.runs.reversed()
    if (runs.isEmpty()) return
    var open by rememberSaveable { mutableStateOf<Long?>(runs.first().at) }
    Section("Run details", Icons.Filled.Info) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Every step of the last ${runs.size} runs. Tap one to open it.", Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(onClick = act.shareRuns) { Text("Share") }
        }
        runs.forEach { run ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(run.at), ZoneId.systemDefault())
            Row(
                Modifier.fillMaxWidth().clickable { open = if (open == run.at) null else run.at }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("${t.format(DateTimeFormatter.ofPattern("EEE h:mm a"))} · ${run.kind}", style = MaterialTheme.typography.titleSmall)
                    Text(run.result.ifBlank { "unfinished" }, style = MaterialTheme.typography.bodySmall,
                        color = if (run.result.startsWith("failed") || run.result.startsWith("crashed")) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (open == run.at) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
            }
            if (open == run.at) run.lines.forEach { line ->
                val lt = LocalDateTime.ofInstant(Instant.ofEpochMilli(line.at), ZoneId.systemDefault())
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(lt.format(DateTimeFormatter.ofPattern("h:mm:ss")), Modifier.width(64.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(line.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

// ---------- pieces ----------

@Composable
private fun Section(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.fillMaxWidth().padding(PaddingValues(18.dp)), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
private fun TimeRow(title: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Box { OutlinedButton(onClick = onClick) { Text(value) } }
    }
}
