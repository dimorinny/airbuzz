package com.davort.airbuzz.ui

import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.text.style.LineBreak
import android.provider.Settings as SystemSettings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.res.painterResource
import com.davort.airbuzz.R
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineStart
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davort.airbuzz.Engine
import com.davort.airbuzz.band.BandResult
import com.davort.airbuzz.data.Entry
import com.davort.airbuzz.data.Kind
import com.davort.airbuzz.rules.Settings
import com.davort.airbuzz.rules.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sin

@Composable
fun SettingsScreen(engine: Engine, s: Settings, go: (Screen) -> Unit) {
    val a = LocalAirColors.current
    val context = LocalContext.current
    val band by engine.state.collectAsStateWithLifecycle()
    val entries by engine.log.entries.collectAsStateWithLifecycle()
    val version = remember { appVersion(context) }
    val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    Page {
        ScreenBar("Settings", onBack = { go(Screen.HOME) }, close = true)
        Card {
            Label("Strength")
            StrengthTiles(s.strong) { strong -> engine.store.update { it.copy(strong = strong) } }
            Text("Strong uses more battery and also sets your Fitbit Air’s alarm strength.", style = Type.small, color = a.muted)
        }
        Group(listOf({
            GroupRow({ go(Screen.APPEARANCE) }) {
                CurveIcon(Curve.PALETTE, 20.dp, a.muted, 1.8f, Modifier.align(Alignment.Top).padding(top = 2.dp))
                TwoLine("Appearance", Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Sub(when (s.theme) { ThemeMode.SYSTEM -> "System"; ThemeMode.LIGHT -> "Light"; ThemeMode.DARK -> "Dark" })
                        HGap(6)
                        Dot(a.accent)
                    }
                }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            }
        }, {
            val resumed = rememberResumeTick()
            val missed = remember(resumed) { missedAlertsLabel(context) }
            GroupRow({ context.startActivity(Intent(SystemSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(SystemSettings.EXTRA_CHANNEL_ID, MISSED_CHANNEL)) }) {
                CurveIcon(Curve.BELL_DOT, 20.dp, a.muted, 1.8f, Modifier.align(Alignment.Top).padding(top = 2.dp))
                TwoLine("Missed alerts", Modifier.weight(1f)) { Sub(missed) }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            }
        }, {
            GroupRow({ engine.store.update { it.copy(buzzOnReconnect = !it.buzzOnReconnect) } }) {
                CurveIcon(Curve.LINK, 20.dp, a.muted, 1.8f, Modifier.align(Alignment.Top).padding(top = 2.dp))
                TwoLine("Buzz on reconnect", Modifier.weight(1f)) {
                    Sub("Deliver unread missed alerts when your Fitbit Air returns")
                }
                AirSwitch(
                    s.buzzOnReconnect,
                    { on -> engine.store.update { it.copy(buzzOnReconnect = on) } },
                    Modifier.semantics { contentDescription = "Buzz on reconnect switch" },
                )
            }
        }))
        Group(listOf<@Composable () -> Unit>(
            { GroupRow({ go(Screen.SETUP) }) {
                CurveIcon(Curve.LIST_CHECKS, 20.dp, a.muted, 1.8f, Modifier.align(Alignment.Top).padding(top = 2.dp))
                TwoLine("Setup checklist", Modifier.weight(1f)) { Sub("Permissions and background") }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            } },
            { GroupRow({ shareLog(context, engine) }) {
                CurveIcon(Curve.SHARE, 20.dp, a.muted, 1.8f, Modifier.align(Alignment.Top).padding(top = 2.dp))
                TwoLine("Share log", Modifier.weight(1f)) { Sub("When something didn’t buzz") }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            } },
            { GroupRow({ go(Screen.ABOUT) }) {
                CurveIcon(Curve.INFO, 20.dp, a.muted, 1.8f, Modifier.align(Alignment.Top).padding(top = 2.dp))
                TwoLine("About", Modifier.weight(1f)) { Sub("Version $version · GPL-3.0") }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            } },
        ) + listOfNotNull<@Composable () -> Unit>(
            // A testing aid: release builds leave it out, and the Setup checklist covers the same ground there.
            if (debuggable) ({ GroupRow({ engine.store.update { it.copy(onboarded = false) }; go(Screen.HOME) }) {
                TwoLine("Show onboarding again", Modifier.weight(1f)) { Sub("For testing · keeps your settings") }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            } }) else null,
        ))
        Spacer(Modifier.weight(1f))
        val battery by engine.battery.collectAsStateWithLifecycle()
        val now = rememberNow()
        Group(listOf({
            // The battery takes its own full-width line under the row: beside the Test pill it wouldn't fit at 360 dp.
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TwoLine("Google Fitbit Air", Modifier.weight(1f)) {
                        Sub(lastReached(band.lastReachedAt, entries)?.let { "Last buzz ${timeOf(it)}" } ?: "No buzz yet")
                    }
                    Pill("Test", { go(Screen.TEST) }, filled = false, small = true)
                }
                Gap(2)
                BatteryLine(battery, now)
            }
        }))
    }
}

/** The id of the channel the app thread's Notifications uses when an alert didn't reach the Air. */
private const val MISSED_CHANNEL = "missed"

