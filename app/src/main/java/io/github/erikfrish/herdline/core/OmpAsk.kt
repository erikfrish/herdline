package io.github.erikfrish.herdline.core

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
) {
    val isText: Boolean get() = options.isEmpty() && text != null
}

data class AskDialog(val id: String, val at: Long?, val questions: List<AskQuestion>)

/** What the user has put in for one question. [otherOn]: the free-text choice is picked, [other] its text. */
data class AskDraft(val selected: List<String> = emptyList(), val otherOn: Boolean = false, val other: String = "", val text: String = "", val note: String = "")

object OmpAsk {
    private fun JSONObject.str(key: String) = if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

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
            val id = d.str("id") ?: return@mapNotNull null
            val qs = d.optJSONArray("questions") ?: JSONArray()
            val questions = (0 until qs.length()).mapNotNull { k ->
                val q = qs.optJSONObject(k) ?: return@mapNotNull null
                val qid = q.str("id") ?: return@mapNotNull null
                val opts = q.optJSONArray("options")?.let { a ->
                    (0 until a.length()).mapNotNull { n -> a.optJSONObject(n)?.let { o -> o.str("label")?.let { AskOption(it, o.str("description")) } } }
                }.orEmpty()
                AskQuestion(
                    id = qid,
                    question = q.optString("question"),
                    header = q.str("header"),
                    options = opts,
                    multi = q.optBoolean("multi"),
                    other = q.optBoolean("other"),
                    text = q.str("text"),
                    required = q.optBoolean("required"),
                    recommended = recommended(q, opts),
                )
            }
            AskDialog(id, if (d.has("at") && !d.isNull("at")) d.optLong("at") else null, questions)
        }
    }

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

    /** Why this question can't be sent yet, in a word or two; null when it can. */
    fun problem(q: AskQuestion, d: AskDraft): String? = when {
        q.isText -> if (d.text.isBlank() && q.required) "Required" else null
        d.otherOn && d.other.isBlank() -> "Type your answer"
        q.required && d.selected.isEmpty() && !d.otherOn -> "Required"
        else -> null
    }

    fun ready(dialog: AskDialog, drafts: Map<String, AskDraft>): Boolean =
        dialog.questions.isNotEmpty() && dialog.questions.all { problem(it, drafts[it.id] ?: AskDraft()) == null }

    /** The `answers` for [dialog], or null while any question has a [problem]. Labels keep the options' order. */
    fun answers(dialog: AskDialog, drafts: Map<String, AskDraft>): JSONArray? {
        if (!ready(dialog, drafts)) return null
        val out = JSONArray()
        for (q in dialog.questions) {
            val d = drafts[q.id] ?: AskDraft()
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

    /** A refusal's reason as one short line. */
    fun refusal(reason: String): String = when (reason) {
        "gone" -> "No longer asked"
        "bad_answer" -> "OMP did not accept that answer"
        "uncertain" -> "Not confirmed: check the terminal"
        else -> "Could not answer ($reason)"
    }
}
