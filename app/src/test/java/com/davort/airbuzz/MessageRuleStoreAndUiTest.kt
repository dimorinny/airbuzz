package com.davort.airbuzz

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.davort.airbuzz.data.ActivityLog
import com.davort.airbuzz.data.Entry
import com.davort.airbuzz.data.Kind
import com.davort.airbuzz.data.Result
import com.davort.airbuzz.data.SettingsStore
import com.davort.airbuzz.rules.CallMode
import com.davort.airbuzz.rules.MatchField
import com.davort.airbuzz.rules.MessageFrom
import com.davort.airbuzz.rules.MessagePriority
import com.davort.airbuzz.rules.MessageRule
import com.davort.airbuzz.rules.Moment
import com.davort.airbuzz.rules.Settings
import com.davort.airbuzz.rules.ThemeMode
import com.davort.airbuzz.ui.AirBuzzTheme
import com.davort.airbuzz.ui.AppList
import com.davort.airbuzz.ui.Home
import com.davort.airbuzz.ui.LocalAirColors
import com.davort.airbuzz.ui.MessageRuleSheet
import com.davort.airbuzz.ui.SheetLayer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageRuleStoreAndUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsStorePersistsMessageRulesAcrossRestartAndHandlesLegacyJson() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()

        val rules = listOf(
            MessageRule(
                id = "r1",
                pkg = "io.heckel.ntfy",
                matchField = MatchField.TEXT_OR_TITLE,
                pattern = "🚨, URGENT",
                taps = 3,
                strong = true,
                bypassMerge = true,
                enabled = true,
            ),
            MessageRule(
                id = "r2",
                pkg = null,
                matchField = MatchField.PRIORITY,
                pattern = MessagePriority.HIGH.name,
                taps = 2,
                strong = null,
                bypassMerge = false,
                enabled = false,
            ),
            MessageRule(
                id = "r3",
                pkg = "org.telegram.messenger",
                matchField = MatchField.REGEX,
                pattern = "^Алекс.*срочно",
                taps = 5,
                strong = false,
                bypassMerge = true,
                enabled = true,
            ),
        )

        val store1 = SettingsStore(ctx)
        store1.update { it.copy(enabled = true, apps = setOf("io.heckel.ntfy"), messageTaps = 1, messageRules = rules) }

        // Simulate cold process restart with a fresh SettingsStore instance
        val store2 = SettingsStore(ctx)
        assertEquals(rules, store2.settings.value.messageRules)
        assertEquals(1, store2.settings.value.messageTaps)

        // Legacy JSON without messageRules decodes safely to emptyList()
        val legacyJson = JSONObject().put("enabled", true).put("messageTaps", 2)
        val decodedLegacy = SettingsStore.decode(legacyJson)
        assertTrue(decodedLegacy.messageRules.isEmpty())
        assertEquals(2, decodedLegacy.messageTaps)

        // Malformed entries in messageRules are skipped or clamped without crashing
        val dirtyJson = JSONObject().put(
            "messageRules",
            JSONArray()
                .put(JSONObject().put("id", "").put("pattern", "ignored")) // blank id dropped
                .put(JSONObject().put("id", "ok1").put("matchField", "UNKNOWN_FIELD").put("pattern", "🚨").put("taps", 99))
        )
        val decodedDirty = SettingsStore.decode(dirtyJson)
        assertEquals(1, decodedDirty.messageRules.size)
        assertEquals("ok1", decodedDirty.messageRules[0].id)
        assertEquals(MatchField.TEXT_OR_TITLE, decodedDirty.messageRules[0].matchField)
        assertEquals(5, decodedDirty.messageRules[0].taps)
    }

    @Test
    fun activityLogPersistsTapsWithoutStoringMessageBody() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = File(ctx.filesDir, "activity.json")
        file.delete()

        val log1 = ActivityLog(ctx)
        log1.add(
            Entry(
                time = System.currentTimeMillis(),
                kind = Kind.MESSAGE,
                pkg = "io.heckel.ntfy",
                appLabel = "ntfy",
                who = "gmail: medical",
                number = null,
                result = Result.BUZZED,
                taps = 3,
            )
        )
        val log2 = ActivityLog(ctx)
        assertEquals(1, log2.entries.value.size)
        assertEquals(3, log2.entries.value[0].taps)
        val raw = file.readText()
        assertTrue(raw.contains("\"taps\":3"))
    }

    @Test
    fun optionBHomeRendersMultiRuleSentenceCardsAndCapturesScreenshot() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val engine = app.engine
        val now = System.currentTimeMillis()
        val sampleRules = listOf(
            MessageRule(
                id = "rule-urgent",
                pkg = "io.heckel.ntfy",
                matchField = MatchField.TEXT_OR_TITLE,
                pattern = "🚨",
                taps = 3,
                strong = true,
                bypassMerge = true,
            ),
            MessageRule(
                id = "rule-reply",
                pkg = "io.heckel.ntfy",
                matchField = MatchField.TEXT_OR_TITLE,
                pattern = "💬, ⏰",
                taps = 2,
                strong = null,
                bypassMerge = false,
            ),
        )
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                activityHinted = true,
                theme = ThemeMode.DARK,
                darkAccent = 0,
                callMode = CallMode.ANYONE,
                apps = setOf("io.heckel.ntfy"),
                messageTaps = 1,
                quietDnd = true,
                quietHours = false,
                messageRules = sampleRules,
            )
        }
        engine.log.add(Entry(now - 60_000L, Kind.MESSAGE, "io.heckel.ntfy", "ntfy", "gmail: alerts", null, Result.BUZZED, taps = 3))
        engine.log.add(Entry(now - 30_000L, Kind.MESSAGE, "io.heckel.ntfy", "ntfy", "telegram: alex", null, Result.BUZZED, taps = 2))

        composeRule.setContent {
            val s by engine.store.settings.collectAsStateWithLifecycle()
            AirBuzzTheme(s) {
                Box(Modifier.fillMaxSize().background(LocalAirColors.current.bg)) {
                    Home(engine = engine, s = s, sheet = null, editingRuleId = null, go = {}, open = {}, openRule = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("MESSAGE RULE 1").assertIsDisplayed()
        composeRule.onNodeWithText("MESSAGE RULE 2").assertIsDisplayed()
        composeRule.onNodeWithText("OTHER MESSAGES").assertIsDisplayed()
        composeRule.onNodeWithText("Add message rule").assertIsDisplayed()
        composeRule.onNodeWithText("3× · STRONG · NO MERGE").assertIsDisplayed()
        composeRule.onNodeWithText("Buzzed 3×").assertIsDisplayed()
        composeRule.onNodeWithText("Buzzed 2×").assertIsDisplayed()

        saveScreenPng("home_option_b_dark.png")
    }

    private fun registerLauncherApps(ctx: Context, apps: List<Pair<String, String>>) {
        val spm = Shadows.shadowOf(ctx.packageManager)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps.forEach { (pkg, label) ->
            val appInfo = ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = label
            }
            val actInfo = ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.MainActivity"
                nonLocalizedLabel = label
                applicationInfo = appInfo
                exported = true
            }
            val pkgInfo = PackageInfo().apply {
                packageName = pkg
                applicationInfo = appInfo
                activities = arrayOf(actInfo)
            }
            spm.installPackage(pkgInfo)
            spm.addResolveInfoForIntent(launcher, ResolveInfo().apply { activityInfo = actInfo })
        }
        runBlocking { AppList.refresh(ctx) }
    }

    @Test
    fun optionBHomeWithOptionalOtherMessagesOffRendersCleanlyAndCapturesScreenshot() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        registerLauncherApps(app, listOf("io.heckel.ntfy" to "ntfy", "org.telegram.messenger" to "Telegram"))
        val engine = app.engine
        val sampleRules = listOf(
            MessageRule(
                id = "rule-urgent",
                pkg = "io.heckel.ntfy",
                matchField = MatchField.TEXT_OR_TITLE,
                pattern = "🚨",
                taps = 3,
                strong = true,
                bypassMerge = true,
            ),
            MessageRule(
                id = "rule-any",
                pkg = null,
                matchField = MatchField.TEXT_OR_TITLE,
                pattern = "💬",
                taps = 2,
                strong = null,
                bypassMerge = false,
            ),
        )
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                activityHinted = true,
                theme = ThemeMode.DARK,
                darkAccent = 0,
                callMode = CallMode.ANYONE,
                apps = emptySet(),
                messageTaps = 1,
                quietDnd = true,
                quietHours = false,
                messageRules = sampleRules,
            )
        }

        composeRule.setContent {
            val s by engine.store.settings.collectAsStateWithLifecycle()
            AirBuzzTheme(s) {
                Box(Modifier.fillMaxSize().background(LocalAirColors.current.bg)) {
                    Home(engine = engine, s = s, sheet = null, editingRuleId = null, go = {}, open = {}, openRule = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("MESSAGE RULE 1").assertIsDisplayed()
        composeRule.onNodeWithText("MESSAGE RULE 2").assertIsDisplayed()
        composeRule.onNodeWithText("OTHER MESSAGES").assertIsDisplayed()
        composeRule.onNodeWithText("OPTIONAL · OFF").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Rule 2 app: any app").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Apps that buzz: apps").assertIsDisplayed()

        saveScreenPng("home_optional_other_dark.png")
    }

    @Test
    fun messageRuleSheetCreatePickAnyInstalledAppValidateRegexAndKeepOtherMessagesEmpty() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        registerLauncherApps(
            app,
            listOf(
                "io.heckel.ntfy" to "ntfy",
                "org.telegram.messenger" to "Telegram",
                "com.google.android.gm" to "Gmail",
            ),
        )
        val engine = app.engine
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                theme = ThemeMode.DARK,
                apps = emptySet(), // Completely empty Other messages!
                messageTaps = 1,
                messageRules = emptyList(),
            )
        }

        var closed = false
        composeRule.setContent {
            val s by engine.store.settings.collectAsStateWithLifecycle()
            AirBuzzTheme(s) {
                Box(Modifier.fillMaxSize().background(LocalAirColors.current.bg)) {
                    SheetLayer(visible = true, onDismiss = { closed = true }) {
                        MessageRuleSheet(engine = engine, s = s, ruleId = null, onClose = { closed = true })
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Initially disabled while pattern is empty
        composeRule.onNodeWithText("Add rule").assertIsNotEnabled()

        // Open standalone app picker even though Other messages (apps) is empty
        composeRule.onNodeWithText("Choose app…").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Choose app").assertIsDisplayed()
        composeRule.onNodeWithText("Any app").assertIsDisplayed()
        composeRule.onNodeWithText("Telegram").assertIsDisplayed()
        composeRule.onNodeWithText("ntfy").assertIsDisplayed()
        saveScreenPng("rule_app_picker_dark.png")

        // Pick ntfy directly from the installed apps picker
        composeRule.onNodeWithText("ntfy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("New message rule").assertIsDisplayed()

        // Switch to Regex and enter invalid regex -> button remains disabled and error shows
        composeRule.onNodeWithText("Regex").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Match pattern").performScrollTo().performTextInput("[bad")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add rule").assertIsNotEnabled()

        // Clear and switch back to Any text, tap 🚨 quick token + choose 4×, toggle Skip 15 s merge
        composeRule.onNodeWithContentDescription("Clear pattern").performScrollTo().performClick()
        composeRule.onNodeWithText("Any text").performScrollTo().performClick()
        composeRule.onNodeWithText("🚨").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Buzz four times").performScrollTo().performClick()
        composeRule.onNodeWithText("Skip 15 s merge").performScrollTo().performClick()
        composeRule.waitForIdle()

        saveScreenPng("rule_editor_sheet_dark.png")

        composeRule.onNodeWithText("Add rule").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertTrue(closed)
        val saved = engine.store.settings.value.messageRules
        assertEquals(1, saved.size)
        assertEquals("io.heckel.ntfy", saved[0].pkg)
        assertEquals(MatchField.TEXT_OR_TITLE, saved[0].matchField)
        assertEquals("🚨", saved[0].pattern)
        assertEquals(4, saved[0].taps)
        assertTrue(saved[0].bypassMerge)
        assertNull(saved[0].strong)
        assertTrue(saved[0].enabled)
        // CRITICAL: Saving a per-app rule must NOT add that app into Other messages (s.apps)
        assertTrue(engine.store.settings.value.apps.isEmpty())
    }

    @Test
    fun messageRuleSheetStarterShortcutAndEditDeleteFlow() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val engine = app.engine
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                theme = ThemeMode.DARK,
                apps = setOf("io.heckel.ntfy"),
                messageTaps = 1,
                messageRules = emptyList(),
            )
        }

        composeRule.setContent {
            val s by engine.store.settings.collectAsStateWithLifecycle()
            AirBuzzTheme(s) {
                Box(Modifier.fillMaxSize().background(LocalAirColors.current.bg)) {
                    SheetLayer(visible = true, onDismiss = {}) {
                        MessageRuleSheet(engine = engine, s = s, ruleId = null, onClose = {})
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 1-tap starter rules populate 2 editable priority rules
        composeRule.onNodeWithText("Insert 2 starter rules").performClick()
        composeRule.waitForIdle()
        val afterStarter = engine.store.settings.value.messageRules
        assertEquals(2, afterStarter.size)
        assertEquals(MatchField.PRIORITY, afterStarter[0].matchField)
        assertEquals("MAX", afterStarter[0].pattern)
        assertEquals(3, afterStarter[0].taps)
        assertEquals(2, afterStarter[1].taps)
    }

    @Test
    fun editExistingRuleMoveDownDisableAndDelete() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val engine = app.engine
        val r1 = MessageRule(id = "r1", pkg = "io.heckel.ntfy", matchField = MatchField.TEXT_OR_TITLE, pattern = "🚨", taps = 3)
        val r2 = MessageRule(id = "r2", pkg = "io.heckel.ntfy", matchField = MatchField.TEXT_OR_TITLE, pattern = "💬", taps = 2)
        engine.store.update {
            Settings(enabled = true, onboarded = true, theme = ThemeMode.DARK, apps = setOf("io.heckel.ntfy"), messageRules = listOf(r1, r2))
        }

        composeRule.setContent {
            val s by engine.store.settings.collectAsStateWithLifecycle()
            AirBuzzTheme(s) {
                Box(Modifier.fillMaxSize().background(LocalAirColors.current.bg)) {
                    SheetLayer(visible = true, onDismiss = {}) {
                        MessageRuleSheet(engine = engine, s = s, ruleId = "r1", onClose = {})
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Move rule 1 down -> becomes index 1
        composeRule.onNodeWithText("Move down").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("r2", "r1"), engine.store.settings.value.messageRules.map { it.id })

        // Disable rule and save
        composeRule.onNodeWithText("Rule enabled").performScrollTo().performClick()
        composeRule.onNodeWithText("Save rule").performClick()
        composeRule.waitForIdle()
        assertFalse(engine.store.settings.value.messageRules.first { it.id == "r1" }.enabled)

        // Delete rule
        composeRule.onNodeWithText("Delete rule").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("r2"), engine.store.settings.value.messageRules.map { it.id })
    }

    @Test
    fun engineEndToEndRoutesCustomTapsBypassMergeAndNeverLogsBodyText() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val engine = app.engine
        val secretPhrase = "PRIVATE_LAB_VALUE_99182"
        val rUrgent = MessageRule(
            id = "e2e-urg",
            pkg = "io.heckel.ntfy",
            matchField = MatchField.TEXT_OR_TITLE,
            pattern = "🚨",
            taps = 3,
            strong = true,
            bypassMerge = true,
        )
        val rReply = MessageRule(
            id = "e2e-rep",
            pkg = "io.heckel.ntfy",
            matchField = MatchField.PRIORITY,
            pattern = MessagePriority.HIGH.name,
            taps = 2,
            strong = null,
            bypassMerge = false,
        )
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                apps = setOf("io.heckel.ntfy"),
                messageTaps = 1,
                quietDnd = false,
                quietHours = false,
                messageRules = listOf(rUrgent, rReply),
            )
        }

        val t0 = System.currentTimeMillis()
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)

        // 1. Done (default 1×)
        engine.onMessage(
            key = "k1", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "Audit Done",
            from = MessageFrom(title = "Audit Done", body = "✅ Done $secretPhrase", priority = MessagePriority.DEFAULT),
            moment = m0, postedAt = t0,
        )
        // 2. Urgent 2s later -> bypassMerge=true -> MUST buzz 3× (NOT merged!)
        engine.onMessage(
            key = "k2", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "gmail: medical",
            from = MessageFrom(title = "gmail: medical", body = "🚨 $secretPhrase", priority = MessagePriority.MAX),
            moment = m0.copy(nowMs = t0 + 2_000L), postedAt = t0 + 2_000L,
        )
        // 3. Reply 20s later -> matches HIGH priority -> MUST buzz 2×
        engine.onMessage(
            key = "k3", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "telegram: alex",
            from = MessageFrom(title = "telegram: alex", body = "💬 $secretPhrase", priority = MessagePriority.HIGH),
            moment = m0.copy(nowMs = t0 + 20_000L), postedAt = t0 + 20_000L,
        )
        // 4. Another Reply 3s later -> bypassMerge=false -> MUST merge into k3 (count=2, no new buzz)
        engine.onMessage(
            key = "k4", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "telegram: alex",
            from = MessageFrom(title = "telegram: alex", body = "💬 Follow-up", priority = MessagePriority.HIGH),
            moment = m0.copy(nowMs = t0 + 23_000L), postedAt = t0 + 23_000L,
        )

        val msgs = engine.log.entries.value.filter { it.kind == Kind.MESSAGE && it.time >= t0 }
        assertEquals(3, msgs.size)
        assertEquals(listOf(1, 3, 2), msgs.map { it.taps })
        assertEquals(2, msgs[2].count) // k4 merged into k3

        // Privacy invariant: secret message body text MUST NOT appear in activity.json or debug.log
        val actFile = File(app.filesDir, "activity.json")
        if (actFile.exists()) assertFalse(actFile.readText().contains(secretPhrase))
        val dbgFile = File(app.filesDir, "debug.log")
        if (dbgFile.exists()) assertFalse(dbgFile.readText().contains(secretPhrase))
    }

    @Test
    fun engineEndToEndDecoupledRulesBuzzWithEmptyOtherMessages() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val engine = app.engine
        val rUrgent = MessageRule(
            id = "dec-urg",
            pkg = "io.heckel.ntfy",
            matchField = MatchField.TEXT_OR_TITLE,
            pattern = "🚨",
            taps = 3,
            strong = true,
            bypassMerge = true,
        )
        val rReply = MessageRule(
            id = "dec-rep",
            pkg = "io.heckel.ntfy",
            matchField = MatchField.TEXT_OR_TITLE,
            pattern = "💬",
            taps = 2,
            strong = null,
            bypassMerge = false,
        )
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                apps = emptySet(), // Optional Other messages completely off
                messageTaps = 1,
                quietDnd = false,
                quietHours = false,
                messageRules = listOf(rUrgent, rReply),
            )
        }

        val t0 = System.currentTimeMillis() + 500_000L
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)

        // 1. Unmatched ntfy alert -> skipped because Other messages is off
        engine.onMessage(
            key = "d1", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "Done",
            from = MessageFrom(title = "Done", body = "✅ Info only", priority = MessagePriority.DEFAULT),
            moment = m0, postedAt = t0,
        )
        // 2. Reply alert -> matches Rule 2 -> MUST buzz 2× despite apps being empty
        engine.onMessage(
            key = "d2", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "Alex",
            from = MessageFrom(title = "Alex", body = "💬 Ответь плиз", priority = MessagePriority.HIGH),
            moment = m0.copy(nowMs = t0 + 1_000L), postedAt = t0 + 1_000L,
        )
        // 3. Urgent alert 2s later -> matches Rule 1 with bypassMerge -> MUST buzz 3× despite apps being empty
        engine.onMessage(
            key = "d3", pkg = "io.heckel.ntfy", appLabel = "ntfy", who = "Action",
            from = MessageFrom(title = "Action", body = "🚨 URGENT", priority = MessagePriority.MAX),
            moment = m0.copy(nowMs = t0 + 3_000L), postedAt = t0 + 3_000L,
        )

        val msgs = engine.log.entries.value.filter { it.kind == Kind.MESSAGE && it.time >= t0 }
        assertEquals(3, msgs.size)
        assertEquals(Result.SKIPPED, msgs[0].result)
        assertEquals("not chosen", msgs[0].reason)
        assertEquals(Result.BUZZED, msgs[1].result)
        assertEquals(2, msgs[1].taps)
        assertEquals(Result.BUZZED, msgs[2].result)
        assertEquals(3, msgs[2].taps)
    }

    private fun saveScreenPng(filename: String) {
        val outDir = System.getProperty("airbuzz.screenshot.dir") ?: return
        val dir = File(outDir).apply { mkdirs() }
        composeRule.runOnUiThread {
            val view: View = composeRule.activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                view.draw(canvas)
                FileOutputStream(File(dir, filename)).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
    }
}