/** How the Missed alerts notification arrives, in the words of Android's own channel page (issue #2). */
private fun missedAlertsLabel(context: Context): String {
    val nm = context.getSystemService(NotificationManager::class.java)
    if (!nm.areNotificationsEnabled()) return "Off"
    return when (nm.getNotificationChannel(MISSED_CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_HIGH) {
        NotificationManager.IMPORTANCE_NONE -> "Off"
        NotificationManager.IMPORTANCE_MIN, NotificationManager.IMPORTANCE_LOW -> "Silent"
        NotificationManager.IMPORTANCE_DEFAULT -> "Sound"
        else -> "Pop-up with sound"
    }
}

fun appVersion(context: Context): String? = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()

/** One entry on the Licences page, with the texts it shows, as (heading, asset under legal/). */
data class Licence(val name: String, val licence: String, val texts: List<Pair<String, String>>)

private const val APACHE = "licenses/Apache-2.0.txt"

/** Everything AirBuzz ships under its own licence (THIRD_PARTY_NOTICES.md), read from the app's legal/ assets. */
val Licences = listOf(
    Licence("AirBuzz", "GPL-3.0 · with additional terms", listOf("Notice" to "NOTICE.md", "Licence" to "LICENSE")),
    Licence("Third-party notices", "Who made what, and where", listOf("Notices" to "THIRD_PARTY_NOTICES.md")),
    Licence("Golden Gate", "Apache-2.0 · with notice", listOf("Notice" to "licenses/golden-gate-NOTICE.txt",
        "Copyright" to "licenses/golden-gate-Apache-2.0.txt", "Licence" to APACHE)),
    Licence("Mbed TLS", "Apache-2.0", listOf("Licence" to "licenses/mbedtls-LICENSE.txt")),
    Licence("lwIP", "BSD 3-Clause", listOf("Licence" to "licenses/lwip-BSD.txt")),
    Licence("fitbit-air", "MIT", listOf("Licence" to "licenses/fitbit-air-MIT.txt")),
    Licence("libphonenumber", "Apache-2.0", listOf("Licence" to APACHE)),
    Licence("AndroidX, Compose, RxJava", "Apache-2.0", listOf("Licence" to APACHE)),
    Licence("OkHttp, Okio, Timber, RxAndroid, AndroidX Annotation", "Apache-2.0", listOf("Licence" to APACHE)),
    Licence("Google Sans Flex, Google Sans Code", "SIL OFL 1.1",
        listOf("Google Sans Flex" to "licenses/GoogleSansFlex-OFL.txt", "Google Sans Code" to "licenses/GoogleSansCode-OFL.txt")),
    Licence("Geist Pixel", "SIL OFL 1.1", listOf("Licence" to "licenses/GeistPixel-OFL.txt")),
    Licence("Lucide icons", "ISC · Feather icons MIT", listOf("Licence" to "licenses/Lucide-ISC.txt")),
    Licence("Material Symbols", "Apache-2.0", listOf("Licence" to APACHE)),
)

/** A phone with no browser has nothing to open a link with; the tap then does nothing rather than crash the app. */
private fun openWeb(context: Context, url: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) {}
}

/** About (Paper lane 05): the app, its licence, the source, the privacy policy, the terms and the licences it ships. */
@Composable
fun AboutScreen(go: (Screen) -> Unit, onBack: () -> Unit) {
    val a = LocalAirColors.current
    val context = LocalContext.current
    Page {
        ScreenBar("About", onBack = onBack)
        Card(gap = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // The launcher icon: its foreground layer on the icon's near-black, in a circle.
                Box(Modifier.size(64.dp).clip(CircleShape).background(Color(0xFF0E100C)), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.requiredSize(96.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("AirBuzz", style = Type.heading, color = a.ink)
                    Label("Version ${appVersion(context)}")
                    // Its own line: "Version 0.6.10 · GPL-3.0 · © 2026 Misek AB" is wider than a 360 dp phone allows.
                    Label("© 2026 Misek AB")
                }
            }
            Text("Free software under GPL-3.0. You can use, study, share and change it. It comes with no warranty.",
                style = Type.small.copy(lineBreak = LineBreak.Heading), color = a.ink)
        }
        Group(listOf(
            { GroupRow({ openWeb(context, "https://github.com/davort/airbuzz") }) {
                TwoLine("Source code", Modifier.weight(1f)) { Label("github.com/davort/airbuzz") }
                GlyphIcon(Glyph.OUT, 22.dp, a.muted)
            } },
            { GroupRow({ openWeb(context, "https://airbuzz.me/privacy") }) {
                TwoLine("Privacy policy", Modifier.weight(1f)) { Sub("Kept on your phone") }
                GlyphIcon(Glyph.OUT, 22.dp, a.muted)
            } },
            { GroupRow({ openWeb(context, "https://airbuzz.me/terms") }) {
                TwoLine("Terms of use", Modifier.weight(1f)) { Sub("Free and provided as is") }
                GlyphIcon(Glyph.OUT, 22.dp, a.muted)
            } },
            { GroupRow({ go(Screen.LICENCES) }) {
                TwoLine("Open-source licences", Modifier.weight(1f)) { Sub("AirBuzz and what it uses") }
                GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
            } },
        ))
        Spacer(Modifier.weight(1f))
        Text("Works with Google Fitbit Air. Not made by, endorsed by or affiliated with Google or Fitbit.", style = Type.small, color = a.muted)
        Text("It talks to the Fitbit Air over an unofficial protocol, so a firmware update could stop it working.", style = Type.small, color = a.muted)
    }
}

