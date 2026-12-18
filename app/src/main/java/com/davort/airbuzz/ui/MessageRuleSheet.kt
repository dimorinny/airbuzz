package com.davort.airbuzz.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davort.airbuzz.Engine
import com.davort.airbuzz.data.Kind
import com.davort.airbuzz.rules.MatchField
import com.davort.airbuzz.rules.MessagePriority
import com.davort.airbuzz.rules.MessageRule
import com.davort.airbuzz.rules.Rules
import com.davort.airbuzz.rules.Settings
import java.util.UUID

/** Formats a [MessageRule]'s condition verb + blank value for Home's sentence card. */
fun ruleConditionParts(rule: MessageRule): Pair<String, String> = when (rule.matchField) {
    MatchField.TEXT_OR_TITLE -> "has" to summarizePattern(rule.pattern)
    MatchField.TITLE -> "title has" to summarizePattern(rule.pattern)
    MatchField.TEXT -> "text has" to summarizePattern(rule.pattern)
    MatchField.PRIORITY -> "is" to (Rules.parsePriority(rule.pattern)?.shortLabel() ?: "urgent priority")
    MatchField.REGEX -> "matches" to "/${rule.pattern.trim().take(20).let { if (rule.pattern.trim().length > 20) "$it…" else it }}/"
}

/** Shortens long comma-separated term lists for inline Home pills while keeping emojis/terms legible. */
fun summarizePattern(raw: String): String {
    val terms = Rules.splitTerms(raw)
    if (terms.isEmpty()) return "anything"
    val joined = terms.joinToString(", ")
    if (joined.length <= 24) return joined
    return if (terms.size > 1) "${terms[0]} +${terms.size - 1}" else "${terms[0].take(20)}…"
}

/** Right-hand caption on a Home rule card: e.g. "3× · Strong · No merge". */
fun ruleCaption(rule: MessageRule): String = buildList {
    add("${rule.taps}×")
    when (rule.strong) {
        true -> add("Strong")
        false -> add("Gentle")
        null -> Unit
    }
    if (rule.bypassMerge) add("No merge")
}.joinToString(" · ")

private enum class StrengthChoice { DEFAULT, GENTLE, STRONG }

private val QUICK_TOKENS = listOf("🚨", "💬", "⏰", "✅")

