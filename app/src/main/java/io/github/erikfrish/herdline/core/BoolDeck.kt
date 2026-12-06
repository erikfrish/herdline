package io.github.erikfrish.herdline.core

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * OMP's `<booldeck>` (OMP 19.4.0+): yes/no cards the user swipes right (yes), left (no) or up (skip).
 * OMP takes `{data: {card: true|false}}`, a skipped card left out, and records each card's answer as its
 * side's label (`""` when skipped).
 */
enum class Verdict { Yes, No, Skip }

/** One card: the name its answer goes under, its content, and what its two sides mean. */
data class DeckCard(val name: String, val blocks: List<FormBlock>, val yes: String, val no: String) {
    /** OMP's `cardQuestion`: the first text block, else the first picture's alt, else the name. */
    val question: String
        get() = blocks.firstNotNullOfOrNull { (it as? FormBlock.Text)?.let { t -> formText(t.spans) } }
            ?: blocks.firstNotNullOfOrNull { b -> ((b as? FormBlock.Picture)?.alt ?: (b as? FormBlock.Svg)?.alt)?.takeIf(String::isNotBlank) }
            ?: name

    companion object {
        /** A card of OMP's `form.cards` (`SwipeCard`), its blocks read by [block]. */
        fun parse(json: JSONObject, block: (JSONObject) -> FormBlock): DeckCard {
            val blocks = json.optJSONArray("blocks")
            return DeckCard(
                json.getString("name").also { require(it.isNotBlank()) { "Unnamed card" } },
                (0 until (blocks?.length() ?: 0)).map { block(blocks!!.getJSONObject(it)) },
                json.optString("yes").ifBlank { "Yes" },
                json.optString("no").ifBlank { "No" },
            )
        }
    }
}

/** How a finished deck went: so many each way. */
data class DeckTally(val yes: Int, val no: Int, val skipped: Int)

object BoolDeck {
    /** The verdicts after one more swipe; none past the last card. */
    fun swipe(verdicts: List<Verdict>, cards: Int, verdict: Verdict): List<Verdict> = if (verdicts.size < cards) verdicts + verdict else verdicts

    /** The verdicts with the last one taken back: its card is current again. */
    fun undo(verdicts: List<Verdict>): List<Verdict> = verdicts.dropLast(1)

    /**
     * Where a deck's progress is kept: its dialog [id] and the cards themselves, so a host that numbers its
     * dialogs afresh after a restart hands no answers to another deck under a reused id.
     */
    fun progressKey(id: String, cards: List<DeckCard>): String =
        id + "\u0000" + cards.joinToString("\u0001") { "${it.name}\u0002${it.question}\u0002${it.yes}\u0002${it.no}" }.hashCode().toUInt().toString(16)

    /**
     * Saved verdicts as the deck takes them back: only well-formed ones, and never the last card's, so a
     * deck left whole (its send refused or cut off) goes again with that card's swipe.
     */
    fun restore(codes: String, cards: Int): String =
        if (codes.all { it in '0'..'2' }) codes.take((cards - 1).coerceAtLeast(0)) else ""

    /** OMP's form data: each card swiped yes `true`, no `false`; a skipped card (or one not reached) left out. */
    fun data(cards: List<DeckCard>, verdicts: List<Verdict>): JSONObject = JSONObject().also { data ->
        cards.zip(verdicts).forEach { (card, verdict) ->
            when (verdict) {
                Verdict.Yes -> data.put(card.name, true)
                Verdict.No -> data.put(card.name, false)
                Verdict.Skip -> Unit
            }
        }
    }

    /**
     * The answers of a plain OMP's intercepted deck, one per card swiped: its side's label, nothing picked for
     * a skipped one (the host leaves it out), so even a deck skipped whole has answers to send.
     */
    fun answers(cards: List<DeckCard>, verdicts: List<Verdict>): JSONArray = JSONArray().also { out ->
        cards.zip(verdicts).forEach { (card, verdict) ->
            val picked = when (verdict) {
                Verdict.Yes -> JSONArray().put(card.yes)
                Verdict.No -> JSONArray().put(card.no)
                Verdict.Skip -> JSONArray()
            }
            out.put(JSONObject().put("id", card.name).put("selected", picked))
        }
    }

    /**
     * The verdict a card let go at ([dx], [dy]) px from its place, moving at ([vx], [vy]) px/s, gives: past
     * [threshold] (after a short fling's projection) sideways it is Yes right and No left, upwards Skip;
     * anything less springs back (null). The larger axis decides; down is nothing.
     */
    fun verdictFor(dx: Float, dy: Float, vx: Float, vy: Float, threshold: Float): Verdict? {
        val x = dx + vx * FLING_PROJECTION_S
        val y = dy + vy * FLING_PROJECTION_S
        return when {
            kotlin.math.abs(x) >= threshold && kotlin.math.abs(x) >= kotlin.math.abs(y) -> if (x > 0) Verdict.Yes else Verdict.No
            y <= -threshold && -y > kotlin.math.abs(x) -> Verdict.Skip
            else -> null
        }
    }

    /** "✓ 9 Fix · 2 Ignore · 1 skipped": the sides that got any, in that order; all three at zero says none. */
    fun summary(tally: DeckTally, yes: String, no: String, count: (Int, String) -> String, skipped: (Int) -> String): String {
        val parts = listOfNotNull(
            count(tally.yes, yes).takeIf { tally.yes > 0 },
            count(tally.no, no).takeIf { tally.no > 0 },
            skipped(tally.skipped).takeIf { tally.skipped > 0 },
        ).ifEmpty { listOf(skipped(0)) }
        return "✓ " + parts.joinToString(" · ")
    }

    fun tally(verdicts: List<Verdict?>): DeckTally =
        DeckTally(verdicts.count { it == Verdict.Yes }, verdicts.count { it == Verdict.No }, verdicts.count { it == Verdict.Skip })

    /**
     * [answers] of an `ask` result with each deck card's [ChatFormAnswer.verdict], read from the data OMP
     * wrote into [text] ("User answers:" and the JSON). A result whose data holds a boolean for an answer is
     * a deck's (a deck holds only cards): its booleans are Yes and No, its other answers skipped cards. Any
     * other result comes back as it was.
     */
    fun withVerdicts(answers: List<ChatFormAnswer>, text: String): List<ChatFormAnswer> {
        if (answers.isEmpty()) return answers
        val start = text.indexOf('{').takeIf { it >= 0 } ?: return answers
        val data = runCatching { JSONTokener(text.substring(start)).nextValue() as? JSONObject }.getOrNull() ?: return answers
        if (answers.none { data.opt(it.name) is Boolean }) return answers
        return answers.map { a ->
            a.copy(verdict = when (data.opt(a.name)) {
                true -> Verdict.Yes
                false -> Verdict.No
                else -> Verdict.Skip
            })
        }
    }
}

/** How far a release's speed carries the card on (s): a quick flick counts as the distance it would go. */
private const val FLING_PROJECTION_S = 0.12f
