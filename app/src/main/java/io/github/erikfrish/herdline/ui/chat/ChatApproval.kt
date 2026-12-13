package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.ChatDialog
import org.json.JSONObject

/** One remembered-approval choice OMP offers (`always-ask-cached`): its scope and its two labels. */
internal data class ApprovalGrant(val scope: String, val label: String, val alwaysLabel: String)

/**
 * One answer an OMP tool approval takes, in OMP's own terms: this call only, later like calls this
 * session, one of its [ApprovalGrant]s (for this session or, [Grant.always], across sessions), or no.
 */
internal sealed interface ApprovalChoice {
    val approves: Boolean
    /** The value OMP's `submitDialog` takes for this answer: a bare word or a grant object. */
    val answer: Any

    data object Once : ApprovalChoice {
        override val approves = true
        override val answer: Any get() = "once"
    }

    data object Session : ApprovalChoice {
        override val approves = true
        override val answer: Any get() = "session"
    }

    data class Grant(val grant: ApprovalGrant, val always: Boolean) : ApprovalChoice {
        override val approves = true
        override val answer: Any get() = JSONObject().put("grant", grant.scope).put("always", always)
    }

    data object Deny : ApprovalChoice {
        override val approves = false
        override val answer: Any get() = "deny"
    }
}

/**
 * An OMP tool approval as Chat shows it: [title] is the prompt's first line (`Allow tool: bash`),
 * [details] the rest of the full prompt as OMP wrote it (the command, a reason, a folder listing),
 * [choices] in OMP's own order: approve once, for the session, each grant for the session, each
 * grant always, deny. [answerable]: the agent's loaded Chat integration takes Herdline's answer (its
 * snapshot carries `approvalWire`); an agent started on an older copy would refuse every one, so
 * Chat sends the user to Terminal instead until the agent restarts on the updated integration.
 */
internal data class ApprovalPrompt(val title: String, val details: String, val choices: List<ApprovalChoice>, val answerable: Boolean) {
    /** Grants are on offer, so plain approval reads "Approve once", as OMP labels it beside them. */
    val onceBesideGrants: Boolean get() = choices.any { it is ApprovalChoice.Grant }
}

/**
 * The approval [dialog] asks, or null when it is no tool approval or offers no answer Chat can give:
 * OMP lists `once` and `deny` on every one, so a snapshot without both is not trusted.
 */
internal fun approvalPrompt(dialog: ChatDialog): ApprovalPrompt? {
    if (dialog.kind != "approve" || !dialog.submittable) return null
    val options = dialog.raw.optJSONArray("options") ?: return null
    val offered = (0 until options.length()).mapNotNull { options.opt(it) as? String }
    if ("once" !in offered || "deny" !in offered) return null
    val grantArray = dialog.raw.optJSONArray("grants")
    val grants = (0 until (grantArray?.length() ?: 0)).mapNotNull { at ->
        val grant = grantArray?.optJSONObject(at) ?: return@mapNotNull null
        val scope = grant.optString("scope").takeIf(String::isNotBlank) ?: return@mapNotNull null
        ApprovalGrant(scope, grant.optString("label").ifBlank { scope }, grant.optString("alwaysLabel").ifBlank { scope })
    }
    val choices = buildList {
        add(ApprovalChoice.Once)
        if ("session" in offered) add(ApprovalChoice.Session)
        grants.forEach { add(ApprovalChoice.Grant(it, always = false)) }
        grants.forEach { add(ApprovalChoice.Grant(it, always = true)) }
        add(ApprovalChoice.Deny)
    }
    val message = dialog.raw.optString("message").trimEnd()
    val lines = message.ifBlank { dialog.title }.lines()
    val title = lines.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    val details = lines.dropWhile { it.isBlank() }.drop(1).joinToString("\n").trim('\n')
    return ApprovalPrompt(title, details, choices, answerable = dialog.raw.optInt("approvalWire", 0) >= APPROVAL_WIRE)
}

/** The `approvalWire` the host ingress marks an approval with once it hands `{approval}` answers to OMP. */
internal const val APPROVAL_WIRE = 1

/**
 * The submit body for [choice]. Herdline's dialog wire carries an object, so the bare word or grant
 * travels as `{approval: …}` and the host ingress hands OMP the value inside.
 */
internal fun approvalAnswer(choice: ApprovalChoice): JSONObject = JSONObject().put("approval", choice.answer)

/** Details longer than this many lines or characters start folded, the head shown. */
internal const val APPROVAL_FOLD_LINES = 8
internal const val APPROVAL_FOLD_CHARS = 600

internal fun approvalFolds(details: String): Boolean =
    details.length > APPROVAL_FOLD_CHARS || details.count { it == '\n' } >= APPROVAL_FOLD_LINES

/** The folded head of [details]: its first lines, capped in length. */
internal fun approvalHead(details: String): String =
    details.lines().take(APPROVAL_FOLD_LINES).joinToString("\n").take(APPROVAL_FOLD_CHARS).trimEnd() + "…"

/**
 * What the approval card shows after a tap. [chosen] the answer tapped and not yet reverted;
 * [submitError] the host's refusal of it. An answer on its way shows only a pending line at once,
 * never a result: "Approved" is the host's word, shown as [DialogSettled.Approval] once it
 * confirmed. A refusal or an unconfirmed send brings the card back with its reason.
 */
internal sealed interface ApprovalFace {
    data class Choosing(val refusal: String?) : ApprovalFace
    data class Pending(val choice: ApprovalChoice) : ApprovalFace
}

internal fun approvalFace(chosen: ApprovalChoice?, submitError: String?): ApprovalFace = when {
    chosen != null && submitError == null -> ApprovalFace.Pending(chosen)
    else -> ApprovalFace.Choosing(submitError)
}

/** How an approval ended once the host took [answer] (a body from [approvalAnswer]). */
internal fun approvalSettled(prompt: ApprovalPrompt, answer: JSONObject): DialogSettled.Approval =
    DialogSettled.Approval(approved = answer.opt("approval") != ApprovalChoice.Deny.answer, title = prompt.title)