@Composable
fun LicencesScreen(open: (Int) -> Unit, onBack: () -> Unit) {
    val a = LocalAirColors.current
    val row = { i: Int -> @Composable {
        GroupRow({ open(i) }) {
            TwoLine(Licences[i].name, Modifier.weight(1f)) { Label(Licences[i].licence) }
            GlyphIcon(Glyph.CHEVRON, 22.dp, a.muted)
        }
    } }
    Page {
        ScreenBar("Licences", onBack = onBack)
        Text("AirBuzz is free software under GPL-3.0. It builds on the work below, each under its own licence.", style = Type.small, color = a.muted)
        Group((0..1).map(row))
        Group((2..8).map(row))
        Group((9..Licences.lastIndex).map(row))
    }
}

@Composable
fun LicenceScreen(l: Licence, onBack: () -> Unit) {
    val a = LocalAirColors.current
    val context = LocalContext.current
    val texts = remember(l) { l.texts.map { (heading, file) -> heading to context.assets.open("legal/$file").bufferedReader().use { it.readText() }.trim() } }
    Page {
        ScreenBar(l.name, onBack = onBack)
        Label(l.licence, Modifier.padding(start = 4.dp))
        Card(gap = 12.dp) {
            texts.forEachIndexed { i, (heading, body) ->
                if (texts.size > 1) Label(heading, if (i > 0) Modifier.padding(top = 8.dp) else Modifier)
                Text(body, style = Type.label.copy(letterSpacing = 0.sp, lineHeight = 18.sp), color = a.ink)
            }
        }
    }
}

@Composable
fun AppearanceScreen(engine: Engine, s: Settings, onBack: () -> Unit) {
    val a = LocalAirColors.current
    Page(gap = 10.dp) {
        ScreenBar("Appearance", onBack = onBack)
        Label("Theme", Modifier.padding(start = 4.dp, top = 8.dp))
        Group(listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark").map { (mode, name) ->
            @Composable {
                GroupRow({ engine.store.update { it.copy(theme = mode) } }) {
                    Mark(s.theme == mode, radio = true)
                    TwoLine(name, Modifier.weight(1f), if (mode == ThemeMode.SYSTEM) ({ Sub("Follows your phone · now ${if (a.dark) "dark" else "light"}") }) else null)
                }
            }
        })
        Label("Accents", Modifier.padding(start = 4.dp, top = 8.dp))
        AccentCard(dark = false, s.lightAccent) { i -> engine.store.update { it.copy(lightAccent = i) } }
        AccentCard(dark = true, s.darkAccent) { i -> engine.store.update { it.copy(darkAccent = i) } }
        Spacer(Modifier.weight(1f))
        Text("Each mode keeps its own accent. The greys take a hint of it.", style = Type.small, color = a.muted)
    }
}

@Composable
fun AccentCard(dark: Boolean, selected: Int, onSelect: (Int) -> Unit) {
    val a = LocalAirColors.current
    val accents = if (dark) DarkAccents else LightAccents
    val chosen = accents.getOrElse(selected) { accents[0] }
    Card(gap = 12.dp) {
        LabelRow("Accent in ${if (dark) "dark" else "light"}") { Label(chosen.name) }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            accents.forEachIndexed { i, acc ->
                val on = i == selected
                Box(
                    Modifier.size(40.dp)
                        .drawBehind {
                            if (on) {
                                drawCircle(a.ink, size.minDimension / 2 + 5.dp.toPx())
                                drawCircle(a.surface, size.minDimension / 2 + 3.dp.toPx())
                            }
                        }
                        .clip(CircleShape).background(acc.color)
                        .clickable(role = Role.RadioButton) { onSelect(i) }
                        .semantics { contentDescription = acc.name + if (on) ", selected" else "" },
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) GlyphIcon(Glyph.CHECK, 20.dp, if (dark) Color(0xFF0E0F10) else Color.White)
                }
            }
        }
        // The preview is drawn in that mode's own colours, so both accents can be judged from either mode.
        val preview = airColors(dark, chosen.color)
        CompositionLocalProvider(LocalAirColors provides preview) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.NOTE)).background(preview.bg)
                .border(1.dp, preview.line, RoundedCornerShape(Radius.NOTE)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Sentence(listOf(Part.Words("When"), Part.Blank("Preview", "Mum and Ana") {}, Part.Words("call")))
            }
        }
    }
}

/** One line of Test buzz's details, from the band's own timings. */
data class Step(val name: String, val text: String, val endMs: Long?, val bad: Boolean = false)

