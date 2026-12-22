package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.core.AskDialog
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.ui.chat.ChatFormCard
import io.github.erikfrish.herdline.ui.chat.FORM_INVALID
import io.github.erikfrish.herdline.ui.chat.FORM_NOT_OPEN
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import org.json.JSONObject
import io.github.erikfrish.herdline.core.AskDraft
import io.github.erikfrish.herdline.core.AskQuestion
import io.github.erikfrish.herdline.core.AskRefusal
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.AgentChoiceRow
import io.github.erikfrish.herdline.ui.chat.ChatActions
import io.github.erikfrish.herdline.ui.chat.ChatButton
import io.github.erikfrish.herdline.ui.chat.ChatButtonKind
import io.github.erikfrish.herdline.ui.chat.ChatButtonText
import io.github.erikfrish.herdline.ui.chat.ChatCard
import io.github.erikfrish.herdline.ui.chat.ChatColors
import io.github.erikfrish.herdline.ui.chat.ChatReveal
import io.github.erikfrish.herdline.ui.chat.ChatShapes
import io.github.erikfrish.herdline.ui.session.HexFieldMicButton
import io.github.erikfrish.herdline.ui.session.rememberHexFieldTarget
import io.github.erikfrish.herdline.ui.chat.ChatPill
import io.github.erikfrish.herdline.ui.chat.ChatSpace
import io.github.erikfrish.herdline.ui.chat.ChatStepTabs
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.CommandBlock
import io.github.erikfrish.herdline.ui.chat.commandAsk
import io.github.erikfrish.herdline.ui.chat.destructiveCommand
import io.github.erikfrish.herdline.ui.chat.chatChoiceColors
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import io.github.erikfrish.herdline.core.OmpAsk
import io.github.erikfrish.herdline.core.OmpControl
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton

/** A single-choice question that asks leave to run a command: the answer is the user's to give, never a default. */
internal fun isApproval(q: AskQuestion): Boolean = !q.isText && !q.multi && commandAsk(q.description) != null

/** [dialog] with every approval unanswered and required, whatever the host marked as checked. */
internal fun withoutApprovalDefaults(dialog: AskDialog): AskDialog =
    if (dialog.questions.none(::isApproval)) dialog
    else dialog.copy(questions = dialog.questions.map { q ->
        if (isApproval(q)) q.copy(required = true, initial = q.initial.copy(selected = emptyList(), otherOn = false)) else q
    })

/** The label of the option that refuses, when the question has one. */
internal fun denyOption(q: AskQuestion): String? =
    q.options.firstOrNull { o -> o.label.trim().let { it.startsWith("deny", ignoreCase = true) || it.startsWith("reject", ignoreCase = true) } }?.label

/**
 * An `ask` of an ordinary OMP as the omp-native card draws it: a tab per question and a Review, one question per step,
 * an optional note, and the actions Back / Next or Submit. An approval starts with no choice, so Submit waits for one,
 * and has Deny at the start of its footer, which answers the Deny option at once. The header's collapse folds the card
 * to a chip that reopens it; its menu holds Dismiss, which closes the ask as Esc does in the terminal: the agent's
 * turn ends, which is not what Deny does (Deny answers and the agent carries on).
 */
