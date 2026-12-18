package com.davort.airbuzz

import com.davort.airbuzz.data.Entry
import com.davort.airbuzz.data.Kind
import com.davort.airbuzz.data.Result
import com.davort.airbuzz.rules.CallMode
import com.davort.airbuzz.rules.MatchField
import com.davort.airbuzz.rules.MessageFrom
import com.davort.airbuzz.rules.MessagePriority
import com.davort.airbuzz.rules.MessageRule
import com.davort.airbuzz.rules.Moment
import com.davort.airbuzz.rules.Outcome
import com.davort.airbuzz.rules.Rules
import com.davort.airbuzz.rules.Settings
import com.davort.airbuzz.ui.describe
import com.davort.airbuzz.ui.ruleCaption
import com.davort.airbuzz.ui.ruleConditionParts
import com.davort.airbuzz.ui.summarizePattern
import com.davort.airbuzz.ui.tapsWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRulesTest {
    private val ntfy = "io.heckel.ntfy"
    private val tg = "org.telegram.messenger"
    private val day = Moment(nowMs = 1_000_000L, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
    private val night = day.copy(minuteOfDay = 2 * 60)

    private val urgentRule = MessageRule(
        id = "r-urgent",
        pkg = ntfy,
        matchField = MatchField.TEXT_OR_TITLE,
        pattern = "🚨, URGENT",
        taps = 3,
        strong = true,
        bypassMerge = true,
    )
    private val replyRule = MessageRule(
        id = "r-reply",
        pkg = ntfy,
        matchField = MatchField.TEXT_OR_TITLE,
        pattern = "💬, ⏰",
        taps = 2,
        strong = null,
        bypassMerge = false,
    )
    private val base = Settings(
        enabled = true,
        callMode = CallMode.ANYONE,
        apps = setOf(ntfy, tg),
        messageTaps = 1,
        strong = false,
        messageRules = listOf(urgentRule, replyRule),
    )

    @Test fun textOrTitleMatchesEmojiCyrillicAndCaseInsensitively() {
        val rule = MessageRule(id = "r1", pkg = ntfy, matchField = MatchField.TEXT_OR_TITLE, pattern = "алекс, 🚨 ; urgent\nотчёт", taps = 3)
        assertTrue(Rules.matchesRule(rule, ntfy, MessageFrom(title = "Telegram", body = "Алекс ждёт ответ")))
        assertTrue(Rules.matchesRule(rule, ntfy, MessageFrom(title = "ОТЧЁТ готов", body = "PDF прикреплён")))
        assertTrue(Rules.matchesRule(rule, ntfy, MessageFrom(title = "Alert", body = "🚨 URGENT: action")))
        assertFalse(Rules.matchesRule(rule, ntfy, MessageFrom(title = "Done", body = "✅ Сборка завершена")))
        assertFalse(Rules.matchesRule(rule, ntfy, MessageFrom(title = null, body = null)))
    }

    @Test fun titleAndTextFieldsStayIsolated() {
        val titleOnly = MessageRule(id = "t1", pkg = ntfy, matchField = MatchField.TITLE, pattern = "medical", taps = 3)
        val bodyOnly = MessageRule(id = "b1", pkg = ntfy, matchField = MatchField.TEXT, pattern = "medical", taps = 2)

        val inTitle = MessageFrom(title = "gmail: medical", body = "Report arrived")
        val inBody = MessageFrom(title = "Update", body = "Medical lab ready")

        assertTrue(Rules.matchesRule(titleOnly, ntfy, inTitle))
        assertFalse(Rules.matchesRule(titleOnly, ntfy, inBody))
        assertFalse(Rules.matchesRule(bodyOnly, ntfy, inTitle))
        assertTrue(Rules.matchesRule(bodyOnly, ntfy, inBody))
    }

    @Test fun blankPatternsNeverMatch() {
        listOf(MatchField.TEXT_OR_TITLE, MatchField.TITLE, MatchField.TEXT, MatchField.PRIORITY, MatchField.REGEX).forEach { field ->
            val r = MessageRule(id = "empty-$field", pkg = null, matchField = field, pattern = " , ; \n ", taps = 3)
            assertFalse(Rules.matchesRule(r, ntfy, MessageFrom(title = "Anything", body = "🚨 urgent", priority = MessagePriority.MAX)))
        }
    }

    @Test fun priorityInferenceCoversNtfyChannelsAndStandardAndroid() {
        assertEquals(MessagePriority.MAX, Rules.inferPriority(importance = 4, legacyPriority = 0, channelId = "ntfy-max"))
        assertEquals(MessagePriority.MAX, Rules.inferPriority(importance = 4, legacyPriority = 0, channelId = "ntfy-priority-5"))
        assertEquals(MessagePriority.MAX, Rules.inferPriority(importance = 3, legacyPriority = 2, channelId = "default"))
        assertEquals(MessagePriority.HIGH, Rules.inferPriority(importance = 4, legacyPriority = 0, channelId = "ntfy-high"))
        assertEquals(MessagePriority.HIGH, Rules.inferPriority(importance = 4, legacyPriority = 0, channelId = "ntfy-4"))
        assertEquals(MessagePriority.HIGH, Rules.inferPriority(importance = 4, legacyPriority = 0, channelId = "messages"))
        assertEquals(MessagePriority.HIGH, Rules.inferPriority(importance = 3, legacyPriority = 1, channelId = "default"))
        assertEquals(MessagePriority.DEFAULT, Rules.inferPriority(importance = 3, legacyPriority = 0, channelId = "ntfy-default"))
        assertEquals(MessagePriority.DEFAULT, Rules.inferPriority(importance = null, legacyPriority = 0, channelId = null))
    }

    @Test fun priorityRuleMatchesExactTierAndAliases() {
        val maxRule = MessageRule(id = "p-max", pkg = ntfy, matchField = MatchField.PRIORITY, pattern = "MAX", taps = 3)
        val highRule = MessageRule(id = "p-high", pkg = ntfy, matchField = MatchField.PRIORITY, pattern = "4", taps = 2)
        val defRule = MessageRule(id = "p-def", pkg = ntfy, matchField = MatchField.PRIORITY, pattern = "default", taps = 1)

        assertTrue(Rules.matchesRule(maxRule, ntfy, MessageFrom(priority = MessagePriority.MAX)))
        assertFalse(Rules.matchesRule(maxRule, ntfy, MessageFrom(priority = MessagePriority.HIGH)))
        assertTrue(Rules.matchesRule(highRule, ntfy, MessageFrom(priority = MessagePriority.HIGH)))
        assertTrue(Rules.matchesRule(defRule, ntfy, MessageFrom(priority = MessagePriority.DEFAULT)))
    }

    @Test fun regexMatchingValidationAndInvalidFailClosed() {
        assertNull(Rules.validateRegex("^gmail:.*(medical|urgent)"))
        assertNotNull(Rules.validateRegex(""))
        assertNotNull(Rules.validateRegex("   "))
        assertNotNull(Rules.validateRegex("[unclosed"))

        val valid = MessageRule(id = "rx1", pkg = null, matchField = MatchField.REGEX, pattern = """^gmail:\s*medical""", taps = 4)
        assertTrue(Rules.matchesRule(valid, ntfy, MessageFrom(title = "Gmail: Medical", body = "PDF ready")))
        assertFalse(Rules.matchesRule(valid, ntfy, MessageFrom(title = "telegram: chat", body = "Hello")))

        // Invalid regex never throws, fails closed
        val broken = MessageRule(id = "rx-bad", pkg = null, matchField = MatchField.REGEX, pattern = "[unclosed(", taps = 5)
        assertFalse(Rules.matchesRule(broken, ntfy, MessageFrom(title = "anything", body = "anything")))

        // Huge body safely bounded to MAX_REGEX_INPUT_CHARS
        val tail = "x".repeat(Rules.MAX_REGEX_INPUT_CHARS + 500) + "NEEDLE"
        val rxTail = MessageRule(id = "rx-bound", pkg = null, matchField = MatchField.REGEX, pattern = "NEEDLE", taps = 3)
        assertFalse(Rules.matchesRule(rxTail, ntfy, MessageFrom(body = tail)))
    }

    @Test fun topDownPriorityOrderFirstEnabledRuleWins() {
        val msgBoth = MessageFrom(title = "Alert", body = "🚨 💬 Urgent reply")
        val action = Rules.resolveMessageAction(ntfy, msgBoth, base)
        assertEquals(3, action.taps)
        assertTrue(action.strong)
        assertTrue(action.bypassMerge)
        assertEquals("r-urgent", action.matchedRuleId)

        // Swapping order makes replyRule win first
        val swapped = base.copy(messageRules = listOf(replyRule, urgentRule))
        val action2 = Rules.resolveMessageAction(ntfy, msgBoth, swapped)
        assertEquals(2, action2.taps)
        assertFalse(action2.strong)
        assertFalse(action2.bypassMerge)
        assertEquals("r-reply", action2.matchedRuleId)

        // Disabling top rule falls through to second rule
        val disabledTop = base.copy(messageRules = listOf(urgentRule.copy(enabled = false), replyRule))
        val action3 = Rules.resolveMessageAction(ntfy, msgBoth, disabledTop)
        assertEquals(2, action3.taps)
        assertEquals("r-reply", action3.matchedRuleId)
    }

    @Test fun appScopeAndDefaultFallback() {
        val anyAppRule = MessageRule(id = "any", pkg = null, matchField = MatchField.TEXT_OR_TITLE, pattern = "срочно", taps = 4, strong = true)
        val ntfyOnlyRule = MessageRule(id = "ntfy-only", pkg = ntfy, matchField = MatchField.TEXT_OR_TITLE, pattern = "срочно", taps = 5)
        val s = base.copy(messageRules = listOf(ntfyOnlyRule, anyAppRule))

        val urgentMsg = MessageFrom(body = "Срочно ответь")
        assertEquals(5, Rules.resolveMessageAction(ntfy, urgentMsg, s).taps)
        assertEquals(4, Rules.resolveMessageAction(tg, urgentMsg, s).taps)

        // Unmatched falls back to default messageTaps & global strong
        val normalMsg = MessageFrom(body = "✅ Benchmark finished")
        val defAction = Rules.resolveMessageAction(ntfy, normalMsg, s.copy(messageTaps = 1, strong = false))
        assertEquals(1, defAction.taps)
        assertFalse(defAction.strong)
        assertNull(defAction.matchedRuleId)
    }

    @Test fun tapsClampedAndStrengthOverrideWorksBothWays() {
        val forceGentle = MessageRule(id = "g", pkg = null, matchField = MatchField.TEXT, pattern = "soft", taps = 0, strong = false)
        val forceStrong = MessageRule(id = "st", pkg = null, matchField = MatchField.TEXT, pattern = "loud", taps = 99, strong = true)
        val inherit = MessageRule(id = "in", pkg = null, matchField = MatchField.TEXT, pattern = "auto", taps = 2, strong = null)
        val s = base.copy(strong = true, messageRules = listOf(forceGentle, forceStrong, inherit))

        val aGentle = Rules.resolveMessageAction(ntfy, MessageFrom(body = "soft ping"), s)
        assertEquals(1, aGentle.taps)
        assertFalse(aGentle.strong)

        val aStrong = Rules.resolveMessageAction(ntfy, MessageFrom(body = "loud alert"), s.copy(strong = false))
        assertEquals(5, aStrong.taps)
        assertTrue(aStrong.strong)

        val aInherit = Rules.resolveMessageAction(ntfy, MessageFrom(body = "auto alert"), s)
        assertEquals(2, aInherit.taps)
        assertTrue(aInherit.strong)
    }

    @Test fun bypassMergeSkips15sCooldownOnlyForMatchingEnabledRule() {
        val recent = day.nowMs - 2_000L // only 2 seconds since last buzz

        // Normal message merges within 15s
        assertEquals(Outcome.Merge, Rules.decideMessage(ntfy, MessageFrom(body = "✅ Done"), base, day, recent, "GB"))
        // Reply rule (bypassMerge = false) also merges within 15s
        assertEquals(Outcome.Merge, Rules.decideMessage(ntfy, MessageFrom(body = "💬 Reply"), base, day, recent, "GB"))
        // Urgent rule (bypassMerge = true) buzzes immediately!
        assertEquals(Outcome.Buzz, Rules.decideMessage(ntfy, MessageFrom(body = "🚨 Urgent"), base, day, recent, "GB"))
        // If urgent rule is disabled, bypassMerge does NOT apply
        val disabled = base.copy(messageRules = listOf(urgentRule.copy(enabled = false)))
        assertEquals(Outcome.Merge, Rules.decideMessage(ntfy, MessageFrom(body = "🚨 Urgent"), disabled, day, recent, "GB"))
    }

    @Test fun customRulesNeverOverrideQuietTimesDndSilentOrOff() {
        val urgentMsg = MessageFrom(body = "🚨 URGENT", priority = MessagePriority.MAX)
        assertEquals(Outcome.Skip("quiet hours"), Rules.decideMessage(ntfy, urgentMsg, base, night, null, "GB"))
        assertEquals(Outcome.Skip("Do Not Disturb"), Rules.decideMessage(ntfy, urgentMsg, base, day.copy(doNotDisturb = true), null, "GB"))
        assertEquals(Outcome.Skip("silent on the phone"), Rules.decideMessage(ntfy, urgentMsg.copy(silentOnPhone = true), base, day, null, "GB"))
        assertEquals(Outcome.Skip("paused"), Rules.decideMessage(ntfy, urgentMsg, base.copy(pausedUntil = Long.MAX_VALUE), day, null, "GB"))
        assertEquals(Outcome.Skip("AirBuzz is off"), Rules.decideMessage(ntfy, urgentMsg, base.copy(enabled = false), day, null, "GB"))
        assertEquals(Outcome.Skip("not chosen"), Rules.decideMessage("com.example.other", urgentMsg, base, day, null, "GB"))
    }

    @Test fun perAppRulesWorkCompletelyWithoutOtherMessages() {
        val noOther = base.copy(apps = emptySet(), messageRules = listOf(urgentRule, replyRule))

        // Matching per-app rules buzz even when Other messages (apps) is completely empty
        assertEquals(Outcome.Buzz, Rules.decideMessage(ntfy, MessageFrom(body = "🚨 URGENT"), noOther, day, null, "GB"))
        assertEquals(3, Rules.resolveMessageAction(ntfy, MessageFrom(body = "🚨 URGENT"), noOther).taps)
        assertEquals(Outcome.Buzz, Rules.decideMessage(ntfy, MessageFrom(body = "💬 Reply"), noOther, day, null, "GB"))
        assertEquals(2, Rules.resolveMessageAction(ntfy, MessageFrom(body = "💬 Reply"), noOther).taps)

        // Unmatched notification from ntfy stays silent because Other messages is off
        assertEquals(Outcome.Skip("not chosen"), Rules.decideMessage(ntfy, MessageFrom(body = "✅ Done"), noOther, day, null, "GB"))
        // Wrong app does not match ntfy-scoped rule
        assertEquals(Outcome.Skip("not chosen"), Rules.decideMessage(tg, MessageFrom(body = "🚨 URGENT"), noOther, day, null, "GB"))
        // Disabled per-app rule does not allow the app through
        val disabled = noOther.copy(messageRules = listOf(urgentRule.copy(enabled = false)))
        assertEquals(Outcome.Skip("not chosen"), Rules.decideMessage(ntfy, MessageFrom(body = "🚨 URGENT"), disabled, day, null, "GB"))
    }

    @Test fun anyAppRuleAndExplicitlyWatchedHelperAreIndependentOfOtherMessages() {
        val anyUrgent = MessageRule(id = "any-u", pkg = null, matchField = MatchField.TEXT_OR_TITLE, pattern = "срочно", taps = 4, strong = true)
        val tgRule = MessageRule(id = "tg-u", pkg = tg, matchField = MatchField.TEXT_OR_TITLE, pattern = "алекс", taps = 3)
        val noOther = base.copy(apps = emptySet(), messageRules = listOf(anyUrgent, tgRule))

        // Any-app rule matches matching message from any package without Other messages
        assertEquals(Outcome.Buzz, Rules.decideMessage("com.google.android.gm", MessageFrom(body = "Срочно посмотри"), noOther, day, null, "GB"))
        assertEquals(4, Rules.resolveMessageAction("com.google.android.gm", MessageFrom(body = "Срочно посмотри"), noOther).taps)
        assertEquals(Outcome.Skip("not chosen"), Rules.decideMessage("com.google.android.gm", MessageFrom(body = "Обычное письмо"), noOther, day, null, "GB"))

        // Explicit per-app watch helper covers apps in Other messages OR enabled per-app rules (not disabled/unrelated)
        assertTrue(Rules.isExplicitlyWatchedApp(tg, noOther))
        assertFalse(Rules.isExplicitlyWatchedApp("com.google.android.gm", noOther))
        assertFalse(Rules.isExplicitlyWatchedApp(tg, noOther.copy(messageRules = listOf(tgRule.copy(enabled = false)))))
        assertTrue(Rules.isExplicitlyWatchedApp(ntfy, noOther.copy(apps = setOf(ntfy))))

        // Other messages fallback works for ntfy without interfering with tg-only keyword rule
        val mixed = noOther.copy(apps = setOf(ntfy), messageRules = listOf(tgRule))
        assertEquals(Outcome.Buzz, Rules.decideMessage(ntfy, MessageFrom(body = "✅ Done"), mixed, day, null, "GB"))
        assertEquals(1, Rules.resolveMessageAction(ntfy, MessageFrom(body = "✅ Done"), mixed).taps)
        assertEquals(Outcome.Buzz, Rules.decideMessage(tg, MessageFrom(body = "Алекс пишет"), mixed, day, null, "GB"))
        assertEquals(3, Rules.resolveMessageAction(tg, MessageFrom(body = "Алекс пишет"), mixed).taps)
        assertEquals(Outcome.Skip("not chosen"), Rules.decideMessage(tg, MessageFrom(body = "Чат новостей"), mixed, day, null, "GB"))
    }

    @Test fun endToEndMultiTierNtfyScenario() {
        // Simulates 1x / 2x / 3x tiered push alerts routed through ntfy
        val strictUrgent = urgentRule.copy(pattern = "🚨, URGENT:")
        val s = base.copy(messageRules = listOf(strictUrgent, replyRule))
        val doneMsg = MessageFrom(title = "Build Done", body = "✅ Сборка завершена", priority = MessagePriority.DEFAULT)
        val replyMsg = MessageFrom(title = "telegram: alex,urgent", body = "💬 Алекс ждёт ответ", priority = MessagePriority.HIGH)
        val alertMsg = MessageFrom(title = "gmail: reports", body = "🚨 URGENT: Готов срочный отчёт", priority = MessagePriority.MAX)

        assertEquals(1, Rules.resolveMessageAction(ntfy, doneMsg, s).taps)
        assertEquals(2, Rules.resolveMessageAction(ntfy, replyMsg, s).taps)
        val alert = Rules.resolveMessageAction(ntfy, alertMsg, s)
        assertEquals(3, alert.taps)
        assertTrue(alert.strong)
        assertTrue(alert.bypassMerge)

        // Meanwhile if user configures plain "URGENT" without colon on TEXT_OR_TITLE, title tag "urgent" matches 3× as expected
        assertEquals(3, Rules.resolveMessageAction(ntfy, replyMsg, base).taps)
    }

    @Test fun uiFormattingHelpersAndEntryDescribe() {
        assertEquals("once", tapsWord(1))
        assertEquals("twice", tapsWord(2))
        assertEquals("three times", tapsWord(3))
        assertEquals("four times", tapsWord(4))
        assertEquals("five times", tapsWord(5))

        assertEquals("has" to "🚨, URGENT", ruleConditionParts(urgentRule))
        assertEquals("is" to "urgent priority", ruleConditionParts(urgentRule.copy(matchField = MatchField.PRIORITY, pattern = "MAX")))
        assertEquals("title has" to "medical", ruleConditionParts(urgentRule.copy(matchField = MatchField.TITLE, pattern = "medical")))
        assertEquals("matches" to "/^gmail:.*lab/", ruleConditionParts(urgentRule.copy(matchField = MatchField.REGEX, pattern = "^gmail:.*lab")))
        assertEquals("alpha +2", summarizePattern("alpha, very-long-keyword-two, keyword-three"))
        assertEquals("3× · Strong · No merge", ruleCaption(urgentRule))
        assertEquals("2×", ruleCaption(replyRule))

        val e3 = Entry(time = 1000L, kind = Kind.MESSAGE, pkg = ntfy, appLabel = "ntfy", who = "gmail: medical", number = null, result = Result.BUZZED, taps = 3)
        assertEquals("ntfy · gmail: medical" to "Buzzed 3×", describe(e3))
        val eLegacy = e3.copy(taps = null)
        assertEquals("ntfy · gmail: medical" to "Buzzed", describe(eLegacy))
    }
}