fun testSteps(r: BandResult?, buzzedMs: Long?, livePhases: Map<String, Long> = emptyMap(), liveLink: String? = null): List<Step> {
    val p = r?.phases ?: livePhases
    val open = (r?.link ?: liveLink) == "open"
    val ends = listOf(p["subscribed"] ?: p["connected"] ?: if (open) 0L else null, p["quiet"], p["session"], buzzedMs ?: p["buzzed"])
    val names = listOf("Found your Fitbit Air", "Google Health paused", "Secure connection", "Buzz sent")
    var prev = 0L
    var failureShown = false
    return names.mapIndexed { i, name ->
        val end = ends[i]
        when {
            end != null -> Step(name, if (i == 0 && open) "Open link" else seconds(end - prev), end).also { prev = end }
            r != null && r.taps == 0 && !failureShown -> { failureShown = true; Step(name, "Failed", r.totalMs, bad = true) }
            else -> Step(name, "—", null)
        }
    }
}

/**
 * Test buzz in Settings. Its readout is [TestBuzzReadout], which onboarding's last step shares (issue #22); the
 * title and the buttons stay put, and everything between them scrolls, so a note that arrives late or a short screen
 * never pushes the buttons off. It fades out at both ends, as in the sheets.
 */
@Composable
fun TestBuzzScreen(engine: Engine, onBack: () -> Unit) {
    val a = LocalAirColors.current
    val run by engine.test.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // A finished run from a Try in a sheet isn't this screen's; start clean.
    LaunchedEffect(Unit) { engine.clearTest() }
    DisposableEffect(Unit) { onDispose { engine.clearTest() } }
    val r = run?.result
    val buzzedMs = run?.buzzedMs
    val connecting = run != null && buzzedMs == null && r == null
    val failed = r != null && r.taps == 0
    var didNotFeel by remember { mutableStateOf(false) }

    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().padding(bottom = 20.dp)) {
        Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp)) { ScreenBar("Test buzz", onBack = onBack) }
        Column(Modifier.weight(1f).fillMaxWidth().edgeFades(scroll, a.bg).verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            TestBuzzReadout(engine, button = "Test")
        }
        Box(Modifier.padding(horizontal = 20.dp)) {
            when {
                connecting -> Pill("Connecting…", {}, Modifier.fillMaxWidth(), enabled = false)
                failed -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Try again", { engine.clearTest(); engine.testBuzz() }, Modifier.weight(1f))
                    Pill("Share log", { shareLog(context, engine) }, Modifier.weight(1f), filled = false)
                }
                // Ask as soon as the buzz lands; the hand-off to Google Health that follows takes up to a few seconds (issue #12).
                (buzzedMs != null || r != null) && !didNotFeel -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Did your Fitbit Air buzz?", style = Type.bodyMedium, color = a.ink)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Yes", onBack, Modifier.weight(1f))
                        Pill("No", { didNotFeel = true }, Modifier.weight(1f), filled = false)
                    }
                }
                buzzedMs != null || r != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("The Fitbit Air confirmed the buzz, so its motor was asked to run. Try Strong in Settings, and check your Fitbit Air is snug on your wrist.",
                        style = Type.small, color = a.muted)
                    // A new test can start only once the hand-off has finished and the result is in.
                    Pill("Test again", { didNotFeel = false; engine.clearTest(); engine.testBuzz() }, Modifier.fillMaxWidth(), enabled = r != null)
                }
                else -> Pill("Test", { engine.testBuzz() }, Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * Test buzz's readout (decision 38): the pebble beside the time, one sentence, the timeline and the steps. Grey rings
 * pulse while AirBuzz connects; when the Air confirms the buzz, the capsule shakes, accent rings appear and stay, and
 * the phone gives one haptic tap. [button] is the label of the button that starts a test on the screen showing it.
 */
@Composable
fun TestBuzzReadout(engine: Engine, button: String) {
    val a = LocalAirColors.current
    val run by engine.test.collectAsStateWithLifecycle()
    val view = LocalView.current
    val context = LocalContext.current
    val reduceMotion = remember {
        SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val shake = remember { Animatable(0f) }
    val wave = remember { Animatable(0f) }
    val buzzedMs = run?.buzzedMs
    // On the buzz: one ring leaves the pebble (520 ms) while it twitches twice (2 × 140 ms), decision 40.
    LaunchedEffect(buzzedMs) {
        if (buzzedMs != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            if (!reduceMotion) {
                launch { wave.snapTo(0f); wave.animateTo(1f, tween(520, easing = Motion.Out)) }
                shake.snapTo(0f); shake.animateTo(1f, tween(280, easing = LinearEasing))
            } else { shake.snapTo(1f); wave.snapTo(1f) }
        }
    }
    val r = run?.result
    val connecting = run != null && buzzedMs == null && r == null
    val failed = r != null && r.taps == 0
    val elapsed by produceState(0L, run?.startedAt, connecting) {
        val started = run?.startedAt ?: return@produceState
        while (connecting) { value = SystemClock.elapsedRealtime() - started; delay(100) }
    }
    val steps = testSteps(r, buzzedMs, run?.phases.orEmpty(), run?.link)
    val grade = buzzedMs?.let(::gradeOf)
    // A slow buzz still worked, so its number is ink, not warn (issue #13).
    val buzzColor = if (grade == Grade.SLOW) a.ink else a.accent

    Row(verticalAlignment = Alignment.CenterVertically) {
        // The capsule twitches on the buzz: two 1.5 dp wobbles.
        val shift = if (shake.value in 0.001f..0.999f) sin(shake.value * 4f * Math.PI.toFloat()) * with(LocalDensity.current) { 1.5.dp.toPx() } else 0f
        // Room for the rings, which reach 18 dp past the capsule, so they stay inside the page margin.
        Box(Modifier.padding(18.dp)) {
            AirPebble(80.dp, when { buzzedMs != null -> Buzz.TAPPED; connecting -> Buzz.CONNECTING; else -> Buzz.REST }, shift,
                if (buzzedMs != null) "Your Fitbit Air buzzed" else if (connecting) "Connecting to your Fitbit Air" else "Your Fitbit Air", wave.value)
        }
        HGap(12)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label("Time to buzz")
            val (time, color) = when {
                buzzedMs != null -> seconds(buzzedMs).removeSuffix(" s") to buzzColor
                connecting -> seconds(elapsed).removeSuffix(" s") to a.ink
                failed -> seconds(r?.totalMs).removeSuffix(" s") to a.warn
                else -> "0.0" to a.muted
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(time, style = Type.number(56, 64), color = color)
                HGap(4)
                Text("s", style = Type.title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight(400)), color = color, modifier = Modifier.padding(bottom = 8.dp))
            }
            when {
                grade != null -> Label("${grade.word} · buzzed ${tapsWord(r?.taps ?: 1)}", color = buzzColor)
                connecting -> Label("Connecting")
                failed -> Label("No buzz", color = a.warn)
                else -> Label("Ready")
            }
        }
    }
    Text(when {
        grade != null -> "Your Fitbit Air buzzed ${seconds(buzzedMs)} after you pressed $button. ${grade.sentence}"
        connecting -> "Connecting to your Fitbit Air…"
        failed -> "Couldn’t reach your Fitbit Air. ${r?.message ?: ""}".trim()
        else -> "Press $button to buzz your Fitbit Air once and see how long it takes. Under ${EXCELLENT_MS / 1000} s is excellent, under ${GOOD_MS / 1000} s is good."
    }, style = Type.body, color = a.ink)
    Timeline(steps, if (connecting) elapsed else null, buzzedMs ?: if (failed) r?.totalMs else null, failed)
    StepList(steps, if (connecting) elapsed else null)
    // A wrong key alone is normal on a new secure session; only a lost race means Google Health had the Fitbit Air.
    if (r != null && r.lostRaces > 0)
        Text("Google Health was using your Fitbit Air, so AirBuzz waited and tried again.", style = Type.small, color = a.muted)
}

