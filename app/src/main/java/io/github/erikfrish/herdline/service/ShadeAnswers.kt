package io.github.erikfrish.herdline.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.ChatForm
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.DIALOG_ANSWERED_ELSEWHERE
import io.github.erikfrish.herdline.core.FormField
import io.github.erikfrish.herdline.core.TranscriptRead
import io.github.erikfrish.herdline.core.choiceValue
import io.github.erikfrish.herdline.core.formText
import io.github.erikfrish.herdline.core.transcriptRequest
import io.github.erikfrish.herdline.core.visibleDialogs
import io.github.erikfrish.herdline.data.LockDetail
import io.github.erikfrish.herdline.ui.chat.ApprovalChoice
import io.github.erikfrish.herdline.ui.chat.approvalAnswer
import io.github.erikfrish.herdline.ui.chat.approvalPrompt
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The question an agent notification can answer from the shade (K1): a tool approval (Deny,
 * Approve once), a single-choice question of at most [MAX_SHADE_OPTIONS] short options (one action
 * each), or anything else, which offers Answer: the app opened at the question.
 */
internal sealed interface ShadeQuestion {
    val dialogId: String

    /** [tool] names what is approved (`bash`); [prompt] is the card's full text, the command in it. */
    data class Approval(override val dialogId: String, val tool: String, val prompt: String) : ShadeQuestion

    data class Choice(override val dialogId: String, val form: ChatForm, val field: FormField.Choice, val options: List<Pair<String, String>>) : ShadeQuestion

    data class Open(override val dialogId: String) : ShadeQuestion
}

/** One button under the notification; [id] travels in the action's intent. */
internal data class ShadeAction(val id: String, val label: String, val unlock: Boolean)

internal const val MAX_SHADE_OPTIONS = 3

/** Longer option labels do not fit an action button: the question opens the app instead. */
internal const val MAX_SHADE_LABEL = 24

internal const val ACTION_DENY = "deny"
internal const val ACTION_APPROVE = "approve"
private const val OPTION = "option:"

/** The question the open [dialogs] ask first, as the shade can answer it; null when none is open. */
internal fun shadeQuestion(dialogs: List<ChatDialog>): ShadeQuestion? {
    val dialog = visibleDialogs(dialogs).firstOrNull() ?: return null
    if (!dialog.submittable || dialog.unsupported != null) return ShadeQuestion.Open(dialog.id)
    approvalPrompt(dialog)?.let { prompt ->
        if (!prompt.answerable) return ShadeQuestion.Open(dialog.id)
        val tool = prompt.title.substringAfterLast(':').trim().ifEmpty { prompt.title }
        return ShadeQuestion.Approval(dialog.id, tool, listOf(prompt.title, prompt.details).filter(String::isNotBlank).joinToString("\n"))
    }
    val form = dialog.form ?: return ShadeQuestion.Open(dialog.id)
    val field = form.activeFields(form.defaults()).singleOrNull() as? FormField.Choice ?: return ShadeQuestion.Open(dialog.id)
    if (field.multi || field.select && field.other) return ShadeQuestion.Open(dialog.id)
    val options = field.options.filterNot { it.disabled }.map { it.value to formText(it.label).trim().ifEmpty { it.value } }
    if (options.isEmpty() || options.size > MAX_SHADE_OPTIONS || options.any { it.second.length > MAX_SHADE_LABEL }) return ShadeQuestion.Open(dialog.id)
    return ShadeQuestion.Choice(dialog.id, form, field, options)
}

/**
 * The buttons for [question]. Approve and every option need the device unlocked; Deny does not.
 * Option labels are the agent's words, so while locked under a privacy setting below Full the
 * question offers only Answer ([showsWords] false), never them on the lock screen.
 */
internal fun shadeActions(question: ShadeQuestion, deny: String, approve: String, showsWords: Boolean): List<ShadeAction> = when (question) {
    is ShadeQuestion.Approval -> listOf(ShadeAction(ACTION_DENY, deny, unlock = false), ShadeAction(ACTION_APPROVE, approve, unlock = true))
    is ShadeQuestion.Choice -> if (showsWords) question.options.mapIndexed { at, (_, label) -> ShadeAction(OPTION + at, label, unlock = true) } else emptyList()
    is ShadeQuestion.Open -> emptyList()
}

/** The submit body the app's own card sends for [action] on [question]; null for an action it does not offer. */
internal fun shadeAnswer(question: ShadeQuestion, action: String): JSONObject? = when (question) {
    is ShadeQuestion.Approval -> when (action) {
        ACTION_APPROVE -> approvalAnswer(ApprovalChoice.Once)
        ACTION_DENY -> approvalAnswer(ApprovalChoice.Deny)
        else -> null
    }
    is ShadeQuestion.Choice -> action.removePrefix(OPTION).takeIf { action.startsWith(OPTION) }?.toIntOrNull()
        ?.let(question.options::getOrNull)
        ?.let { (value, _) ->
            val data = question.form.defaults().put(question.field.name, choiceValue(question.field, listOf(value)))
            JSONObject().put("data", question.form.active(data))
        }
    is ShadeQuestion.Open -> null
}