/**
 * Bottom sheet for creating or editing one [MessageRule] (Option B):
 * independent app picker (any installed app or Any app — decoupled from "Other messages"),
 * match mode (Any text / Title / Priority / Regex), buzz count 1×–5× with live Try,
 * strength override, 15s merge bypass, enable/disable, priority reordering, and delete.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageRuleSheet(
    engine: Engine,
    s: Settings,
    ruleId: String?,
    onClose: () -> Unit,
) {
    val a = LocalAirColors.current
    val context = LocalContext.current
    val existingIndex = remember(ruleId, s.messageRules) {
        if (ruleId == null) -1 else s.messageRules.indexOfFirst { it.id == ruleId }
    }
    val existing = if (existingIndex >= 0) s.messageRules[existingIndex] else null

    // Independent of Other messages (s.apps): new rules inherit the common app of existing rules if any, else Any app.
    var pkg by remember(ruleId) {
        mutableStateOf(
            if (existing != null) existing.pkg
            else s.messageRules.mapNotNull { it.pkg }.distinct().singleOrNull()
        )
    }
    var pickingApp by remember(ruleId) { mutableStateOf(false) }
    var appQuery by remember(ruleId) { mutableStateOf("") }

    var matchField by remember(ruleId) {
        mutableStateOf(
            when (existing?.matchField) {
                MatchField.TEXT -> MatchField.TEXT_OR_TITLE
                null -> MatchField.TEXT_OR_TITLE
                else -> existing.matchField
            }
        )
    }
    var pattern by remember(ruleId) {
        mutableStateOf(existing?.pattern ?: "")
    }
    var priorityChoice by remember(ruleId) {
        mutableStateOf(
            if (existing?.matchField == MatchField.PRIORITY) {
                Rules.parsePriority(existing.pattern) ?: MessagePriority.MAX
            } else {
                MessagePriority.MAX
            }
        )
    }
    var taps by remember(ruleId) {
        mutableIntStateOf((existing?.taps ?: 2).coerceIn(Rules.MIN_TAPS, Rules.MAX_TAPS))
    }
    var strengthChoice by remember(ruleId) {
        mutableStateOf(
            when (existing?.strong) {
                true -> StrengthChoice.STRONG
                false -> StrengthChoice.GENTLE
                null -> StrengthChoice.DEFAULT
            }
        )
    }
    var bypassMerge by remember(ruleId) { mutableStateOf(existing?.bypassMerge ?: false) }
    var enabled by remember(ruleId) { mutableStateOf(existing?.enabled ?: true) }

    BackHandler(pickingApp) {
        pickingApp = false
        appQuery = ""
    }

    if (pickingApp) {
        RuleAppPickerSheet(
            engine = engine,
            s = s,
            selectedPkg = pkg,
            query = appQuery,
            onQueryChange = { appQuery = it },
            onSelect = { chosen ->
                pkg = chosen
                appQuery = ""
                pickingApp = false
            },
            onBack = {
                appQuery = ""
                pickingApp = false
            },
        )
        return
    }

    val regexError = if (matchField == MatchField.REGEX && pattern.isNotBlank()) {
        Rules.validateRegex(pattern)
    } else null

    val effectivePattern = if (matchField == MatchField.PRIORITY) priorityChoice.name else pattern.trim()
    val canSave = when (matchField) {
        MatchField.PRIORITY -> true
        MatchField.REGEX -> Rules.validateRegex(pattern) == null
        MatchField.TEXT_OR_TITLE, MatchField.TITLE, MatchField.TEXT -> Rules.splitTerms(pattern).isNotEmpty()
    }
    val strongOverride: Boolean? = when (strengthChoice) {
        StrengthChoice.DEFAULT -> null
        StrengthChoice.GENTLE -> false
        StrengthChoice.STRONG -> true
    }

    val title = if (existing != null) "Message rule ${existingIndex + 1}" else "New message rule"

    Sheet(
        title = title,
        onClose = onClose,
        action = if (existing != null) "Save rule" else "Add rule",
        actionEnabled = canSave,
        onAction = {
            val saved = MessageRule(
                id = existing?.id ?: UUID.randomUUID().toString(),
                pkg = pkg,
                matchField = matchField,
                pattern = effectivePattern,
                taps = taps.coerceIn(Rules.MIN_TAPS, Rules.MAX_TAPS),
                strong = strongOverride,
                bypassMerge = bypassMerge,
                enabled = enabled,
            )
            engine.store.update { st ->
                val updatedRules = if (existing != null) {
                    st.messageRules.map { if (it.id == existing.id) saved else it }
                } else {
                    st.messageRules + saved
                }
                st.copy(messageRules = updatedRules)
            }
            onClose()
        },
    ) {
        ScrollUnderFade {
            // Optional quick starter when user has no custom rules yet (still 100% editable, zero hardcoding)
            if (existing == null && s.messageRules.isEmpty()) {
                Note(
                    curve = Curve.BELL_DOT,
                    text = AnnotatedString("Want a fast starting point? Populate 2 editable rules (Urgent 3× + Reply 2×) and customize them freely."),
                    link = "Insert 2 starter rules",
                    onClick = {
                        engine.store.update { st ->
                            val starter = listOf(
                                MessageRule(
                                    id = UUID.randomUUID().toString(),
                                    pkg = null,
                                    matchField = MatchField.PRIORITY,
                                    pattern = MessagePriority.MAX.name,
                                    taps = 3,
                                    strong = true,
                                    bypassMerge = true,
                                ),
                                MessageRule(
                                    id = UUID.randomUUID().toString(),
                                    pkg = null,
                                    matchField = MatchField.PRIORITY,
                                    pattern = MessagePriority.HIGH.name,
                                    taps = 2,
                                    strong = null,
                                    bypassMerge = false,
                                ),
                            )
                            st.copy(messageRules = starter)
                        }
                        onClose()
                    },
                )
            }

            // 1. App scope (completely independent from Other messages)
            Column(verticalArrangement = Arrangement.spacedBy(Space.INLINE.dp)) {
                Label("App")
                val quickApps = remember(s.messageRules, pkg) {
                    (s.messageRules.mapNotNull { it.pkg } + listOfNotNull(pkg))
                        .distinct()
                        .sortedBy { appLabel(context, it).lowercase() }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RuleChip(
                        label = "Any app",
                        selected = pkg == null,
                        onClick = { pkg = null },
                    )
                    quickApps.forEach { p ->
                        RuleChip(
                            label = appLabel(context, p),
                            selected = pkg == p,
                            onClick = { pkg = p },
                        )
                    }
                    RuleChip(
                        label = if (quickApps.isEmpty()) "Choose app…" else "+ Choose app…",
                        selected = false,
                        accentAction = true,
                        onClick = { pickingApp = true },
                    )
                }
                Text(
                    "Works on its own — no need to add this app to Other messages.",
                    style = Type.small,
                    color = a.muted,
                )
            }

            // 2. Match condition
            Column(verticalArrangement = Arrangement.spacedBy(Space.INLINE.dp)) {
                Label("Match when")
                Seg(
                    options = listOf(
                        MatchField.TEXT_OR_TITLE to "Any text",
                        MatchField.TITLE to "Title",
                        MatchField.PRIORITY to "Priority",
                        MatchField.REGEX to "Regex",
                    ),
                    selected = matchField,
                ) { next ->
                    matchField = next
                }

                if (matchField == MatchField.PRIORITY) {
                    Column {
                        listOf(
                            MessagePriority.MAX to ("Urgent (Max)" to "ntfy priority 5 or urgent channel"),
                            MessagePriority.HIGH to ("High" to "ntfy priority 4 or high-importance alert"),
                            MessagePriority.DEFAULT to ("Default" to "ntfy priority 3 or normal alert"),
                        ).forEachIndexed { i, (prio, labels) ->
                            LineRow(i == 0, onClick = { priorityChoice = prio }) {
                                Mark(priorityChoice == prio, radio = true)
                                TwoLine(labels.first, Modifier.weight(1f)) { Sub(labels.second) }
                            }
                        }
                    }
                } else {
                    val hint = when (matchField) {
                        MatchField.TITLE -> "Title contains (comma-separated)"
                        MatchField.REGEX -> "Regex, e.g. ^(gmail|telegram):.*urgent"
                        else -> "Keywords or emoji, e.g. 🚨, URGENT"
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .border(1.dp, if (regexError != null) a.warn else a.outline, CircleShape)
                            .background(a.bg)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (pattern.isEmpty()) Text(hint, style = Type.body, color = a.muted)
                            BasicTextField(
                                value = pattern,
                                onValueChange = { pattern = it },
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Match pattern" },
                                singleLine = true,
                                textStyle = Type.body.copy(color = a.ink),
                                cursorBrush = SolidColor(a.accent),
                            )
                        }
                        if (pattern.isNotEmpty()) {
                            Box(
                                Modifier
                                    .padding(start = 8.dp)
                                    .clip(CircleShape)
                                    .semantics { contentDescription = "Clear pattern" }
                                    .clickable(role = Role.Button, onClickLabel = "Clear pattern") { pattern = "" }
                                    .padding(4.dp),
                            ) {
                                GlyphIcon(Glyph.CLOSE, 16.dp, a.muted)
                            }
                        }
                    }
                    if (regexError != null) {
                        Text(regexError, style = Type.small, color = a.warn)
                    } else if (matchField != MatchField.REGEX) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Label("Insert:", Modifier.align(Alignment.CenterVertically))
                            QUICK_TOKENS.forEach { tok ->
                                RuleChip(
                                    label = tok,
                                    selected = false,
                                    onClick = {
                                        val existingTerms = Rules.splitTerms(pattern)
                                        if (tok !in existingTerms) {
                                            pattern = (existingTerms + tok).joinToString(", ")
                                        }
                                    },
                                )
                            }
                        }
                        Text(
                            "Separate multiple keywords with commas — matching any one triggers this rule.",
                            style = Type.small,
                            color = a.muted,
                        )
                    }
                }
            }

            // 3. Buzz pattern (1×..5× + Rhythm + live Try)
            Column(verticalArrangement = Arrangement.spacedBy(Space.INLINE.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label("Buzz pattern")
                        Rhythm(taps)
                    }
                    Pill("Try ${taps}×", { engine.testBuzz(taps, strongOverride) }, filled = false, small = true)
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    (Rules.MIN_TAPS..Rules.MAX_TAPS).forEach { n ->
                        val selected = taps == n
                        val shape = RoundedCornerShape(Radius.NOTE)
                        Box(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(shape)
                                .background(if (selected) a.tintStrong else a.bg)
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) a.accent else a.line,
                                    shape = shape,
                                )
                                .clickable(role = Role.RadioButton) { taps = n }
                                .semantics { contentDescription = "Buzz ${tapsWord(n)}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${n}×",
                                style = Type.bodyMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                                color = if (selected) a.accent else a.ink,
                            )
                        }
                    }
                }
            }

            // 4. Haptic strength & timing
            Column(verticalArrangement = Arrangement.spacedBy(Space.INLINE.dp)) {
                Label("Strength override")
                Seg(
                    options = listOf(
                        StrengthChoice.DEFAULT to "Default",
                        StrengthChoice.GENTLE to "Gentle",
                        StrengthChoice.STRONG to "Strong",
                    ),
                    selected = strengthChoice,
                ) { strengthChoice = it }

                LineRow(true, onClick = { bypassMerge = !bypassMerge }) {
                    TwoLine("Skip 15 s merge", Modifier.weight(1f)) {
                        Sub("Always buzz immediately even right after another alert")
                    }
                    AirSwitch(bypassMerge, { bypassMerge = it })
                }

                if (existing != null) {
                    LineRow(false, onClick = { enabled = !enabled }) {
                        TwoLine("Rule enabled", Modifier.weight(1f)) {
                            Sub(if (enabled) "Active in priority order" else "Paused without deleting")
                        }
                        AirSwitch(enabled, { enabled = it })
                    }
                }
            }

            // 5. Priority order & delete (when editing an existing rule)
            if (existing != null) {
                Column(verticalArrangement = Arrangement.spacedBy(Space.INLINE.dp)) {
                    if (s.messageRules.size > 1) {
                        Label("Priority order (top rule wins)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pill(
                                text = "Move up",
                                onClick = {
                                    engine.store.update { st ->
                                        val idx = st.messageRules.indexOfFirst { it.id == existing.id }
                                        if (idx > 0) {
                                            val list = st.messageRules.toMutableList()
                                            val item = list.removeAt(idx)
                                            list.add(idx - 1, item)
                                            st.copy(messageRules = list)
                                        } else st
                                    }
                                },
                                filled = false,
                                small = true,
                                enabled = existingIndex > 0,
                            )
                            Pill(
                                text = "Move down",
                                onClick = {
                                    engine.store.update { st ->
                                        val idx = st.messageRules.indexOfFirst { it.id == existing.id }
                                        if (idx >= 0 && idx < st.messageRules.lastIndex) {
                                            val list = st.messageRules.toMutableList()
                                            val item = list.removeAt(idx)
                                            list.add(idx + 1, item)
                                            st.copy(messageRules = list)
                                        } else st
                                    }
                                },
                                filled = false,
                                small = true,
                                enabled = existingIndex < s.messageRules.lastIndex,
                            )
                        }
                    }
                    TextAction("Delete rule", onClick = {
                        engine.store.update { st -> st.copy(messageRules = st.messageRules.filterNot { it.id == existing.id }) }
                        onClose()
                    }, curve = Curve.BIN)
                }
            }
        }
    }
}

/**
 * Searchable full installed-apps picker hosted inside [MessageRuleSheet] so any rule can target
 * any installed app (or "Any app") without touching "Other messages".
 */