/**
 * Test buzz's steps, always shown and filled in as they happen. Each mark has the ink of its stretch of the timeline
 * above (Buzz sent in the accent); the step under way counts up while AirBuzz connects.
 */
@Composable
fun StepList(steps: List<Step>, liveMs: Long?) {
    val a = LocalAirColors.current
    val current = if (liveMs != null) steps.indexOfFirst { it.endMs == null } else -1
    val since = steps.take(current.coerceAtLeast(0)).mapNotNull { it.endMs }.lastOrNull() ?: 0L
    Column(Modifier.fillMaxWidth()) {
        steps.forEachIndexed { i, st ->
            val done = st.endMs != null
            val mark = when {
                st.bad -> a.warn
                i == 3 && done -> a.accent
                done || i == current -> a.ink.copy(alpha = listOf(1f, 0.6f, 0.35f, 1f)[i])
                else -> a.context
            }
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(a.line))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 3.dp, height = 14.dp).clip(RoundedCornerShape(1.dp)).background(mark))
                HGap(14)
                Text(st.name, style = Type.body, color = if (done || i == current || st.bad) a.ink else a.muted, modifier = Modifier.weight(1f))
                Label(if (i == current && liveMs != null) seconds(liveMs - since) else st.text,
                    color = when { st.bad -> a.warn; i == 3 && done -> a.accent; i == current -> a.ink; else -> a.muted })
            }
        }
    }
}

/**
 * Shares AirBuzz's own step log with the app version and phone model, for when something didn't buzz: the whole log
 * as a .txt file, and as text the newest lines that fit in 19,000 characters, for apps that take only text (a OnePlus
 * tester's share arrived cut at 20,000 characters, keeping only the oldest lines, 27 Nov).
 */
fun shareLog(context: android.content.Context, engine: Engine) {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    val header = "AirBuzz $version · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}"
    val full = engine.debug.text()
    val newest = engine.debug.newest(19_000)
    val text = if (newest.length == full.length) "$header\n$full\n" else "$header (newest lines; the whole log is in the file)\n$newest\n"
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching {
        val dir = java.io.File(context.cacheDir, "logs").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val name = "AirBuzz-$version-${android.os.Build.MANUFACTURER}-${android.os.Build.MODEL}.txt".replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = java.io.File(dir, name).apply { writeText("$header\n$full\n") }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.logs", file)
        intent.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = android.content.ClipData.newUri(context.contentResolver, name, uri)
    }
    context.startActivity(Intent.createChooser(intent, "Share log"))
}

/**
 * Test buzz's bands follow [Engine.OPEN_LINK] (Davor, 18 Nov): with the link kept open a buzz needs no connect, so 3 s
 * is excellent and 5 s good; with each buzz connecting afresh (3–10 s measured), 5 s is excellent and 10 s good.
 */