/** What became of an answer sent from the shade. */
internal sealed interface ShadeResult {
    /** Taken: the notification shows [words] with a check and goes after [SHADE_DONE_MS]. */
    data class Done(val words: String) : ShadeResult

    /** Not taken, or not known to be: the notification says so, keeps Open, and stays. */
    data object Refused : ShadeResult
}

internal const val SHADE_DONE_MS = 2_000L

/** The words a shade answer settles with, as [texts] word them. */
internal interface ShadeTexts {
    fun approved(tool: String?): String
    fun denied(tool: String?): String
    fun answered(label: String?): String
    fun answeredElsewhere(): String
}

/**
 * [code] is the host's result for [action] on [question], null when the submit failed. Only
 * `submitted` is the user's answer taken; a question answered or closed elsewhere is settled too.
 * [lock] below Full keeps the tool and option out of the words, which show on the lock screen.
 */
internal fun shadeResult(question: ShadeQuestion, action: String, code: String?, lock: LockDetail, texts: ShadeTexts): ShadeResult {
    val named = lock == LockDetail.Full
    return when (code) {
        "submitted" -> ShadeResult.Done(when (question) {
            is ShadeQuestion.Approval -> if (action == ACTION_APPROVE) texts.approved(question.tool.takeIf { named }) else texts.denied(question.tool.takeIf { named })
            is ShadeQuestion.Choice -> texts.answered(action.removePrefix(OPTION).toIntOrNull()?.let(question.options::getOrNull)?.second?.takeIf { named })
            is ShadeQuestion.Open -> texts.answered(null)
        })
        DIALOG_ANSWERED_ELSEWHERE, "not_open" -> ShadeResult.Done(texts.answeredElsewhere())
        else -> ShadeResult.Refused
    }
}

/** A shade question and where its answer goes. */
internal data class ShadeAsk(val target: Connection.ComposerTarget, val question: ShadeQuestion)

/** Agents whose host ingress lists and takes dialogs (Chat's endpoint agents). */
private val SHADE_AGENTS = setOf("omp", "pi")

/** The question [pane] of [connection] asks now, read as Chat reads it; null when none or not readable. */
internal suspend fun readShadeAsk(connection: Connection, boot: String, pane: String): ShadeAsk? {
    val identity = connection.transcript(transcriptRequest(pane, null, TranscriptRead.Tail)).getOrNull()?.identity ?: return null
    if (identity.agent !in SHADE_AGENTS || identity.readOnlyProbe) return null
    val target = Connection.ComposerTarget(connection.node.id, connection.node.session, boot, pane, identity.agent, identity)
    val listed = connection.ingressDialogs(target).getOrNull() ?: return null
    val dialogs = (0 until listed.dialogs.length()).mapNotNull { at -> listed.dialogs.optJSONObject(at)?.let { runCatching { ChatDialog.parse(it) }.getOrNull() } }
    return shadeQuestion(dialogs)?.let { ShadeAsk(target, it) }
}

/** [ShadeTexts] from the app's resources. */
internal class ResourceShadeTexts(private val context: Context) : ShadeTexts {
    override fun approved(tool: String?) = tool?.let { context.getString(io.github.erikfrish.herdline.R.string.shade_approved_tool, it) } ?: context.getString(io.github.erikfrish.herdline.R.string.shade_approved)
    override fun denied(tool: String?) = tool?.let { context.getString(io.github.erikfrish.herdline.R.string.shade_denied_tool, it) } ?: context.getString(io.github.erikfrish.herdline.R.string.shade_denied)
    override fun answered(label: String?) = label?.let { context.getString(io.github.erikfrish.herdline.R.string.shade_answered_with, it) } ?: context.getString(io.github.erikfrish.herdline.R.string.shade_answered)
    override fun answeredElsewhere() = context.getString(io.github.erikfrish.herdline.R.string.shade_answered_elsewhere)
}

/** Takes a tap on a notification's answer button to [AgentNotifications.answer], within the broadcast's time. */
class ShadeAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val node = intent.getStringExtra(EXTRA_NODE) ?: return
        val dialog = intent.getStringExtra(EXTRA_DIALOG) ?: return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val key = AlertKey(node, intent.getStringExtra(EXTRA_PANE))
        val app = context.applicationContext as HerdlineApp
        val pending = goAsync()
        app.scope.launch {
            try {
                app.notifications.answer(key, dialog, action, app.connections.value, app.settings.settings.value.lockDetail)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "io.github.erikfrish.herdline.SHADE_ANSWER"
        const val EXTRA_NODE = "node"
        const val EXTRA_PANE = "pane"
        const val EXTRA_DIALOG = "dialog"
        const val EXTRA_ACTION = "action"
    }
}
