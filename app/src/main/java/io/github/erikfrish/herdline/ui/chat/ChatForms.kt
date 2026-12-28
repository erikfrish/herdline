package io.github.erikfrish.herdline.ui.chat

import android.graphics.Bitmap
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import io.github.erikfrish.herdline.ui.glass.menuColor
import io.github.erikfrish.herdline.ui.glass.MenuShape
import io.github.erikfrish.herdline.ui.components.EmphasizedDecelerate
import io.github.erikfrish.herdline.ui.components.AgentChoiceRow
import io.github.erikfrish.herdline.ui.components.ChoiceColors
import io.github.erikfrish.herdline.ui.components.Haptic
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.ChatForm
import io.github.erikfrish.herdline.core.ChatFormAnswer
import io.github.erikfrish.herdline.core.FormBlock
import io.github.erikfrish.herdline.core.FormField
import io.github.erikfrish.herdline.core.FormOption
import io.github.erikfrish.herdline.core.FormSpan
import io.github.erikfrish.herdline.core.MediaRefusal
import io.github.erikfrish.herdline.core.choiceValue
import io.github.erikfrish.herdline.core.formFieldError
import io.github.erikfrish.herdline.core.formText
import io.github.erikfrish.herdline.core.textValue
import io.github.erikfrish.herdline.ui.session.HexFieldMicButton
import io.github.erikfrish.herdline.ui.session.rememberHexFieldTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The host's result codes for a form answer that was not taken (`submitError`). */
internal const val FORM_NOT_OPEN = "not_open"
internal const val FORM_INVALID = "invalid"
internal const val FORM_KIND_MISMATCH = "kind_mismatch"
/** No word came back: the answer may or may not have reached the agent, so nothing is resent. */
internal const val FORM_UNCONFIRMED = "unconfirmed"

/** The host's word for an answer or a decline it took. */
private val DIALOG_TAKEN = setOf("submitted", "cancelled")

/**
 * The feel of the host's answer [code] to a question's or approval's answer or decline: [Haptic.Sent] once it
 * was taken, [Haptic.Failed] for any refusal, nothing while unknown (null: it may still have gone).
 */
internal fun dialogCue(code: String?): Haptic? = when (code) {
    null -> null
    in DIALOG_TAKEN -> Haptic.Sent
    else -> Haptic.Failed
}

/** One choice field's draft: the picked option values, and the "Other" answer when [otherOn]. */
internal data class ChoiceDraft(val selected: List<String>, val otherOn: Boolean = false, val otherText: String = "")

/** A form's draft: per field name, the choice state or the typed text. */
internal data class FormAnswers(val choices: Map<String, ChoiceDraft>, val texts: Map<String, String>) {
    fun choice(field: FormField.Choice): ChoiceDraft = choices[field.name] ?: ChoiceDraft(emptyList())
    fun text(field: FormField.Text): String = texts[field.name] ?: field.value
    fun with(field: FormField.Choice, draft: ChoiceDraft) = copy(choices = choices + (field.name to draft))
    fun with(field: FormField.Text, text: String) = copy(texts = texts + (field.name to text))
}

/** The form as OMP opened it: checked options and given values, never a disabled option. */
internal fun initialAnswers(form: ChatForm): FormAnswers = FormAnswers(
    form.fields.filterIsInstance<FormField.Choice>().associate { field ->
        field.name to ChoiceDraft(field.options.filter { it.checked && !it.disabled }.map { it.value })
    },
    form.fields.filterIsInstance<FormField.Text>().associate { it.name to it.value },
)

/** [field]'s value in OMP's shape, through the parent's helpers. */
internal fun fieldValue(field: FormField, answers: FormAnswers): Any? = when (field) {
    is FormField.Text -> textValue(field, answers.text(field))
    is FormField.Choice -> answers.choice(field).let { choiceValue(field, it.selected, it.otherText.takeIf { _ -> it.otherOn }) }
}

/**
 * The submitted `data`: hidden values, every active text field, and each
 * active choice as [choiceValue] gives it. An array field keeps its `[]`
 * when nothing is picked; a single choice with no answer is left out, as a
 * browser leaves an unchecked radio group out of its form data. A field
 * whose conditions do not hold is not answerable and is never sent.
 */
internal fun formData(form: ChatForm, answers: FormAnswers): JSONObject = form.active(JSONObject().also { data ->
    form.hidden.forEach { (name, value) -> data.put(name, value) }
    form.fields.forEach { field ->
        fieldValue(field, answers)?.let { data.put(field.name, it) }
    }
})

/** The fields shown now: those whose conditions hold for the draft. */
internal fun activeNames(form: ChatForm, answers: FormAnswers): Set<String> =
    form.activeFields(formData(form, answers)).mapTo(HashSet()) { it.name }

/** The local reason per active field name; the host validates again on submit. */
internal fun formErrors(form: ChatForm, answers: FormAnswers): Map<String, String> {
    val active = activeNames(form, answers)
    return form.fields.filter { it.name in active }.mapNotNull { field -> formFieldError(field, fieldValue(field, answers))?.let { field.name to it } }.toMap()
}

/** A short "what was answered" for a settled question: each active field's chosen labels or typed text. */
internal fun answerSummary(form: ChatForm, answers: FormAnswers): String {
    val active = activeNames(form, answers)
    return form.fields.filter { it.name in active }.mapNotNull { field ->
        when (field) {
            is FormField.Text -> answers.text(field).trim().takeIf(String::isNotEmpty)?.let { if (field.type == "password") "••••" else it }
            is FormField.Choice -> answers.choice(field).let { draft ->
                val labels = field.options.filter { it.value in draft.selected }.map { formText(it.label).substringBefore(" — ").ifBlank { it.value } }
                (labels + listOfNotNull(draft.otherText.trim().takeIf { draft.otherOn && it.isNotEmpty() })).joinToString(", ").takeIf(String::isNotEmpty)
            }
        }
    }.joinToString("; ").take(SUMMARY_MAX)
}

private const val SUMMARY_MAX = 200

/** How a question this phone acted on ended; such a card takes no more input. */
sealed interface DialogSettled {
    data class Answered(val summary: String) : DialogSettled
    data object Declined : DialogSettled
    data object NoLongerAsked : DialogSettled
    data object AnsweredElsewhere : DialogSettled
    /** An approval the host took, shown as the host's confirmed word. */
    data class Approval(val approved: Boolean, val title: String) : DialogSettled
}