@Composable
fun OmpAskCard(asked: AskDialog, control: OmpControl, c: TspColors, modifier: Modifier = Modifier) {
    asked.deck?.let { cards ->
        io.github.erikfrish.herdline.ui.chat.OmpDeckCard(asked, cards, control, c.chat, modifier)
        return
    }
    asked.native?.let { native ->
        OmpNativeCard(asked, native, control, c, modifier)
        return
    }
    val dialog = remember(asked) { withoutApprovalDefaults(asked) }
    val drafts = remember(dialog.id) { mutableStateMapOf<String, AskDraft>() }
    var sending by remember(dialog.id) { mutableStateOf(false) }
    var refused by remember(dialog.id) { mutableStateOf<AskRefusal?>(null) }
    var refusedReason by remember(dialog.id) { mutableStateOf("") }
    // After "uncertain" OMP may already have the answer: stay locked for this dialog, as the ingress forms do.
    var uncertain by remember(dialog.id) { mutableStateOf(false) }
    var step by rememberSaveable(dialog.id) { mutableIntStateOf(0) }
    var hidden by rememberSaveable(dialog.id) { mutableStateOf(false) }
    var noteOpen by rememberSaveable(dialog.id, step) { mutableStateOf(false) }
    var menu by remember(dialog.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val canCancel by control.canCancelAsk.collectAsState()
    val chat = c.chat
    if (hidden) {
        ChatPill(stringResource(R.string.ask_show), on = true, chat, modifier.testTag("ask:chip")) { hidden = false }
        return
    }
    val n = dialog.questions.size
    val steps = OmpAsk.steps(n)
    val at = step.coerceIn(0, steps - 1)
    val review = OmpAsk.isReview(n, at)
    val last = at == steps - 1
    fun submit(answers: org.json.JSONArray) {
        sending = true
        refused = null
        scope.launch {
            val reason = control.answer(dialog.id, answers)
            sending = false
            if (reason != null) {
                refusedReason = reason
                refused = OmpAsk.refusal(reason)
                if (refused == AskRefusal.Uncertain) uncertain = true
            }
            control.refreshDialogs()
        }
    }
    ChatCard(chat, modifier.testTag("ask:card")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (dialog.questions.any(::isApproval)) R.string.ask_header_approval else R.string.ask_header_question),
                color = c.muted, style = ChatType.label, modifier = Modifier.weight(1f),
            )
            if (canCancel) {
                Box {
                    IconButton({ menu = true }, Modifier.testTag("ask:menu")) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.ask_more), tint = c.muted)
                    }
                    GlassMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ask_dismiss)) },
                            enabled = !sending && !uncertain,
                            modifier = Modifier.testTag("ask:cancel"),
                            onClick = {
                                menu = false
                                sending = true
                                scope.launch {
                                    val reason = control.cancelAsk(dialog.id)
                                    sending = false
                                    if (reason != null && reason != "gone") {
                                        refusedReason = reason
                                        refused = OmpAsk.refusal(reason)
                                    }
                                    control.refreshDialogs()
                                }
                            },
                        )
                    }
                }
            }
            IconButton({ hidden = true }, Modifier.testTag("ask:hide")) {
                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.ask_hide), tint = c.muted)
            }
        }
        if (n > 1) {
            val reviewLabel = stringResource(R.string.ask_review)
            val labels = remember(dialog, reviewLabel) { dialog.questions.mapIndexed { i, q -> q.header ?: (i + 1).toString() } + reviewLabel }
            ChatStepTabs(labels, at, chat) { step = it }
        }
        val q = dialog.questions.getOrNull(at)
        if (q != null) {
            val draft = drafts[q.id] ?: q.initial
            QuestionView(q, draft, c, showHeader = n == 1, enabled = !sending && !uncertain) { next ->
                drafts[q.id] = next
                if (!uncertain) refused = null
                // One question, one pick: the pick is the answer (an approval still waits for its Submit).
                if (oneTap(dialog) && !next.otherOn && next.selected.isNotEmpty() && !sending && !uncertain) OmpAsk.answers(dialog, drafts)?.let(::submit)
            }
            if (noteOpen || draft.note.isNotEmpty()) {
                val noteLabel = stringResource(R.string.ask_note_hint)
                OutlinedTextField(
                    value = draft.note, onValueChange = { drafts[q.id] = draft.copy(note = it) }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = noteLabel }.testTag("ask:note"),
                    placeholder = { Text(stringResource(R.string.ask_note_hint)) }, textStyle = MaterialTheme.typography.bodyMedium, minLines = 2,
                    readOnly = sending || uncertain, shape = ChatShapes.field, colors = askFieldColors(chat),
                )
            } else {
                TextButton({ noteOpen = true }, Modifier.heightIn(min = 48.dp).testTag("ask:note_toggle")) {
                    Text(stringResource(R.string.ask_add_note), color = c.muted, style = ChatType.button)
                }
            }
        } else {
            Review(dialog, drafts, c)
        }
        val ready = OmpAsk.ready(dialog, drafts)
        refused?.let { Text(when (it) {
            AskRefusal.Gone -> stringResource(R.string.ask_refused_gone)
            AskRefusal.BadAnswer -> stringResource(R.string.ask_refused_bad_answer)
            AskRefusal.Uncertain -> stringResource(R.string.ask_refused_uncertain)
            AskRefusal.Other -> stringResource(R.string.ask_refused_other) + " ($refusedReason)"
        }, color = chat.err, fontSize = 13.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("ask:refused")) }
        val deny = q?.takeIf { n == 1 }?.let(::denyOption)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            when {
                deny != null && q != null -> ChatButton(
                    {
                        val denied = drafts + (q.id to OmpAsk.toggle(q, drafts[q.id] ?: q.initial, deny))
                        drafts[q.id] = denied.getValue(q.id)
                        OmpAsk.answers(dialog, denied)?.let(::submit)
                    },
                    chat, Modifier.testTag("ask:deny"), ChatButtonKind.Secondary, enabled = !sending && !uncertain,
                ) { ChatButtonText(stringResource(R.string.ask_deny)) }
                at > 0 -> ChatButton({ step = at - 1 }, chat, Modifier.testTag("ask:back")) { ChatButtonText(stringResource(R.string.ask_back)) }
                else -> Spacer(Modifier.width(1.dp))
            }
            if (!last) {
                ChatButton({ step = at + 1 }, chat, Modifier.testTag("ask:next"), ChatButtonKind.Primary, enabled = OmpAsk.stepProblem(dialog, drafts, at) == null) {
                    ChatButtonText(stringResource(R.string.ask_next))
                }
            } else if (q == null || !oneTap(dialog) || drafts[q.id]?.otherOn == true || refused != null) {
                ChatButton(
                    onClick = { OmpAsk.answers(dialog, drafts)?.let(::submit) },
                    colors = chat, modifier = Modifier.testTag("ask:submit"), kind = ChatButtonKind.Primary,
                    enabled = OmpAsk.canSubmit(ready, sending, uncertain),
                ) { ChatButtonText(stringResource(R.string.ask_submit)) }
            }
        }
    }
}