val EXCELLENT_MS = if (Engine.OPEN_LINK) 3000L else 5000L
val GOOD_MS = if (Engine.OPEN_LINK) 5000L else 10_000L
/** The timeline's length: a little past Good, so a slow buzz still lands on it. */
private val SPAN_MS = if (Engine.OPEN_LINK) 8000L else 12_000L

/** Test buzz's grade for a time to tap (issue #13), judged on the tenth of a second the screen shows. */
enum class Grade(val word: String, val sentence: String) {
    EXCELLENT("Excellent", "Under ${EXCELLENT_MS / 1000} s is excellent."),
    // A no-break space keeps "excellent." from ending alone on a line.
    GOOD("Good", "Under ${GOOD_MS / 1000} s is good; under ${EXCELLENT_MS / 1000} s is\u00A0excellent."),
    SLOW("Slow", if (Engine.OPEN_LINK) "That’s slower than usual. The first buzz after a while takes longest, so test again."
        else "That’s slower than usual. Google Health may have been syncing with it, so test again."),
}

fun gradeOf(ms: Long): Grade {
    val shown = (ms + 50) / 100 * 100
    return when { shown <= EXCELLENT_MS -> Grade.EXCELLENT; shown <= GOOD_MS -> Grade.GOOD; else -> Grade.SLOW }
}

/**
 * 0 to [SPAN_MS], with the Excellent and Good bands shaded, the steps drawn as fading ink, and Buzz sent in the accent
 * up to the buzz mark (issue #14). A tick for each second; the axis numbers each second up to 8 s, every other second
 * on the longer 12 s line so they don't crowd, centred under their ticks. The grade is said above it.
 */
@Composable
fun Timeline(steps: List<Step>, liveMs: Long?, endMs: Long?, failed: Boolean) {
    val a = LocalAirColors.current
    Box(Modifier.fillMaxWidth().height(48.dp)) {
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val w = size.width
            fun x(ms: Long) = (ms / SPAN_MS.toFloat()).coerceIn(0f, 1f) * w
            // Light mode needs the stronger pair to show both bands on its pale background.
            val (excellent, good) = if (a.dark) a.tint to a.tint.copy(alpha = 0.5f) else a.tintStrong to a.tint
            drawRoundRect(excellent, Offset(0f, 4.dp.toPx()), Size(x(EXCELLENT_MS), 16.dp.toPx()), CornerRadius(2.dp.toPx()))
            drawRoundRect(good, Offset(x(EXCELLENT_MS), 4.dp.toPx()), Size(x(GOOD_MS) - x(EXCELLENT_MS), 16.dp.toPx()), CornerRadius(2.dp.toPx()))
            drawRect(a.line, Offset(0f, 11.dp.toPx()), Size(w, 2.dp.toPx()))
            if (liveMs != null) {
                drawRect(a.ink, Offset(0f, 9.dp.toPx()), Size(x(liveMs), 6.dp.toPx()))
            } else {
                var from = 0L
                steps.take(3).forEachIndexed { i, st ->
                    val to = st.endMs ?: return@forEachIndexed
                    if (to > from) drawRect(a.ink.copy(alpha = listOf(1f, 0.6f, 0.35f)[i]), Offset(x(from), 9.dp.toPx()), Size(x(to) - x(from), 6.dp.toPx()))
                    from = to
                }
                if (!failed && endMs != null && endMs > from) drawRect(a.accent, Offset(x(from), 9.dp.toPx()), Size(x(endMs) - x(from), 6.dp.toPx()))
            }
            for (s in 0..(SPAN_MS / 1000).toInt()) drawRect(a.muted, Offset((x(s * 1000L)).coerceAtMost(w - 1.dp.toPx()), 22.dp.toPx()), Size(1.dp.toPx(), 5.dp.toPx()))
            endMs?.let { drawRect(if (failed) a.warn else a.accent, Offset(x(it).coerceAtMost(w - 2.dp.toPx()), 0f), Size(2.dp.toPx(), 24.dp.toPx())) }
        }
        val secs = (SPAN_MS / 1000).toInt()
        val every = if (secs > 8) 2 else 1
        Layout({ for (s in 0..secs step every) Label("$s") }, Modifier.fillMaxWidth().offset(y = 30.dp)) { labels, constraints ->
            val placed = labels.map { it.measure(Constraints()) }
            val w = constraints.maxWidth.toFloat()
            val tick = 1.dp.toPx()
            layout(constraints.maxWidth, placed.maxOf { it.height }) {
                // The same x the Canvas draws each 1 dp tick at, so the last one stays inside the line.
                placed.forEachIndexed { i, p -> val s = i * every; p.place((minOf(w * s / secs.toFloat(), w - tick) + tick / 2 - p.width / 2f).roundToInt(), 0) }
            }
        }
    }
}

private val dayFormat = SimpleDateFormat("EEE d MMM", Locale.getDefault())

