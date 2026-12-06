package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.longOrNull
import io.github.erikfrish.herdline.core.json.nonEmptyOrNull
import org.json.JSONArray
import org.json.JSONObject

data class AskOption(val label: String, val description: String?)

/** One question of an `ask` dialog; a text field has no options and the input type in [text]. */
data class AskQuestion(
    val id: String,
    val question: String,
    val header: String?,
    val options: List<AskOption>,
    val multi: Boolean,
    val other: Boolean,
    val text: String?,
    val required: Boolean,
    /** Labels OMP recommends. */
    val recommended: Set<String>,
    /** What the question starts with: a form's checked options or a text field's value. */
    val initial: AskDraft = AskDraft(),
    /** Text above a form field that is not its label; none for an ask tool question. */
    val description: String? = null,
    /** A `<booldeck>` card of a plain OMP (the host reads its deck), with the deck's own text on the first. */
    val card: DeckCard? = null,
    val cardIntro: List<String> = emptyList(),
) {
    val isText: Boolean get() = options.isEmpty() && text != null
}

/**
 * One waiting dialog. [native]: the dialog as OMP lists it (a form as OMP parsed it, a tool approval's own
 * answers), when the host sends it; it is then answered in OMP's own shape ([OmpAsk.nativeAnswers]).
 * [timeout]: how long after [at] it closes on its own.
 */
data class AskDialog(val id: String, val at: Long?, val questions: List<AskQuestion>, val native: ChatDialog? = null, val timeout: Long? = null) {
    /** Every question is a card: the dialog is a deck. */
    val deck: List<DeckCard>? get() = questions.takeIf { it.isNotEmpty() && it.all { q -> q.card != null } }?.map { it.card!! }
}

/** What the user has put in for one question. [otherOn]: the free-text choice is picked, [other] its text. */
data class AskDraft(val selected: List<String> = emptyList(), val otherOn: Boolean = false, val other: String = "", val text: String = "", val note: String = "")

/** Why a question can't be sent yet; the UI words it. */
enum class AskProblem { Required, TypeAnswer }

/** How OMP refused an answer ([OmpAsk.refusal]); the UI words it. */
enum class AskRefusal { Gone, BadAnswer, Uncertain, Other }

object OmpAsk {
    private fun recommended(q: JSONObject, options: List<AskOption>): Set<String> {
        val out = LinkedHashSet<String>()
        fun add(v: Any?) {
            when (v) {
                is String -> if (options.any { it.label == v }) out += v
                is Number -> options.getOrNull(v.toInt())?.let { out += it.label }
                is JSONArray -> for (i in 0 until v.length()) add(v.opt(i))
            }
        }
        if (q.has("recommended") && !q.isNull("recommended")) add(q.opt("recommended"))
        return out
    }