/** The Review step: each question with what will be sent, a missing required answer in the error colour. */
@Composable
private fun Review(dialog: AskDialog, drafts: Map<String, AskDraft>, c: TspColors) {
    Column(verticalArrangement = Arrangement.spacedBy(ChatSpace.md)) {
        for (q in dialog.questions) {
            val d = drafts[q.id] ?: q.initial
            val summary = OmpAsk.summary(q, d)
            Column(verticalArrangement = Arrangement.spacedBy(ChatSpace.xs)) {
                Text(q.header ?: q.question, color = c.muted, style = ChatType.aside)
                if (OmpAsk.problem(q, d) != null) Text(stringResource(R.string.ask_required), color = c.chat.err, style = ChatType.body)
                else Text(summary.ifEmpty { "—" }, color = c.text, style = ChatType.body)
                if (d.note.isNotBlank()) Text(d.note.trim(), color = c.dim, style = ChatType.aside)
            }
        }
    }
}

@Composable
private fun QuestionView(q: AskQuestion, draft: AskDraft, c: TspColors, showHeader: Boolean, enabled: Boolean, change: (AskDraft) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(ChatSpace.sm)) {
        Row(horizontalArrangement = Arrangement.spacedBy(ChatSpace.sm + 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showHeader) q.header?.let { TspBadgeChip(it, c.accent, Modifier) }
            if (q.required && OmpAsk.problem(q, draft) != null) Text(stringResource(R.string.ask_required), color = c.dim, fontSize = 11.sp)
        }
        Text(q.question, color = c.text, style = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium))
        // A command the agent wants to run is code, not prose; a destructive one is never "recommended".
        val command = commandAsk(q.description)
        val destructive = command?.let { destructiveCommand(it.command) } == true
        if (command != null) {
            Text(command.lead, color = c.muted, style = ChatType.aside, modifier = Modifier.testTag("ask:description"))
            CommandBlock(command.command, c.chat, destructive = destructive)
        } else {
            q.description?.let { Text(it, color = c.muted, style = ChatType.aside, modifier = Modifier.testTag("ask:description")) }
        }
        if (q.isText) {
            // Spoken text suits free prose, not a secret, a number or an address.
            val dictatable = enabled && q.text !in setOf("password", "number", "integer", "range", "email", "url")
            val id = "ask:${q.id}"
            if (dictatable) rememberHexFieldTarget(id, q.question) { change(draft.copy(text = appended(draft.text, it))) }
            OutlinedTextField(
                value = draft.text, onValueChange = { change(draft.copy(text = it)) }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = q.question }.testTag("ask:text"),
                readOnly = !enabled, shape = ChatShapes.field, colors = askFieldColors(c.chat),
                trailingIcon = if (dictatable) {
                    { HexFieldMicButton(id, q.question, enabled = true, tint = c.chat.accentText) }
                } else {
                    null
                },
                singleLine = q.text != "textarea", minLines = if (q.text == "textarea") 3 else 1, textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = when (q.text) {
                    "number", "integer", "range" -> KeyboardType.Number
                    "email" -> KeyboardType.Email
                    "url" -> KeyboardType.Uri
                    "password" -> KeyboardType.Password
                    else -> KeyboardType.Text
                }),
                visualTransformation = if (q.text == "password") PasswordVisualTransformation() else VisualTransformation.None,
            )
            return@Column
        }
        val tone = chatChoiceColors(c.chat)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ChatSpace.xs)) {
            for (o in q.options) {
                AgentChoiceRow(
                    AnnotatedString(o.label), o.description?.let { AnnotatedString(it) }, o.label in draft.selected, q.multi, enabled = enabled, recommended = !destructive && o.label in q.recommended, colors = tone,
                ) { change(OmpAsk.toggle(q, draft, o.label)) }
            }
            if (q.other) {
                AgentChoiceRow(
                    AnnotatedString(stringResource(R.string.ask_other)), null, draft.otherOn, q.multi, enabled = enabled, recommended = false, colors = tone,
                ) { change(OmpAsk.toggleOther(q, draft)) }
            }
        }
        if (q.other) {
            ChatReveal(draft.otherOn) {
                val otherLabel = stringResource(R.string.ask_type_own)
                val id = "ask:${q.id}:other"
                if (enabled) rememberHexFieldTarget(id, q.question + " · " + stringResource(R.string.ask_other)) { change(draft.copy(other = appended(draft.other, it))) }
                OutlinedTextField(
                    value = draft.other, onValueChange = { change(draft.copy(other = it)) }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = otherLabel },
                    readOnly = !enabled, shape = ChatShapes.field, colors = askFieldColors(c.chat),
                    trailingIcon = if (enabled) {
                        { HexFieldMicButton(id, q.question + " · " + stringResource(R.string.ask_other), enabled = true, tint = c.chat.accentText) }
                    } else {
                        null
                    },
                    singleLine = true, placeholder = { Text(stringResource(R.string.ask_type_own)) }, textStyle = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** [spoken] after what is typed, with one space between. */
private fun appended(typed: String, spoken: String): String = if (typed.isBlank()) spoken else "${typed.trimEnd()} $spoken"

/** The ask's text fields: a soft tint on the card, a hairline that turns to the accent on focus. */
@Composable
private fun askFieldColors(c: ChatColors): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = c.text, unfocusedTextColor = c.text,
    focusedContainerColor = c.bg.copy(alpha = 0.85f), unfocusedContainerColor = c.bg.copy(alpha = 0.55f),
    focusedBorderColor = c.accentText, unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    cursorColor = c.accentText,
    focusedPlaceholderColor = c.muted, unfocusedPlaceholderColor = c.muted,
)

/** A dialog of one single-choice question that is no approval: a tap on an option answers it. */
internal fun oneTap(dialog: AskDialog): Boolean =
    dialog.questions.singleOrNull()?.let { q -> !q.isText && !q.multi && q.card == null && !isApproval(q) } == true

/** The host's refusal of an answer to a listed OMP dialog, in the words of the form card's results. */
internal fun nativeRefusal(reason: String): String = when (reason) {
    "gone" -> FORM_NOT_OPEN
    "bad_answer" -> FORM_INVALID
    else -> reason
}

/**
 * A dialog the host lists as OMP does (a form as OMP parsed it, a tool approval): drawn by the form and
 * approval cards and answered in OMP's own shape. A declinable one (an MCP elicitation) declines; any
 * other closes as Esc does in the terminal, where the host can.
 */
@Composable
private fun OmpNativeCard(asked: AskDialog, native: ChatDialog, control: OmpControl, c: TspColors, modifier: Modifier) {
    var submitting by remember(asked.id) { mutableStateOf(false) }
    var error by remember(asked.id) { mutableStateOf<String?>(null) }
    val canCancel by control.canCancelAsk.collectAsState()
    val scope = rememberCoroutineScope()
    fun answer(body: JSONObject) {
        submitting = true
        error = null
        scope.launch {
            error = control.answer(asked.id, OmpAsk.nativeAnswers(body))?.let(::nativeRefusal)
            submitting = false
            control.refreshDialogs()
        }
    }
    val onCancel: (() -> Unit)? = when {
        native.raw.optBoolean("declinable") -> { { answer(JSONObject().put("decline", true)) } }
        canCancel && native.kind != "approve" -> {
            {
                submitting = true
                scope.launch {
                    error = control.cancelAsk(asked.id)?.takeIf { it != "gone" }?.let(::nativeRefusal)
                    submitting = false
                    control.refreshDialogs()
                }
            }
        }
        else -> null
    }
    ChatFormCard(
        native, c.chat, submitting, error, onSubmit = { body, _ -> answer(body) }, modifier = modifier.testTag("ask:native"),
        onCancel = onCancel, deadline = asked.timeout?.let { t -> asked.at?.plus(t) },
    )
}