/** One day at a time (decision 32), totals in the top bar when they fit (decision 31), ignored alerts by source. */
@Composable
fun ActivityScreen(engine: Engine, open: (SheetKind) -> Unit, openChats: (String) -> Unit, onBack: () -> Unit) {
    val a = LocalAirColors.current
    val entries by engine.log.entries.collectAsStateWithLifecycle()
    val now = rememberNow()
    var daysAgo by remember { mutableIntStateOf(0) }
    var filter by remember { mutableIntStateOf(2) } // 0 all, 1 buzzed, 2 ignored
    val start = dayStart(daysAgo, now)
    val day = entries.filter { it.time in start until start + 86_400_000L && it.kind != Kind.TEST }
    val buzzed = day.count { it.fate == Fate.BUZZED }
    val ignored = day.count { it.fate == Fate.IGNORED }
    val word = when (daysAgo) { 0 -> "today"; 1 -> "yesterday"; else -> "on " + dayFormat.format(Date(start)) }
    val dayLabel = when (daysAgo) { 0 -> "Today · "; 1 -> "Yesterday · "; else -> "" } + dayFormat.format(Date(start))
    // Large text or a long title pushes the totals below the strip.
    val compact = LocalDensity.current.fontScale <= 1.15f
    // Changing day (Davor, 17 Nov): the strip follows the finger, with resistance where there is no day to go to. Let go
    // past a fifth of the width, or flick, and it slides out that way and the other day slides in from the far side;
    // otherwise it springs back. The day's words and list fade and drift with it, a little; the arrows do the same.
    val scope = rememberCoroutineScope()
    val shift = remember { Animatable(0f) }
    // While the finger drags, the day only dims a little, so it never vanishes under a long drag; it fades out on release.
    val fade = remember { Animatable(1f) }
    var width by remember { mutableIntStateOf(1) }
    fun settle() = scope.launch {
        launch { fade.animateTo(1f, tween(200, easing = Motion.Out)) }
        shift.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
    }
    fun go(older: Boolean) {
        if (!(if (older) daysAgo < 6 else daysAgo > 0)) { settle(); return }
        val dir = if (older) 1f else -1f
        scope.launch {
            val out = launch { fade.animateTo(0f, tween(120, easing = Motion.In)) }
            shift.animateTo(dir * maxOf(kotlin.math.abs(shift.value) + width * 0.1f, width * 0.4f), tween(120, easing = Motion.In))
            out.join()
            daysAgo += if (older) 1 else -1
            shift.snapTo(-dir * width * 0.25f)
            launch { fade.animateTo(1f, tween(220, easing = Motion.Out)) }
            shift.animateTo(0f, tween(260, easing = Motion.Out))
        }
    }
    val dayFade = Modifier.graphicsLayer { translationX = shift.value * 0.12f; alpha = fade.value }

    Page {
        ScreenBar("Activity", onBack = onBack) {
            if (compact) Box(dayFade) { Totals(buzzed, ignored, 28, 32, 16, Alignment.End) }
        }
        Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(dayLabel, Modifier.weight(1f).then(dayFade))
                // The targets touch, and the row reaches 8 dp past the edge, so the circles sit where the 32 dp ones did.
                Row(Modifier.offset(x = 8.dp)) {
                    DayArrow(Glyph.BACK, "Previous day", daysAgo < 6) { go(older = true) }
                    DayArrow(Glyph.CHEVRON, "Next day", daysAgo > 0) { go(older = false) }
                }
            }
            val dragState = rememberDraggableState { d ->
                val past = (shift.value + d > 0 && daysAgo >= 6) || (shift.value + d < 0 && daysAgo <= 0)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    shift.snapTo(shift.value + if (past) d * 0.3f else d)
                    fade.snapTo(1f - (kotlin.math.abs(shift.value) / width * 1.2f).coerceAtMost(0.5f))
                }
            }
            BuzzStrip(entries, start, Modifier.onSizeChanged { width = it.width.coerceAtLeast(1) }
                .draggable(dragState, Orientation.Horizontal, onDragStopped = { v ->
                    val f = shift.value / width
                    when {
                        f > 0.2f || (v > 1000f && f > 0f) -> go(older = true)
                        f < -0.2f || (v < -1000f && f < 0f) -> go(older = false)
                        else -> settle()
                    }
                })
                .graphicsLayer { translationX = shift.value; alpha = fade.value }, height = 44.dp, tall = 26.dp, short = 9.dp, hours = true, line = if (daysAgo == 0) Modifier.todayLine() else Modifier)
        }
        if (!compact) Box(dayFade) { Totals(buzzed, ignored, 40, 44, 40, Alignment.Start) }
        Text("AirBuzz saw ${if (day.size == 1) "1 call or message" else "${day.size} calls and messages"} $word. Ignored ones reached your phone, but your rules kept them off your wrist. Tap an app to let it buzz.",
            style = Type.small, color = a.muted, modifier = dayFade.padding(vertical = 8.dp))
        Seg(listOf(0 to "All", 1 to "Buzzed", 2 to "Ignored"), filter, track = LocalAirColors.current.surface) { filter = it }
        Column(dayFade, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (filter == 2) {
            val sources = day.filter { it.fate == Fate.IGNORED }.groupBy { source(it) }.entries.sortedByDescending { it.value.size }
            if (sources.isEmpty()) Text("Nothing was ignored $word.", style = Type.small, color = a.muted)
            else Group(sources.map { (src, list) ->
                @Composable {
                    // Only a row with a setting behind it can be tapped; it says where it leads and has the chevron
                    // (#31). A row such as "cleared by WhatsApp first" has nothing to change, so it shows neither.
                    val e = list.first()
                    val kind = sheetFor(e)
                    GroupRow(kind?.let { { if (it == SheetKind.CHATS) openChats(e.pkg) else open(it) } }, vertical = 10.dp) {
                        // A long reason, such as "cleared by WhatsApp first", takes a second line rather than being cut.
                        TwoLine(src.first, Modifier.weight(1f)) {
                            Sub(src.second)
                            kind?.let { Text("Change in ${if (it == SheetKind.CHATS) "${e.appLabel} chats" else sheetName(it)}", style = Type.smallMedium, color = a.accent) }
                        }
                        Text("${list.size}", style = Type.bodyMedium.copy(fontFeatureSettings = "tnum"), color = a.ink)
                        if (kind != null) GlyphIcon(Glyph.CHEVRON, 18.dp, a.muted) else Spacer(Modifier.width(18.dp))
                    }
                }
            })
        } else {
            val rows = day.filter { filter == 0 || it.fate == Fate.BUZZED }.reversed()
            if (rows.isEmpty()) Text("Nothing ${if (filter == 1) "buzzed" else "happened"} $word.", style = Type.small, color = a.muted)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { rows.forEach { HistoryRow(it) } }
        }
        }
    }
}