@Composable
private fun RuleAppPickerSheet(
    engine: Engine,
    s: Settings,
    selectedPkg: String?,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (String?) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val a = LocalAirColors.current
    val installed by AppList.apps.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        if (AppList.apps.value == null) AppList.refresh(context.applicationContext)
    }
    val weekCounts = remember {
        engine.log.entries.value.filter { it.kind == Kind.MESSAGE }.groupingBy { it.pkg }.eachCount()
    }
    val rulePkgs = remember(s.messageRules) { s.messageRules.mapNotNull { it.pkg }.toSet() }
    val talk = remember { talkApps(context) }

    val ordered = remember(installed, selectedPkg, rulePkgs) {
        installed?.let { base ->
            val knownPkgs = base.map { it.pkg }.toSet()
            val extras = (rulePkgs + listOfNotNull(selectedPkg))
                .filter { it !in knownPkgs }
                .map { AppInfo(it, appLabel(context, it)) }
            (base + extras).sortedWith(
                compareBy<AppInfo>(
                    { it.pkg != selectedPkg },
                    { it.pkg !in rulePkgs },
                    { it.pkg !in talk },
                    { -(weekCounts[it.pkg] ?: 0) },
                    { talk.indexOf(it.pkg).let { i -> if (i < 0) Int.MAX_VALUE else i } },
                    { it.label.lowercase() },
                )
            )
        }
    }

    Sheet(title = "Choose app", onClose = onBack, action = "Back", onAction = onBack) {
        SearchField(query, "Search apps", onChange = onQueryChange)
        val trimmed = query.trim()
        val shown = ordered.orEmpty().filter {
            trimmed.isEmpty() || it.label.contains(trimmed, ignoreCase = true) || it.pkg.contains(trimmed, ignoreCase = true)
        }
        if (ordered == null) {
            Label("Reading your apps…", Modifier.height(360.dp))
        }
        val list = rememberLazyListState()
        LazyColumn(
            Modifier
                .weight(1f, fill = false)
                .heightIn(max = 420.dp)
                .edgeFades(list, a.surface),
            state = list,
        ) {
            if (trimmed.isEmpty()) {
                item(key = "__any_app__") {
                    LineRow(first = true, onClick = { onSelect(null) }) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(a.tint),
                            contentAlignment = Alignment.Center,
                        ) {
                            CurveIcon(Curve.APPS, 18.dp, a.accent)
                        }
                        TwoLine("Any app", Modifier.weight(1f)) {
                            Sub("Matches notifications from any app")
                        }
                        Mark(selectedPkg == null, radio = true)
                    }
                }
            }
            itemsIndexed(shown, key = { _, app -> app.pkg }) { i, app ->
                val n = weekCounts[app.pkg] ?: 0
                LineRow(first = trimmed.isNotEmpty() && i == 0, onClick = { onSelect(app.pkg) }) {
                    AppIcon(app.pkg, 36.dp)
                    TwoLine(app.label, Modifier.weight(1f), if (n > 0) ({ Sub("$n this week") }) else null)
                    Mark(selectedPkg == app.pkg, radio = true)
                }
            }
            if (ordered != null && shown.isEmpty() && trimmed.isNotEmpty()) {
                item(key = "__empty__") {
                    Text(
                        "No apps match “$trimmed”.",
                        style = Type.small,
                        color = a.muted,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleChip(
    label: String,
    selected: Boolean,
    accentAction: Boolean = false,
    onClick: () -> Unit,
) {
    val a = LocalAirColors.current
    Box(
        Modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(if (selected) a.tintStrong else a.bg)
            .border(1.dp, if (selected || accentAction) a.accent else a.line, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = Type.smallMedium,
            color = if (selected || accentAction) a.accent else a.ink,
            maxLines = 1,
        )
    }
}