    fun dialogs(text: String?): OmpReply<List<AskDialog>> = OmpControlJson.reply(text) { j ->
        val list = j.getJSONArray("dialogs")
        (0 until list.length()).mapNotNull { i ->
            val d = list.optJSONObject(i) ?: return@mapNotNull null
            val id = d.nonEmptyOrNull("id") ?: return@mapNotNull null
            val qs = d.optJSONArray("questions") ?: JSONArray()
            val questions = (0 until qs.length()).mapNotNull { k ->
                val q = qs.optJSONObject(k) ?: return@mapNotNull null
                val qid = q.nonEmptyOrNull("id") ?: return@mapNotNull null
                val opts = q.optJSONArray("options")?.let { a ->
                    (0 until a.length()).mapNotNull { n -> a.optJSONObject(n)?.let { o -> o.nonEmptyOrNull("label")?.let { AskOption(it, o.nonEmptyOrNull("description")) } } }
                }.orEmpty()
                AskQuestion(
                    id = qid,
                    question = q.optString("question"),
                    header = q.nonEmptyOrNull("header"),
                    description = q.nonEmptyOrNull("description"),
                    options = opts,
                    multi = q.optBoolean("multi"),
                    other = q.optBoolean("other"),
                    text = q.nonEmptyOrNull("text"),
                    required = q.optBoolean("required"),
                    recommended = recommended(q, opts),
                    initial = q.optJSONObject("initial")?.let { init ->
                        val picked = init.optJSONArray("selected")
                        AskDraft(
                            selected = (0 until (picked?.length() ?: 0)).mapNotNull { n -> picked?.optString(n)?.takeIf { l -> opts.any { it.label == l } } },
                            text = init.optString("text"),
                        )
                    } ?: AskDraft(),
                    card = q.optJSONObject("card")?.let { c ->
                        runCatching {
                            DeckCard.parse(c.put("name", qid)) { formBlock(it, emptyList()) }
                        }.getOrNull()
                    },
                    cardIntro = q.optJSONObject("card")?.optJSONArray("intro")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) } }.orEmpty(),
                )
            }
            // A snapshot this app cannot read leaves the dialog to its questions, as for a host that sends none.
            val native = d.optJSONObject("dialog")?.let { runCatching { ChatDialog.parse(it) }.getOrNull() }?.takeIf { it.id == id }
            AskDialog(id, d.longOrNull("at"), questions, native, d.longOrNull("timeout")?.takeIf { it > 0 })
        }
    }

    /** The `answers` that carry [answer], a reply in the shape OMP's own dialog returns, for a dialog with a [AskDialog.native] snapshot. */
    fun nativeAnswers(answer: JSONObject): JSONArray = JSONArray().put(JSONObject().put("answer", answer))

    /** Picks or unpicks [label]: one at a time for a single choice, any number for a multi one; picking clears the Other choice of a single. */
    fun toggle(q: AskQuestion, draft: AskDraft, label: String): AskDraft = when {
        q.multi -> draft.copy(selected = if (label in draft.selected) draft.selected - label else draft.selected + label)
        else -> draft.copy(selected = listOf(label), otherOn = false)
    }

    /** Picks or unpicks Other. */
    fun toggleOther(q: AskQuestion, draft: AskDraft): AskDraft = when {
        q.multi -> draft.copy(otherOn = !draft.otherOn)
        else -> draft.copy(selected = emptyList(), otherOn = true)
    }

    /** Why this question can't be sent yet; null when it can. */
    fun problem(q: AskQuestion, d: AskDraft): AskProblem? = when {
        q.isText -> if (d.text.isBlank() && q.required) AskProblem.Required else null
        d.otherOn && d.other.isBlank() -> AskProblem.TypeAnswer
        q.required && d.selected.isEmpty() && !d.otherOn -> AskProblem.Required
        else -> null
    }

    fun ready(dialog: AskDialog, drafts: Map<String, AskDraft>): Boolean =
        dialog.questions.isNotEmpty() && dialog.questions.all { problem(it, drafts[it.id] ?: it.initial) == null }

    /** The `answers` for [dialog], or null while any question has a [problem]. Labels keep the options' order. */
    fun answers(dialog: AskDialog, drafts: Map<String, AskDraft>): JSONArray? {
        if (!ready(dialog, drafts)) return null
        val out = JSONArray()
        for (q in dialog.questions) {
            val d = drafts[q.id] ?: q.initial
            val o = JSONObject().put("id", q.id)
            if (q.isText) {
                o.put("selected", JSONArray()).put("other", d.text.trim())
            } else {
                o.put("selected", JSONArray(q.options.map { it.label }.filter { it in d.selected }))
                if (d.otherOn && d.other.isNotBlank()) o.put("other", d.other.trim())
            }
            if (d.note.isNotBlank()) o.put("note", d.note.trim())
            out.put(o)
        }
        return out
    }

    /** A refusal's reason as a code. */
    fun refusal(reason: String): AskRefusal = when (reason) {
        "gone" -> AskRefusal.Gone
        "bad_answer" -> AskRefusal.BadAnswer
        "uncertain" -> AskRefusal.Uncertain
        else -> AskRefusal.Other
    }

    /**
     * Whether Submit is live. After an `uncertain` refusal OMP may already have taken the answer,
     * so it stays locked for this dialog (as the ingress forms do) rather than answering twice.
     */
    fun canSubmit(ready: Boolean, sending: Boolean, uncertain: Boolean): Boolean = ready && !sending && !uncertain

    /** The steps of a card for [questions]: one per question, then a Review when there are several. */
    fun steps(questions: Int): Int = if (questions > 1) questions + 1 else 1

    fun isReview(questions: Int, step: Int): Boolean = questions > 1 && step == questions

    /** Whether the user may go on from question [step]: the question has no [problem]. The Review step has none. */
    fun stepProblem(dialog: AskDialog, drafts: Map<String, AskDraft>, step: Int): AskProblem? {
        val q = dialog.questions.getOrNull(step) ?: return null
        return problem(q, drafts[q.id] ?: q.initial)
    }

    /** What the Review shows for one answer: picked labels in the options' order, then the typed own answer. */
    fun summary(q: AskQuestion, d: AskDraft): String {
        if (q.isText) return d.text.trim()
        val picked = q.options.map { it.label }.filter { it in d.selected }
        return (if (d.otherOn && d.other.isNotBlank()) picked + d.other.trim() else picked).joinToString(", ")
    }
}