/**
 * Who or what an ignored alert came from, and why, as (name, reason). It is also the Ignored tab's grouping key, so one
 * person's missed calls get their own row instead of hiding among their other calls.
 */
private fun source(e: Entry): Pair<String, String> =
    if (e.kind == Kind.CALL) (e.who ?: "Unknown caller") to "${if (e.missed) "Missed call" else "Call"} · ${reasonLabel(e)}"
    // A chat that wasn't ticked is its own row, as "WhatsApp · Design team", so a tap opens that app’s chats.
    else if (e.reason == "chat not chosen" && e.who != null) "${e.appLabel} · ${e.who}" to reasonLabel(e)
    else e.appLabel to reasonLabel(e)

/** The sheet whose choice decided an ignored alert, so one tap can change it. */
private fun sheetFor(e: Entry): SheetKind? = when (e.reason) {
    "not chosen" -> if (e.kind == Kind.CALL) SheetKind.PEOPLE else SheetKind.APPS
    "chat not chosen" -> SheetKind.CHATS
    "quiet hours", "phone in use", "Do Not Disturb" -> SheetKind.QUIET
    "paused" -> SheetKind.PAUSE
    else -> null
}

/** A sheet as an Activity row names it, the same words as its title. */
private fun sheetName(kind: SheetKind) = when (kind) {
    SheetKind.PEOPLE -> "People who ring"
    SheetKind.APPS -> "Apps that buzz"
    SheetKind.QUIET -> "Stay quiet"
    SheetKind.PAUSE -> "Pause"
    SheetKind.PATTERN -> "Pattern"
    SheetKind.CHATS -> "Chats"
    SheetKind.MESSAGE_RULE -> "Message rule"
}

@Composable
private fun Totals(buzzed: Int, ignored: Int, size: Int, line: Int, gap: Int, align: Alignment.Horizontal) {
    val a = LocalAirColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
        listOf(Triple(buzzed, a.accent, "Buzzed"), Triple(ignored, a.ink, "Ignored")).forEach { (n, color, label) ->
            Column(horizontalAlignment = align) {
                Text("$n", style = Type.number(size, line), color = color)
                Label(label)
            }
        }
    }
}

@Composable
private fun DayArrow(glyph: Glyph, label: String, enabled: Boolean, onClick: () -> Unit) {
    val a = LocalAirColors.current
    Box(
        // A 48 dp target around the drawn 32 dp circle; a disabled arrow draws no circle (design review, 0.9.1).
        Modifier.size(48.dp).clip(CircleShape)
            .clickable(enabled, onClickLabel = label, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(32.dp).then(if (enabled) Modifier.border(1.dp, a.line, CircleShape) else Modifier), contentAlignment = Alignment.Center) {
            GlyphIcon(glyph, 16.dp, if (enabled) a.ink else a.line)
        }
    }
}

@Composable
fun SetupScreen(engine: Engine, go: (Screen) -> Unit, onBack: () -> Unit) {
    val a = LocalAirColors.current
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val entries by engine.log.entries.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    val fixer = rememberFixer(go) { error = it }
    val testedOk = entries.any { it.kind == Kind.TEST && it.fate == Fate.BUZZED }
    val checks = remember(tick, testedOk) { Setup.checks(context, testedOk) }
    Page {
        ScreenBar("Setup checklist", onBack = onBack)
        Group(checks.map { c ->
            @Composable {
                GroupRow {
                    Dot(when (c.done) { true -> a.ok; false -> a.warn; null -> a.muted }, 10.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(c.title, style = Type.bodyMedium, color = a.ink)
                        Text(c.detail, style = Type.small, color = a.muted)
                    }
                    if (c.done != true && c.fix != null) Pill(c.fixLabel ?: "Fix", { error = null; fixer(c.fix) }, filled = false, small = true)
                }
            }
        })
        error?.let { Text(it, style = Type.small, color = a.warn) }
    }
}