/** [value] without a trailing ".0" when it is whole. */
internal fun plainNumber(value: Double): String =
    if (value == Math.floor(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()

/** Names of [form]'s password fields, whose text never leaves memory. */
internal fun secretFields(form: ChatForm): Set<String> =
    form.fields.filter { it is FormField.Text && it.type == "password" }.map { it.name }.toSet()

/**
 * The draft as saved state, without the [secret] fields: no value and no
 * length of a password is written; they come back blank.
 */
internal fun answersSaver(secret: Set<String>) = Saver<FormAnswers, String>(
    save = { answers ->
        JSONObject()
            .put("choices", JSONObject().also { all ->
                answers.choices.forEach { (name, draft) ->
                    all.put(name, JSONObject().put("selected", JSONArray(draft.selected)).put("otherOn", draft.otherOn).put("otherText", draft.otherText))
                }
            })
            .put("texts", JSONObject(answers.texts.filterKeys { it !in secret }))
            .toString()
    },
    restore = { saved ->
        val json = JSONObject(saved)
        val choices = json.getJSONObject("choices")
        val texts = json.getJSONObject("texts")
        FormAnswers(
            choices.keys().asSequence().associateWith { name ->
                val draft = choices.getJSONObject(name)
                val selected = draft.getJSONArray("selected")
                ChoiceDraft((0 until selected.length()).map(selected::getString), draft.getBoolean("otherOn"), draft.getString("otherText"))
            },
            texts.keys().asSequence().associateWith(texts::getString) + secret.associateWith { "" },
        )
    },
)


/**
 * An agent's question as a native form: every section, its context and its
 * fields, with an explicit Submit that hands `{data}` to [onSubmit]. Nothing
 * is sent by a key or by a default; only a form whose one question is a
 * single choice is answered by the tap on an option ([instantChoice]). The draft lives per
 * [ChatDialog.id], so a new dialog never inherits an old answer, and it
 * survives a failed submit. While [submitting], or once the host says the
 * dialog is no longer open, the form shows the answer but takes no input.
 * [blocked], the reason no answer can go now (offline, a failed read), takes
 * no input either, and says so in one line instead of a progress the user
 * never started. [onCancel], when the host takes a decline, is a Decline as
 * easy as Submit: same row, same size, neither focused first. [settled]
 * shows how it ended in place of the form.
 */
@Composable
fun ChatFormCard(
    dialog: ChatDialog,
    colors: ChatColors,
    submitting: Boolean,
    submitError: String?,
    onSubmit: (JSONObject, String) -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    blocked: String? = null,
    settled: DialogSettled? = null,
    onTerminal: (() -> Unit)? = null,
    /** When the question closes by itself (OMP's `ask.timeout`), epoch millis. */
    deadline: Long? = null,
) {
    if (settled is DialogSettled.Approval) {
        ApprovalSettledLine(settled, colors, modifier)
        return
    }
    val deck = dialog.form?.takeIf { it.cards.isNotEmpty() }
    if (deck != null && settled == null) {
        DeckFormCard(dialog, deck, colors, submitting, submitError, onSubmit, blocked, modifier)
        return
    }
    approvalPrompt(dialog)?.takeIf { settled == null }?.let { prompt ->
        ApprovalCard(dialog.id, prompt, colors, submitting, submitError, onSubmit, blocked, onTerminal, modifier)
        return
    }
    FormFrame(colors, modifier.chatResize().testTag("chat:form")) {
        Text(
            stringResource(R.string.form_from_agent),
            style = ChatType.label.copy(color = colors.muted),
        )
        val title = dialog.title.ifBlank { stringResource(R.string.form_untitled) }
        Text(title, style = ChatType.heading2.copy(color = colors.text), modifier = Modifier.semantics { heading() })
        val form = dialog.form
        when {
            settled != null -> Notice(
                when (settled) {
                    is DialogSettled.Answered -> stringResource(R.string.form_settled_answered, settled.summary)
                    DialogSettled.Declined -> stringResource(R.string.form_settled_declined)
                    DialogSettled.NoLongerAsked -> stringResource(R.string.form_settled_gone)
                    DialogSettled.AnsweredElsewhere -> stringResource(R.string.form_settled_desktop)
                    is DialogSettled.Approval -> ""
                },
                colors,
                warn = settled is DialogSettled.NoLongerAsked,
                modifier = Modifier.testTag("chat:form:settled"),
            )
            form == null -> {
                Unsupported(dialog, colors)
                if (onCancel != null) {
                    ChatActions { DeclineButton(colors, enabled = !submitting && blocked == null, onCancel) }
                    if (submitting) Progress(R.string.form_declining, colors) else if (blocked != null) Blocked(blocked, colors)
                }
            }
            else -> FormEditor(dialog.id, form, colors, submitting, blocked, submitError, onSubmit, dialog.submittable, onCancel, deadline)
        }
    }
}

/**
 * A settled form as OMP recorded it: each question with its answer marked
 * as the chosen one, read-only. A password answer arrives masked by OMP and
 * is shown as it came. [timedOut]: the form closed before an answer was sent.
 */
@Composable
fun ChatFormAnswers(answers: List<ChatFormAnswer>, timedOut: Boolean, colors: ChatColors, modifier: Modifier = Modifier) {
    if (answers.any { it.verdict != null }) {
        DeckAnswers(answers, colors, modifier)
        return
    }
    FormFrame(colors, modifier.testTag("chat:form:answers")) {
        Text(
            stringResource(if (timedOut) R.string.form_timed_out_label else R.string.form_answered),
            style = ChatType.label.copy(color = if (timedOut) colors.blocked else colors.done),
        )
        if (timedOut) Notice(stringResource(R.string.form_timed_out), colors, warn = true, modifier = Modifier.testTag("chat:form:timed-out"))
        answers.forEach { AnswerRow(it, colors) }
    }
}

@Composable
private fun AnswerRow(answer: ChatFormAnswer, colors: ChatColors) {
    val question = answer.question.ifBlank { answer.name }
    val empty = answer.answer.isBlank()
    val selectedLabels = answer.options.filter { it.selected }.joinToString(", ") { it.label }
    val summaryNeeded = empty || selectedLabels != answer.answer
    val spoken = if (empty) {
        stringResource(R.string.form_answer_none_spoken, question)
    } else {
        stringResource(R.string.form_answer_spoken, question, answer.answer)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = ChatSpace.block)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .testTag("chat:form:answer:${answer.name}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(question, style = ChatType.body.copy(color = colors.text, fontWeight = FontWeight.Medium))
        answer.options.forEach { option ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                if (option.selected) {
                    Icon(Icons.Filled.CheckCircle, null, tint = colors.accentText, modifier = Modifier.size(20.dp))
                } else {
                    Box(Modifier.size(20.dp).border(1.dp, colors.dim, CircleShape))
                }
                Spacer(Modifier.width(12.dp))
                Text(option.label, style = ChatType.body.copy(color = if (option.selected) colors.text else colors.muted), modifier = Modifier.weight(1f))
            }
        }
        if (summaryNeeded) {
            Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                if (empty) {
                    Text(stringResource(R.string.form_no_answer), style = ChatType.body.copy(color = colors.muted, fontStyle = FontStyle.Italic))
                } else {
                    Icon(Icons.Filled.CheckCircle, null, tint = colors.accentText, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(answer.answer, style = ChatType.body.copy(color = colors.text), modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun FormFrame(colors: ChatColors, modifier: Modifier, content: @Composable () -> Unit) {
    ChatCard(colors, modifier.widthIn(max = LocalProseMaxWidth.current)) { content() }
}

@Composable
private fun Unsupported(dialog: ChatDialog, colors: ChatColors) {
    val why = dialog.unsupported
    val subject = why?.subject?.takeIf(String::isNotBlank) ?: stringResource(R.string.form_untitled)
    val text = when (why?.reason) {
        "field" -> stringResource(R.string.form_unsupported_field, subject)
        "condition" -> stringResource(R.string.form_unsupported_condition, subject)
        "link" -> stringResource(R.string.form_unsupported_link, subject)
        "size" -> stringResource(R.string.form_unsupported_size)
        else -> null
    }
    if (text == null) Text(stringResource(R.string.form_kind, dialog.kind), style = ChatType.meta.copy(color = colors.muted))
    Notice(text ?: stringResource(R.string.form_unsupported), colors, warn = true, modifier = Modifier.testTag("chat:form:unsupported"))
}

@Composable
private fun DeclineButton(colors: ChatColors, enabled: Boolean, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    ChatButton(onCancel, colors, modifier.testTag("chat:form:decline"), ChatButtonKind.Secondary, enabled) {
        ChatButtonText(stringResource(R.string.form_decline))
    }
}

/**
 * An OMP tool approval: what the tool would run, as OMP wrote it, and OMP's own answers as buttons,
 * Deny first and Approve last, none focused first. A tap settles the card at once into one quiet
 * line; a refusal from the host brings the choices back with its reason. A tap the screen never
 * took up (another answer still on its way) goes back to the choices too: nothing was sent.
 */
@Composable
private fun ApprovalCard(
    id: String,
    prompt: ApprovalPrompt,
    colors: ChatColors,
    submitting: Boolean,
    submitError: String?,
    onSubmit: (JSONObject, String) -> Unit,
    blocked: String?,
    onTerminal: (() -> Unit)?,
    modifier: Modifier,
) {
    var chosen by remember(id) { mutableStateOf<ApprovalChoice?>(null) }
    val nowSubmitting by rememberUpdatedState(submitting)
    val nowError by rememberUpdatedState(submitError)
    LaunchedEffect(chosen, submitting) {
        if (chosen == null || submitting) return@LaunchedEffect
        // The submit starts in the tap itself; two frames on, a tap that went out is submitting. One that
        // is not never went out, or has ended: the choices come back (with the host's reason, if any).
        withFrameNanos {}
        withFrameNanos {}
        if (!nowSubmitting) chosen = null
    }
    // A refusal ends that answer: the choices stay back even once the error is cleared.
    LaunchedEffect(submitError) { if (submitError != null) chosen = null }
    val approved = stringResource(R.string.approval_approved)
    val denied = stringResource(R.string.approval_denied)
    val motion = io.github.erikfrish.herdline.ui.components.motionAllowed()
    // One item, one key: the card shrinks into its settled line (clipped as it goes), never swapped for a new row
    // that would be drawn over the tool row beneath it.
    androidx.compose.animation.AnimatedContent(
        approvalFace(chosen, submitError),
        transitionSpec = {
            val enter = tween<Float>(if (motion) 200 else 0, easing = EmphasizedDecelerate)
            (androidx.compose.animation.fadeIn(enter) togetherWith androidx.compose.animation.fadeOut(tween(if (motion) 150 else 0))) using
                androidx.compose.animation.SizeTransform(clip = true) { _, _ -> tween(if (motion) 220 else 0, easing = EmphasizedDecelerate) }
        },
        contentKey = { it is ApprovalFace.Pending },
        label = "approvalFace",
    ) { face ->
    when (face) {
        is ApprovalFace.Pending -> Row(
            modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 4.dp).testTag("chat:approval:pending")
                .semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CrookSpinner(Modifier.size(18.dp), color = colors.accent)
            Text(
                listOf(stringResource(if (face.choice.approves) R.string.approval_approving else R.string.approval_denying), prompt.title)
                    .filter(String::isNotBlank).joinToString(" · "),
                style = ChatType.meta.copy(color = colors.muted),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        is ApprovalFace.Choosing -> FormFrame(colors, modifier.testTag("chat:approval")) {
            Text(stringResource(R.string.approval_needed), style = ChatType.label.copy(color = colors.blocked))
            val destructive = remember(prompt.details, prompt.title) {
                destructiveCommand(prompt.details) || destructiveCommand(prompt.title)
            }
            val heading = Modifier.semantics { heading() }
            if (destructive && prompt.details.isBlank()) {
                CommandBlock(prompt.title, colors, heading, destructive = true)
            } else {
                Text(prompt.title.ifBlank { stringResource(R.string.form_untitled) }, style = ChatType.heading2.copy(color = colors.text), modifier = heading)
            }
            if (prompt.details.isNotBlank()) ApprovalDetails(id, prompt.details, colors, destructive)
            face.refusal?.let { Notice(submitErrorText(it), colors, warn = it == FORM_NOT_OPEN, modifier = Modifier.testTag("chat:form:result")) }
            if (face.refusal == FORM_UNCONFIRMED) {
                // It may already have reached OMP: never resent, the way to check is Terminal.
                if (onTerminal != null) {
                    ChatActions {
                        ChatButton(onTerminal, colors, Modifier.testTag("chat:approval:terminal"), ChatButtonKind.Primary) {
                            ChatButtonText(stringResource(R.string.chat_answer_in_terminal))
                        }
                    }
                }
            } else if (!prompt.answerable) {
                // The agent runs an older Chat integration: every answer would be refused, so none is offered.
                Notice(stringResource(R.string.approval_integration_outdated), colors, warn = true, modifier = Modifier.testTag("chat:approval:outdated"))
                if (onTerminal != null) {
                    ChatActions {
                        ChatButton(onTerminal, colors, Modifier.testTag("chat:approval:terminal"), ChatButtonKind.Primary) {
                            ChatButtonText(stringResource(R.string.chat_answer_in_terminal))
                        }
                    }
                }
            } else if (face.refusal != FORM_NOT_OPEN) {
                val enabled = !submitting && blocked == null
                val once = stringResource(if (prompt.onceBesideGrants) R.string.approval_once_beside_grants else R.string.approval_once)
                val session = stringResource(R.string.approval_session)
                val deny = stringResource(R.string.approval_deny)
                val answer: @Composable (ApprovalChoice, Modifier) -> Unit = { choice, place ->
                    val (label, tag) = when (choice) {
                        ApprovalChoice.Once -> once to "once"
                        ApprovalChoice.Session -> session to "session"
                        is ApprovalChoice.Grant -> (if (choice.always) choice.grant.alwaysLabel else choice.grant.label) to (if (choice.always) "always:" else "grant:") + choice.grant.scope
                        ApprovalChoice.Deny -> deny to "deny"
                    }
                    ChatButton(
                        onClick = {
                            // One answer per card: a second tap before the screen moves on goes nowhere.
                            if (chosen == null) {
                                chosen = choice
                                onSubmit(approvalAnswer(choice), if (choice.approves) approved else denied)
                            }
                        },
                        colors = colors,
                        modifier = place.testTag("chat:approval:$tag"),
                        kind = when {
                            choice.approves && destructive -> ChatButtonKind.Danger
                            choice == ApprovalChoice.Once -> ChatButtonKind.Primary
                            else -> ChatButtonKind.Secondary
                        },
                        enabled = enabled,
                    ) { ChatButtonText(label) }
                }
                // Deny and the plain approval share one row; the ones that outlive this call stand apart below, in OMP's order.
                val (plain, remembered) = prompt.choices.partition { it == ApprovalChoice.Deny || it == ApprovalChoice.Once }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ChatSpace.sm)) {
                    plain.sortedBy { it == ApprovalChoice.Once }.forEach { answer(it, Modifier.weight(1f)) }
                }
                remembered.forEach { answer(it, Modifier.fillMaxWidth()) }
                if (!submitting && blocked != null) Blocked(blocked, colors)
            }
        }
    }
    }
}

/** The host's confirmed word on an approval it took, quiet, in place of the card. */
@Composable
private fun ApprovalSettledLine(settled: DialogSettled.Approval, colors: ChatColors, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 4.dp).testTag("chat:approval:settled")
            .semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val yes = settled.approved
        Icon(if (yes) Icons.Filled.CheckCircle else Icons.Filled.Close, null, tint = if (yes) colors.done else colors.muted, modifier = Modifier.size(18.dp))
        Text(
            listOf(stringResource(if (yes) R.string.approval_approved else R.string.approval_denied), settled.title).filter(String::isNotBlank).joinToString(" · "),
            style = ChatType.meta.copy(color = colors.muted),
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/** The call OMP asks about, monospace as it wrote it; a long one starts folded to its head. */
@Composable
private fun ApprovalDetails(id: String, details: String, colors: ChatColors, destructive: Boolean) {
    val folds = approvalFolds(details)
    var open by rememberSaveable(id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val shown = if (folds && !open) approvalHead(details) else details
        val tag = Modifier.testTag("chat:approval:details")
        if (destructive) {
            CommandBlock(shown, colors, tag, destructive = true)
        } else {
            Text(
                shown,
                style = ChatType.code.copy(color = colors.text),
                modifier = tag.fillMaxWidth().clip(ChatShapes.field).background(colors.codeBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (folds) {
            ChatButton({ open = !open }, colors, Modifier.testTag("chat:approval:fold"), ChatButtonKind.Quiet) {
                ChatButtonText(stringResource(if (open) R.string.approval_show_less else R.string.approval_show_all))
            }
        }
    }
}

/** The host's word for an answer it did not take, as the card says it. */
@Composable
private fun submitErrorText(code: String): String = when (code) {
    FORM_NOT_OPEN -> stringResource(R.string.form_result_not_open)
    FORM_INVALID -> stringResource(R.string.form_result_invalid)
    FORM_KIND_MISMATCH -> stringResource(R.string.form_result_kind_mismatch)
    FORM_UNCONFIRMED -> stringResource(R.string.form_result_unconfirmed)
    else -> stringResource(R.string.form_result_failed, code)
}

@Composable
private fun Progress(text: Int, colors: ChatColors) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CrookSpinner(Modifier.size(18.dp), color = colors.accent)
        Text(stringResource(text), style = ChatType.meta.copy(color = colors.muted))
    }
}

/** Why the card takes no answer right now, where its progress would be. */
@Composable
private fun Blocked(reason: String, colors: ChatColors) {
    Text(reason, style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.testTag("chat:form:blocked"))
}

@Composable
private fun FormEditor(
    id: String,
    form: ChatForm,
    colors: ChatColors,
    submitting: Boolean,
    blocked: String?,
    submitError: String?,
    onSubmit: (JSONObject, String) -> Unit,
    submittable: Boolean,
    onCancel: (() -> Unit)?,
    deadline: Long? = null,
) {
    val saver = remember(form) { answersSaver(secretFields(form)) }
    var answers by rememberSaveable(id, stateSaver = saver) { mutableStateOf(initialAnswers(form)) }
    var tried by rememberSaveable(id) { mutableStateOf(false) }
    var touched by rememberSaveable(id) { mutableStateOf(listOf<String>()) }
    var declining by rememberSaveable(id) { mutableStateOf(false) }
    var step by rememberSaveable(id) { mutableIntStateOf(0) }
    // An intro (a section with no question) sits above the next question, never a step of its own.
    val form = remember(form) { form.copy(sections = stepSections(form.sections)) }
    val steps = form.sections.size.coerceAtLeast(1)
    val at = step.coerceIn(0, steps - 1)
    // An unconfirmed send may have reached the agent: the form stops there, nothing is resent.
    val closed = submitError == FORM_NOT_OPEN || submitError == FORM_UNCONFIRMED
    // Closed to input from the tap that sends, not from the frame `submitting` arrives in.
    val latch = rememberSendLatch(id, submitting)
    val editable = submittable && !submitting && !latch.held && blocked == null && !closed
    val active = activeNames(form, answers)
    val errors = formErrors(form, answers).filterKeys { tried || it in touched }
    // A form that asks one thing with one pick: the pick is the answer, sent at once, as OMP's own dialog does on Enter.
    val instant = remember(form) { instantChoice(form) }
    val pickedOther = instant != null && answers.choice(instant).otherOn
    if (steps > 1) {
        val labels = form.sections.mapIndexed { i, section -> formText(section.title).ifBlank { (i + 1).toString() } }
        ChatStepTabs(labels, at, colors) { step = it }
    }
    FormContent(form, answers, colors, editable, errors, active, onlyStep = at.takeIf { steps > 1 }) { change ->
        if (!editable || latch.held) return@FormContent
        answers = change.answers
        if (change.name !in touched) touched = touched + change.name
        val picked = instant?.takeIf { it.name == change.name }?.let(change.answers::choice)
        if (picked != null && !picked.otherOn && picked.selected.isNotEmpty() && formErrors(form, change.answers).isEmpty()) {
            tried = true
            latch.fire()
            onSubmit(JSONObject().put("data", formData(form, change.answers)), answerSummary(form, change.answers))
        }
    }
    deadline?.let { at ->
        val time = remember(at) { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at)) }
        Text(stringResource(R.string.form_deadline, time), style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.testTag("chat:form:deadline"))
    }
    if (submitError != null) {
        Notice(submitErrorText(submitError), colors, warn = closed, modifier = Modifier.testTag("chat:form:result"))
    }
    if (tried && errors.isNotEmpty() && editable) {
        Text(
            stringResource(R.string.form_fix_fields_named, form.fields.filter { it.name in errors }.joinToString(", ") { field ->
                formText(field.label).ifBlank {
                    form.sections.firstOrNull { section -> section.blocks.any { it is FormBlock.Field && it.field.name == field.name } }
                        ?.let { formText(it.title) }?.takeIf(String::isNotBlank) ?: field.name
                }
            }),
            style = ChatType.meta.copy(color = colors.err),
            modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        )
    }
    if ((submittable || onCancel != null) && !closed) {
        ChatActions {
            // Decline first, the primary action last; neither takes focus first.
            if (onCancel != null) DeclineButton(colors, enabled = !submitting && !latch.held && blocked == null, {
                if (!latch.held) {
                    latch.fire()
                    declining = true
                    onCancel()
                }
            })
            if (at > 0) ChatButton({ step = at - 1 }, colors, Modifier.testTag("chat:form:back")) { ChatButtonText(stringResource(R.string.ask_back)) }
            if (at < steps - 1) {
                ChatButton({ step = at + 1 }, colors, Modifier.testTag("chat:form:next"), ChatButtonKind.Primary) { ChatButtonText(stringResource(R.string.ask_next)) }
            } else if (submittable && (instant == null || pickedOther || submitError != null)) {
                ChatButton(
                    onClick = {
                        tried = true
                        declining = false
                        if (!latch.held && formErrors(form, answers).isEmpty()) {
                            latch.fire()
                            onSubmit(JSONObject().put("data", formData(form, answers)), answerSummary(form, answers))
                        }
                    },
                    colors = colors, modifier = Modifier.testTag("chat:form:submit"), kind = ChatButtonKind.Primary, enabled = editable,
                ) { ChatButtonText(stringResource(if (submitError != null) R.string.form_submit_again else R.string.form_submit)) }
            }
            if (submitting && onCancel == null) {
                CrookSpinner(Modifier.size(18.dp), color = colors.accent)
                Text(stringResource(R.string.form_sending), style = ChatType.meta.copy(color = colors.muted))
            }
        }
        if (submitting && onCancel != null) Progress(if (declining) R.string.form_declining else R.string.form_answering, colors)
        if (!submitting && blocked != null) Blocked(blocked, colors)
    }
}

/**
 * The form's steps: each section that asks something, with any section before it that only says
 * something (an intro paragraph, a heading) on top of it; one after the last question joins that one.
 * A section's title moved this way stays above its words, as a heading.
 */
internal fun stepSections(sections: List<io.github.erikfrish.herdline.core.FormSection>): List<io.github.erikfrish.herdline.core.FormSection> {
    fun asks(section: io.github.erikfrish.herdline.core.FormSection) = section.blocks.any { it is FormBlock.Field }
    val lastAsking = sections.indexOfLast(::asks)
    if (lastAsking < 0) return sections
    val out = mutableListOf<io.github.erikfrish.herdline.core.FormSection>()
    var lead = emptyList<FormBlock>()
    sections.forEachIndexed { index, section ->
        when {
            asks(section) -> {
                out += section.copy(blocks = lead + section.blocks)
                lead = emptyList()
            }
            else -> {
                val words = (if (formText(section.title).isBlank()) emptyList() else listOf(FormBlock.Text(section.title, heading = true))) + section.blocks
                if (index < lastAsking) lead = lead + words else out[out.lastIndex] = out.last().copy(blocks = out.last().blocks + words)
            }
        }
    }
    return out
}

/** The one choice field whose pick answers [form] at once: a single choice (radios or a select), the form's only field. */
internal fun instantChoice(form: ChatForm): FormField.Choice? =
    (form.fields.singleOrNull() as? FormField.Choice)?.takeIf { !it.multi && it.conditions.isEmpty() && form.sections.size <= 1 }

/**
 * Whether a single select may be left without a pick: optional, and opened with none. OMP's own single select
 * always opens on one (the first enabled option when none is marked) and always submits it, so it never is.
 */
internal fun clearableSelect(field: FormField.Choice): Boolean = !field.required && field.options.none { it.checked && !it.disabled }

/** One edit: the whole new draft, and the field it came from. */
private class FormChange(val name: String, val answers: FormAnswers)

/** Every section's blocks in order, then any field no block placed, so none is lost. */
@Composable
private fun FormContent(
    form: ChatForm,
    answers: FormAnswers,
    colors: ChatColors,
    editable: Boolean,
    errors: Map<String, String>,
    active: Set<String>,
    onlyStep: Int? = null,
    onChange: (FormChange) -> Unit,
) {
    val placed = remember(form) { form.sections.flatMap { s -> s.blocks.filterIsInstance<FormBlock.Field>().map { it.field.name } }.toSet() }
    val field = @Composable { f: FormField, groupTitle: String? ->
        if (f.name in active) FieldView(f, answers, colors, editable, errors[f.name], groupTitle) { onChange(FormChange(f.name, it)) }
    }
    form.sections.forEachIndexed { index, section ->
        if (onlyStep != null && index != onlyStep) return@forEachIndexed
        val groupTitle = formText(section.title).takeIf(String::isNotBlank)
        if (groupTitle != null) {
            Text(
                spanned(section.title, colors),
                style = ChatType.heading2.copy(color = colors.text),
                modifier = Modifier.padding(top = ChatSpace.block).semantics { heading() },
            )
        }
        section.blocks.forEach { block ->
            if (block is FormBlock.Field) field(block.field, groupTitle) else FormBlockView(block, colors)
        }
    }
    if (onlyStep == null || onlyStep == form.sections.lastIndex) form.fields.filterNot { it.name in placed }.forEach { field(it, null) }
}

/** One context block of a form or a deck card, as the form draws it; a field draws nothing here. */
@Composable
internal fun FormBlockView(block: FormBlock, colors: ChatColors) {
    when (block) {
        is FormBlock.Text -> Text(
            spanned(block.spans, colors),
            style = (if (block.heading) ChatType.heading2 else ChatType.prose(false)).copy(color = colors.text),
            modifier = if (block.heading) Modifier.semantics { heading() } else Modifier,
        )
        is FormBlock.ListItems -> FormList(block, colors)
        is FormBlock.Pre -> CodeBlock(block.text, colors)
        is FormBlock.Mermaid -> FormMermaid(block.source, colors)
        is FormBlock.Table -> FormTable(block, colors)
        is FormBlock.Field -> Unit
        is FormBlock.Picture -> FormPicture(block, colors)
        is FormBlock.Link -> FormLink(block, colors)
        is FormBlock.Svg -> FormSvg(block, colors)
    }
}

/** A page the question points to, opened in the browser on a tap; only http(s), else its address as text. */
@Composable
private fun FormLink(block: FormBlock.Link, colors: ChatColors) {
    val uri = LocalUriHandler.current
    val web = block.url.startsWith("https://", ignoreCase = true) || block.url.startsWith("http://", ignoreCase = true)
    val label = formText(block.label).ifBlank { block.url }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("chat:form:link")) {
        Text(
            label,
            style = ChatType.action.copy(color = if (web) colors.accentText else colors.text),
            modifier = if (web) Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { uri.openUri(block.url) }.padding(vertical = 14.dp) else Modifier,
        )
        Text(block.url, style = ChatType.meta.copy(color = colors.muted))
    }
}

/** OMP's span styles: `code`, `strong`, `em`, alone or together. */
private fun spanned(spans: List<FormSpan>, colors: ChatColors): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        val styles = span.style?.split(' ', ',')?.filter(String::isNotBlank).orEmpty()
        var style = SpanStyle()
        if ("code" in styles) style = style.merge(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = ChatType.inlineCode, background = colors.codeChip))
        if ("strong" in styles) style = style.merge(SpanStyle(fontWeight = FontWeight.SemiBold))
        if ("em" in styles) style = style.merge(SpanStyle(fontStyle = FontStyle.Italic))
        withStyle(style) { append(span.text) }
    }
}

@Composable
private fun FormList(block: FormBlock.ListItems, colors: ChatColors) {
    val body = ChatType.prose(false).copy(color = colors.text)
    val markerLine = with(LocalDensity.current) { body.lineHeight.toDp() }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        block.items.forEachIndexed { index, item ->
            Row {
                Box(Modifier.width(if (block.ordered) 28.dp else 16.dp).heightIn(min = markerLine), contentAlignment = Alignment.CenterStart) {
                    if (block.ordered) {
                        Text("${index + 1}.", style = body.copy(color = colors.muted))
                    } else {
                        Box(Modifier.size(4.8.dp).clip(CircleShape).background(colors.muted))
                    }
                }
                Text(spanned(item, colors), style = body)
            }
        }
    }
}

/**
 * A table on a soft rounded block: tonal header rows, light row dividers. Wider than the card, it scrolls
 * sideways; cells keep one line each so columns stay aligned, and nothing is cut.
 */
@Composable
private fun FormTable(block: FormBlock.Table, colors: ChatColors) {
    val columns = block.rows.maxOfOrNull { it.size } ?: 0
    if (columns == 0) return
    val count = block.rows.size
    Box(Modifier.clip(ChatShapes.field).background(colors.bg.copy(alpha = 0.4f)).testTag("chat:form:table")) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (column in 0 until columns) {
                Column(Modifier.width(IntrinsicSize.Max)) {
                    for (row in 0 until count) {
                        val cell = block.rows[row].getOrNull(column).orEmpty()
                        val header = row < block.headerRows
                        val rule = colors.border.copy(alpha = 0.5f)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 30.dp)
                                .background(if (header) colors.hover else Color.Transparent)
                                .drawBehind {
                                    if (row < count - 1) drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                spanned(cell.map { it.copy(text = it.text.replace('\n', ' ')) }, colors),
                                style = ChatType.table.copy(color = colors.text, fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal),
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A form image as Herdline can show it: decoded from an inline `data:` URI only, never fetched. */
internal sealed interface FormMedia {
    data object Loading : FormMedia
    data class Shown(val bitmap: Bitmap) : FormMedia
    /** Not a `data:` URI: showing it would mean a network or file read. */
    data object External : FormMedia
    data object Vector : FormMedia
    data object TooLarge : FormMedia
    data object Unsupported : FormMedia
}

/** The longest edge and the most pixels of a decoded form image. */
private const val FORM_IMAGE_EDGE = 1024
private const val FORM_IMAGE_PIXELS = 1024L * 1024

/** [src] decoded within the form image bounds. Call it off the main thread. */
internal fun formMedia(src: String): FormMedia {
    if (!src.startsWith("data:", ignoreCase = true)) return FormMedia.External
    val comma = src.indexOf(',')
    if (comma < 0) return FormMedia.Unsupported
    val meta = src.substring(5, comma).lowercase().split(';').map(String::trim)
    if (meta.first() == "image/svg+xml") return FormMedia.Vector
    if (!meta.first().startsWith("image/") || "base64" !in meta) return FormMedia.Unsupported
    val payload = src.substring(comma + 1).filterNot(Char::isWhitespace)
    return when (val load = decodeImage(payload, FORM_IMAGE_EDGE, FORM_IMAGE_PIXELS)) {
        is ImageLoad.Shown -> FormMedia.Shown(load.bitmap)
        is ImageLoad.Failed -> if (load.refusal == MediaRefusal.TooLarge) FormMedia.TooLarge else FormMedia.Unsupported
        ImageLoad.Loading -> FormMedia.Unsupported
    }
}

@Composable
private fun FormPicture(block: FormBlock.Picture, colors: ChatColors) {
    val media by produceState<FormMedia>(FormMedia.Loading, block.src) {
        value = withContext(Dispatchers.Default) { formMedia(block.src) }
    }
    val alt = block.alt.takeIf(String::isNotBlank)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("chat:form:image")) {
        when (val now = media) {
            FormMedia.Loading -> Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                CrookSpinner(Modifier.size(18.dp), color = colors.accent)
            }
            is FormMedia.Shown -> Image(
                now.bitmap.asImageBitmap(),
                alt ?: stringResource(R.string.chat_image),
                Modifier
                    .fillMaxWidth()
                    .aspectRatio((now.bitmap.width.toFloat() / now.bitmap.height).coerceAtLeast(0.5f))
                    .clip(MaterialTheme.shapes.small),
                contentScale = ContentScale.Fit,
            )
            FormMedia.Vector -> svgDataMarkup(block.src)?.let { SvgPicture(it, alt ?: stringResource(R.string.chat_image)) }
                ?: Notice(stringResource(R.string.form_svg_unsupported), colors, warn = true, modifier = Modifier.testTag("chat:form:media-error"))
            else -> Notice(
                stringResource(
                    when (now) {
                        FormMedia.External -> R.string.form_image_external
                        FormMedia.Vector -> R.string.form_svg_unsupported
                        FormMedia.TooLarge -> R.string.form_image_too_large
                        else -> R.string.form_image_unsupported
                    },
                ),
                colors,
                warn = true,
                modifier = Modifier.testTag("chat:form:media-error"),
            )
        }
        if (alt != null) Text(stringResource(R.string.form_media_alt, alt), style = ChatType.meta.copy(color = colors.muted))
    }
}

/** An inline SVG, drawn with scripts and loads off ([SvgPicture]); its description and source stay readable. */
@Composable
private fun FormSvg(block: FormBlock.Svg, colors: ChatColors) {
    var source by rememberSaveable(block.markup) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("chat:form:svg")) {
        SvgPicture(block.markup, block.alt.ifBlank { stringResource(R.string.chat_image) })
        block.alt.takeIf(String::isNotBlank)?.let {
            Text(stringResource(R.string.form_media_alt, it), style = ChatType.meta.copy(color = colors.muted))
        }
        Text(
            stringResource(if (source) R.string.form_svg_hide_source else R.string.form_svg_show_source),
            style = ChatType.action.copy(color = colors.accentText),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { source = !source }
                .padding(vertical = 14.dp),
        )
        if (source) CodeBlock(block.markup, colors, "svg")
    }
}

@Composable
private fun Notice(text: String, colors: ChatColors, warn: Boolean, modifier: Modifier = Modifier) {
    Text(
        text,
        style = ChatType.aside.copy(color = colors.text),
        modifier = modifier
            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (warn) colors.warnBg else colors.errBg)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
private fun FieldLabel(field: FormField, colors: ChatColors, groupTitle: String?) {
    val ownLabel = formText(field.label)
    // A choice group without its own label is asked by the text above it (OMP's question rule), never by its name.
    val grouped = field is FormField.Choice && ownLabel.isBlank()
    if (grouped && !field.required) return
    val label = ownLabel.ifBlank { groupTitle ?: field.name }
    val required = "*"
    val spoken = if (field.required) stringResource(R.string.form_label_required_spoken, label) else label
    Row(
        Modifier.semantics(mergeDescendants = true) { contentDescription = spoken; heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!grouped) {
            Text(
                if (ownLabel.isBlank()) AnnotatedString(label) else spanned(field.label, colors),
                style = ChatType.body.copy(color = colors.text, fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (field.required) {
            if (!grouped) Spacer(Modifier.width(8.dp))
            Text(required, style = ChatType.meta.copy(color = colors.muted))
        }
    }
}

@Composable
private fun FieldView(
    field: FormField,
    answers: FormAnswers,
    colors: ChatColors,
    editable: Boolean,
    error: String?,
    groupTitle: String?,
    onChange: (FormAnswers) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = ChatSpace.block).testTag("chat:form:field:${field.name}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FieldLabel(field, colors, groupTitle)
        if (field.help.isNotEmpty()) Text(spanned(field.help, colors), style = ChatType.meta.copy(color = colors.muted))
        when (field) {
            is FormField.Choice -> {
                val draft = answers.choice(field)
                val set = { next: ChoiceDraft -> onChange(answers.with(field, next)) }
                when {
                    field.multi -> Checks(field, draft, colors, editable, set)
                    field.select -> Select(field, draft, colors, editable, set)
                    else -> Radios(field, draft, colors, editable, set)
                }
                ChatReveal(field.other && draft.otherOn) {
                    OtherField(field, draft, colors, editable) { text -> set(draft.copy(otherOn = true, otherText = text)) }
                }
                if (error != null) Text(error, style = ChatType.meta.copy(color = colors.err))
            }
            is FormField.Text -> TextInput(field, answers.text(field), colors, editable, error) { onChange(answers.with(field, it)) }
        }
    }
}

private fun optionLabel(option: FormOption): List<FormSpan> =
    option.label.takeIf { formText(it).isNotBlank() } ?: listOf(FormSpan(option.value, null))

@Composable
private fun Radios(field: FormField.Choice, draft: ChoiceDraft, colors: ChatColors, editable: Boolean, set: (ChoiceDraft) -> Unit) {
    val tone = ChoiceColors(colors.accentText, colors.text, colors.muted, colors.dim)
    Column(Modifier.selectableGroup()) {
        field.options.forEach { option ->
            val chosen = !draft.otherOn && option.value in draft.selected
            AgentChoiceRow(
                spanned(optionLabel(option), colors), null, chosen, multi = false, enabled = editable && !option.disabled, recommended = false,
                colors = tone, dimmed = option.disabled,
            ) { set(ChoiceDraft(listOf(option.value), otherOn = false, otherText = draft.otherText)) }
        }
        if (field.other) {
            AgentChoiceRow(
                AnnotatedString(stringResource(R.string.form_other)), null, draft.otherOn, multi = false, enabled = editable, recommended = false, colors = tone,
            ) { set(draft.copy(selected = emptyList(), otherOn = true)) }
        }
    }
}

@Composable
private fun Checks(field: FormField.Choice, draft: ChoiceDraft, colors: ChatColors, editable: Boolean, set: (ChoiceDraft) -> Unit) {
    val tone = ChoiceColors(colors.accentText, colors.text, colors.muted, colors.dim)
    Column {
        field.options.forEach { option ->
            val chosen = option.value in draft.selected
            AgentChoiceRow(
                spanned(optionLabel(option), colors), null, chosen, multi = true, enabled = editable && !option.disabled, recommended = false,
                colors = tone, dimmed = option.disabled,
            ) {
                // Kept in the options' order, as OMP's form data would list them.
                val next = field.options.map { it.value }.filter { if (it == option.value) !chosen else it in draft.selected }
                set(draft.copy(selected = next))
            }
        }
        if (field.other) {
            AgentChoiceRow(
                AnnotatedString(stringResource(R.string.form_other)), null, draft.otherOn, multi = true, enabled = editable, recommended = false, colors = tone,
            ) { set(draft.copy(otherOn = !draft.otherOn)) }
        }
    }
}

/** A long single-choice list as a dropdown; "No answer" clears an optional one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Select(field: FormField.Choice, draft: ChoiceDraft, colors: ChatColors, editable: Boolean, set: (ChoiceDraft) -> Unit) {
    var expanded by rememberSaveable(field.name) { mutableStateOf(false) }
    val other = stringResource(R.string.form_other)
    val shown = when {
        draft.otherOn -> other
        else -> field.options.firstOrNull { it.value in draft.selected }?.let { formText(optionLabel(it)) }.orEmpty()
    }
    ExposedDropdownMenuBox(expanded = expanded && editable, onExpandedChange = { if (editable) expanded = it }) {
        OutlinedTextField(
            shown, {},
            readOnly = true,
            placeholder = { Text(stringResource(R.string.form_choose)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            textStyle = ChatType.body,
            shape = ChatShapes.field,
            colors = fieldColors(colors),
            // Named by its question: the label above is a separate heading, and an empty field has no text of its own.
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, editable)
                .semantics { contentDescription = fieldName(field) }
                .testTag("chat:form:input:${field.name}"),
        )
        ExposedDropdownMenu(expanded = expanded && editable, onDismissRequest = { expanded = false }, shape = MenuShape, containerColor = menuColor()) {
            if (clearableSelect(field)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.form_no_answer), color = colors.muted) },
                    onClick = { set(draft.copy(selected = emptyList(), otherOn = false)); expanded = false },
                )
            }
            field.options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(spanned(optionLabel(option), colors)) },
                    enabled = !option.disabled,
                    onClick = { set(draft.copy(selected = listOf(option.value), otherOn = false)); expanded = false },
                    trailingIcon = if (!draft.otherOn && option.value in draft.selected) {
                        { Icon(Icons.Filled.CheckCircle, null, tint = colors.accentText, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
            }
            if (field.other) {
                DropdownMenuItem(
                    text = { Text(other) },
                    onClick = { set(draft.copy(selected = emptyList(), otherOn = true)); expanded = false },
                    trailingIcon = if (draft.otherOn) {
                        { Icon(Icons.Filled.CheckCircle, null, tint = colors.accentText, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
            }
        }
    }
}

/** [spoken] after what is typed, with one space between. */
private fun appended(typed: String, spoken: String): String = if (typed.isBlank()) spoken else "${typed.trimEnd()} $spoken"

@Composable
private fun OtherField(field: FormField.Choice, draft: ChoiceDraft, colors: ChatColors, editable: Boolean, onText: (String) -> Unit) {
    val id = "form:${field.name}:other"
    val label = fieldName(field) + " · " + stringResource(R.string.form_other)
    if (editable) rememberHexFieldTarget(id, label) { onText(appended(draft.otherText, it)) }
    OutlinedTextField(
        draft.otherText, onText,
        readOnly = !editable,
        label = { Text(stringResource(R.string.form_other_answer)) },
        trailingIcon = if (editable) {
            { HexFieldMicButton(id, label, enabled = true, tint = colors.accentText) }
        } else {
            null
        },
        textStyle = ChatType.body,
        shape = ChatShapes.field,
        colors = fieldColors(colors),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("chat:form:other"),
    )
}

@Composable
private fun TextInput(field: FormField.Text, text: String, colors: ChatColors, editable: Boolean, error: String?, onText: (String) -> Unit) {
    val numeric = field.type == "number" || field.type == "range" || field.type == "integer"
    val hint = when {
        !numeric -> null
        field.min != null && field.max != null -> stringResource(R.string.form_between, plainNumber(field.min), plainNumber(field.max))
        field.min != null -> stringResource(R.string.form_at_least, plainNumber(field.min))
        field.max != null -> stringResource(R.string.form_at_most, plainNumber(field.max))
        else -> null
    }
    val counter = field.maxLength?.let { stringResource(R.string.form_count, text.length, it) }
    val supporting = listOfNotNull(error, hint, counter).joinToString(" · ").takeIf(String::isNotEmpty)
    val picker = pickerType(field) != null
    // Spoken text suits free prose, not a secret, a number, an address or a picked date.
    val dictatable = editable && !picker && !numeric && field.type !in NOT_DICTATED
    val id = "form:${field.name}"
    if (dictatable) rememberHexFieldTarget(id, fieldName(field)) { onText(appended(text, it)) }
    OutlinedTextField(
        text, onText,
        readOnly = !editable,
        isError = error != null,
        placeholder = if (field.placeholder.isNotBlank()) {
            { Text(field.placeholder) }
        } else if (picker) {
            { Text(if (field.type == "time") "HH:MM" else if (field.type == "date") "YYYY-MM-DD" else "YYYY-MM-DDTHH:MM") }
        } else {
            null
        },
        trailingIcon = if (picker) {
            { PickerAction(field, text, editable, onText) }
        } else if (dictatable) {
            { HexFieldMicButton(id, fieldName(field), enabled = true, tint = colors.accentText) }
        } else {
            null
        },
        supportingText = if (supporting != null) {
            { Text(supporting) }
        } else {
            null
        },
        textStyle = if (field.multiline) ChatType.prose(false) else ChatType.body,
        shape = ChatShapes.field,
        colors = fieldColors(colors),
        singleLine = !field.multiline,
        minLines = if (field.multiline) field.rows.coerceAtLeast(2) else 1,
        keyboardOptions = KeyboardOptions(
            keyboardType = when {
                field.type == "integer" -> KeyboardType.Number
                numeric -> KeyboardType.Decimal
                field.type == "email" -> KeyboardType.Email
                field.type == "url" -> KeyboardType.Uri
                field.type == "tel" -> KeyboardType.Phone
                field.type == "password" -> KeyboardType.Password
                else -> KeyboardType.Text
            },
            // A key never submits: single lines move on, a multiline field takes new lines.
            imeAction = if (field.multiline) ImeAction.Default else ImeAction.Next,
        ),
        visualTransformation = if (field.type == "password") PasswordVisualTransformation() else VisualTransformation.None,
        // Named by its question: the label above is a separate heading, and an empty field has no text of its own.
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = fieldName(field) }
            .testTag("chat:form:input:${field.name}"),
    )
}

private val NOT_DICTATED = setOf("password", "email", "url", "tel")

/** What a field is called to accessibility: its own label, else its name. */
private fun fieldName(field: FormField): String = formText(field.label).ifBlank { field.name }

@Composable
private fun fieldColors(colors: ChatColors): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = colors.text,
    unfocusedTextColor = colors.text,
    focusedContainerColor = colors.bg.copy(alpha = 0.85f),
    unfocusedContainerColor = colors.bg.copy(alpha = 0.55f),
    focusedBorderColor = colors.accentText,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    cursorColor = colors.accentText,
    focusedPlaceholderColor = colors.muted,
    unfocusedPlaceholderColor = colors.muted,
    focusedLabelColor = colors.accentText,
    unfocusedLabelColor = colors.muted,
    focusedSupportingTextColor = colors.muted,
    unfocusedSupportingTextColor = colors.muted,
    errorBorderColor = colors.err,
    errorSupportingTextColor = colors.err,
    errorLabelColor = colors.err,
    errorCursorColor = colors.err,
)

/** An ask's [description] split into what it says and the one command it quotes after a colon ("The agent wants to run: rm -rf build/"). */
internal data class CommandAsk(val lead: String, val command: String)

private val COMMAND_ASK = Regex("""^(.*?\b(?:run|runs|execute|executes)\b[^:\n]*):\s*(\S.*)$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

internal fun commandAsk(description: String?): CommandAsk? =
    description?.let { COMMAND_ASK.matchEntire(it.trim()) }?.let { CommandAsk(it.groupValues[1].trim(), it.groupValues[2].trim()) }

private val DESTRUCTIVE = Regex(
    """\brm\s+-\w*[rRf]|\bgit\s+push\b.*(--force|\s-f\b)|\bgit\s+(reset\s+--hard|clean\s+-\w*f)|\bDROP\s+(TABLE|DATABASE|SCHEMA)\b|\bmkfs\b|\bdd\s+if=|\bsudo\b|>\s*/dev/""",
    RegexOption.IGNORE_CASE,
)

/** Whether [command] deletes or overwrites for good, so no answer to it is "recommended". */
internal fun destructiveCommand(command: String): Boolean = DESTRUCTIVE.containsMatchIn(command)

/** A command as code: monospace on a tinted block, never wrapped into the prose. A [destructive] one has an error-tinted accent on its start edge. */
@Composable
internal fun CommandBlock(command: String, colors: ChatColors, modifier: Modifier = Modifier, destructive: Boolean = false) {
    val accent = colors.err
    Box(
        modifier.fillMaxWidth().clip(ChatShapes.field).background(colors.codeBg)
            .let { if (destructive) it.background(accent.copy(alpha = 0.08f)).drawBehind { drawRect(accent, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) } else it }
            .horizontalScroll(rememberScrollState())
            .padding(start = if (destructive) 15.dp else 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp).testTag("chat:command"),
    ) {
        Text(command, style = ChatType.code.copy(color = colors.text), softWrap = false)
    }
}
