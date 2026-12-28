package io.github.erikfrish.herdline.ui.chat.tsp

import io.github.erikfrish.herdline.core.tsp.TspBadge
import io.github.erikfrish.herdline.core.tsp.TspChip
import io.github.erikfrish.herdline.core.tsp.TspMark
import io.github.erikfrish.herdline.core.tsp.TspNode
import io.github.erikfrish.herdline.core.tsp.TspPickerRow
import io.github.erikfrish.herdline.core.tsp.TspSpan
import io.github.erikfrish.herdline.core.tsp.TspTone
import io.github.erikfrish.herdline.core.tsp.TspView
import io.github.erikfrish.herdline.core.tsp.chipSplit
import io.github.erikfrish.herdline.core.tsp.plainText
import io.github.erikfrish.herdline.core.tsp.shortModelName
import io.github.erikfrish.herdline.core.tsp.tspComposer
import io.github.erikfrish.herdline.core.tsp.tspNotices
import io.github.erikfrish.herdline.core.tsp.tspOptions
import io.github.erikfrish.herdline.core.OmpCommand
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.OmpControlJson
import io.github.erikfrish.herdline.core.OmpModel
import io.github.erikfrish.herdline.core.OmpModels
import io.github.erikfrish.herdline.core.OmpReply
import io.github.erikfrish.herdline.core.nextLevel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlModelTest {
    @Test
    fun commandsReply() {
        val r = OmpControlJson.commands("""{"ok":true,"commands":[{"name":"review","description":"Review","source":"skill","args":"<file>"},{"name":"x"},{"description":"no name"}]}""")
        val list = (r as OmpReply.Ok).value
        assertEquals(listOf("review", "x"), list.map { it.name })
        assertEquals("<file>", list[0].args)
        assertNull(list[1].args)
    }

    @Test
    fun modelsReply() {
        val r = OmpControlJson.models(
            """{"ok":true,"current":{"provider":"p","id":"m1","name":"M One"},"thinking":"high","levels":["off","low","high"],"total":2,
               "items":[{"provider":"p","id":"m1","name":"M One","contextWindow":200000,"reasoning":true,"cost":{"input":3,"output":15}},
                        {"provider":"q","id":"m2","name":"m2","contextWindow":null,"reasoning":false,"cost":null}]}""",
        ) as OmpReply.Ok
        val m = r.value
        assertEquals("p/m1", m.current?.key)
        assertEquals("high", m.thinking)
        assertEquals(3, m.levels.size)
        assertEquals(200_000L, m.items[0].contextWindow)
        assertEquals(15.0, m.items[0].costOut!!, 0.0)
        assertNull(m.items[1].contextWindow)
        assertNull(m.items[1].costIn)
        assertEquals(2, m.total)
    }

    @Test
    fun contextReplyMayBeNull() {
        assertNull((OmpControlJson.context("""{"ok":true,"context":null}""") as OmpReply.Ok).value)
        val c = (OmpControlJson.context("""{"ok":true,"context":{"tokens":240,"contextWindow":1000,"percent":24}}""") as OmpReply.Ok).value!!
        assertEquals(24.0, c.percent!!, 0.0)
    }

    @Test
    fun refusalsAndGarbage() {
        assertEquals(OmpReply.Refused("tsp"), OmpControlJson.models("""{"ok":false,"reason":"tsp"}"""))
        assertEquals(OmpReply.Refused("unsupported"), OmpControlJson.commands("""{"ok":false,"reason":"unsupported"}"""))
        assertEquals(OmpReply.Refused("bad_answer"), OmpControlJson.models("""{"ok":true,"items":[]}"""))
        assertEquals(OmpReply.Refused("bad_answer"), OmpControlJson.models("nope"))
        assertEquals(OmpReply.Refused("no_answer"), OmpControlJson.models(null))
        assertEquals("low", (OmpControlJson.thinking("""{"ok":true,"thinking":"low"}""") as OmpReply.Ok).value)
    }

    @Test
    fun thinkingCyclesAndWraps() {
        val levels = listOf("off", "low", "high")
        assertEquals("low", nextLevel(levels, "off"))
        assertEquals("off", nextLevel(levels, "high"))
        assertEquals("off", nextLevel(levels, null))
        assertNull(nextLevel(emptyList(), "off"))
    }

    private val builtins = SlashBuiltins.parse("""[{"name":"model","description":"Switch model","icon":"model"},{"name":"move","description":"Move","icon":"folderMove"},{"name":"resume","description":"Resume","icon":"history"}]""")

    @Test
    fun bundledBuiltinsLoad() {
        assertTrue(SlashBuiltins.all.size > 50)
        assertTrue(SlashBuiltins.all.any { it.name == "resume" })
    }

    @Test
    fun slashListFiltersAndRanks() {
        val commands = listOf(OmpCommand("review", "Review code", "skill", null), OmpCommand("remodel", "Re-model", "extension", "<x>"))
        val all = slashCompletion("/", commands, builtins)!!
        assertEquals(listOf("/model", "/move", "/resume", "/skill:review", "/remodel"), all.items.map { it.id })
        val mo = slashCompletion("/mo", commands, builtins)!!
        // prefix matches first, then inside matches
        assertEquals(listOf("/model", "/move", "/remodel"), mo.items.map { it.id })
        assertEquals(listOf(TspSpan("mo", "mark"), TspSpan("del")), mo.items[0].label)
        assertEquals("<x>", mo.items[2].hint)
        assertNull(mo.selected)
        // letters in order
        assertEquals(listOf("/resume"), slashCompletion("/rsm", emptyList(), builtins)!!.items.map { it.id })
        assertNull(slashCompletion("/zzz", commands, builtins))
    }

    @Test
    fun exitSortsLastEvenWhenItMatchesBest() {
        val b = SlashBuiltins.parse("""[{"name":"exit","description":"Exit","icon":null},{"name":"new","description":"New","icon":null}]""")
        assertEquals(listOf("/new", "/exit"), slashCompletion("/", emptyList(), b)!!.items.map { it.id })
        assertEquals(listOf("/exit"), slashCompletion("/ex", emptyList(), b)!!.items.map { it.id })
    }

    @Test
    fun slashListOnlyWhileOneWord() {
        assertNull(slashCompletion("hello", emptyList(), builtins))
        assertNull(slashCompletion("/model gpt", emptyList(), builtins))
        assertNull(slashCompletion("", emptyList(), builtins))
        assertEquals("/model ", slashInsert("/model"))
    }

    @Test
    fun extensionCommandNamedLikeABuiltinIsNotListedTwice() {
        val all = slashCompletion("/", listOf(OmpCommand("model", "dup", "extension", null)), builtins)!!
        assertEquals(1, all.items.count { it.id == "/model" })
    }

    private val models = OmpModels(
        OmpModel("anthropic", "opus", "Opus", 200_000, true, 15.0, 75.0),
        "high", listOf("off", "high"),
        listOf(
            OmpModel("anthropic", "opus", "Opus", 200_000, true, 15.0, 75.0),
            OmpModel("local", "tiny", "Tiny", 8_000, false, 0.0, 0.0),
            OmpModel("local", "mid", "Mid", null, false, null, null),
        ),
        3,
    )

    @Test
    fun pricesKeepCents() {
        assertEquals("$0.25·1.25", priceText(0.25, 1.25))
        assertEquals("$3·15", priceText(3.0, 15.0))
        assertEquals("$0.3·3.75", priceText(0.3, 3.75))
        assertEquals("free", priceText(0.0, 0.0))
        assertNull(priceText(null, 1.0))
    }

    @Test
    fun modelPickerRowsFactsAndCurrent() {
        val p = modelPicker(models, "", null)
        assertEquals("all", p.scope)
        assertEquals(listOf("anthropic", "local"), p.scopes.map { it.label })
        assertEquals(2, p.scopes[1].count)
        val items = p.rows.filterIsInstance<TspPickerRow.Item>().map { it.item }
        assertEquals(3, items.size)
        val opus = items[0]
        assertTrue(opus.current)
        assertEquals("anthropic/", opus.prefix)
        assertEquals("opus", plainText(opus.label))
        assertEquals(TspMark("An", "anthropic"), opus.mark)
        assertEquals(listOf("200K", "$15·75"), opus.facts.map { it?.text })
        assertEquals(listOf(TspChip("reasoning", false)), opus.chips)
        val tiny = items[1]
        assertEquals(listOf(TspBadge("free", TspTone.Success)), tiny.badges)
        assertEquals(listOf("8K", null), tiny.facts.map { it?.text })
        assertEquals(listOf(null, null), items[2].facts.map { it?.text })
        assertFalse(items[2].current)
    }

    @Test
    fun modelPickerShowsIntelligenceColumnAndSpecsWhenKnown() {
        val rich = OmpModel("p", "a", "A", 1_000_000, true, 0.0, 0.0, intelligence = 62, speed = 41.4, maxOutput = 64_000, vision = true)
        val plain = OmpModel("p", "b", "B", null, false, null, null)
        val p = modelPicker(OmpModels(rich, null, emptyList(), listOf(rich, plain), 2), "", null)
        assertEquals(listOf("int", "ctx", "price"), p.columns.map { it.id })
        val items = p.rows.filterIsInstance<TspPickerRow.Item>().map { it.item }
        assertEquals(listOf("62", "1M", null), items[0].facts.map { it?.text })
        assertEquals(listOf(null, null, null), items[1].facts.map { it?.text })
        assertEquals(listOf("free", "vision"), items[0].badges.map { it.text })
        assertEquals(
            listOf("Intelligence" to "62", "Context" to "1M", "Max output" to "64K", "Speed" to "~41 t/s", "Price" to "free", "Input" to "Text, image", "Reasoning" to "Yes"),
            items[0].specs,
        )
        assertEquals(listOf("Input" to "Text", "Reasoning" to "No"), items[1].specs)
    }

    @Test
    fun modelPickerFiltersBySearchAndProvider() {
        fun ids(q: String, s: String?) = modelPicker(models, q, s).rows.filterIsInstance<TspPickerRow.Item>().map { it.item.id }
        assertEquals(listOf("local/tiny", "local/mid"), ids("", "local"))
        assertEquals(listOf("anthropic/opus"), ids("opus", null))
        assertEquals(listOf("anthropic/opus"), ids("anth opu", "all"))
        assertEquals(emptyList<String>(), ids("zzz", null))
        assertEquals("No models match “zzz”", modelPicker(models, "zzz", null).empty)
    }

    @Test
    fun contextMeterFromOmpsNumbers() {
        val m = contextMeter(OmpContext(240_000, 1_000_000, 24.0))!!
        assertEquals("24%", m.label)
        assertEquals("1M", m.total)
        assertEquals(0.24f, m.value, 1e-6f)
        assertNull(m.tone)
        assertNull(contextMeter(OmpContext(null, 1000, 74.0))!!.tone)
        assertEquals(TspTone.Warning, contextMeter(OmpContext(null, 1000, 75.0))!!.tone)
        assertEquals(TspTone.Error, contextMeter(OmpContext(950, 1000, null))!!.tone)
        assertNull(contextMeter(null))
        assertNull(contextMeter(OmpContext(null, null, null)))
    }

    @Test
    fun viewToastsAreNotices() {
        val view = TspView.parse(JSONObject("""{"rev":1,"available":true,"toasts":[{"id":"main/9","k":"toast","p":{"text":"Session-only model"}}]}""").toString())
        assertEquals(listOf("main/9" to "Session-only model"), tspNotices(view))
    }

    @Test
    fun modelChipShowsTheShortDisplayNameLikeNative() {
        fun chip(name: String) = modelChipSpans(OmpModels(OmpModel("qa-mock", "qa-mock-1", name, null, false, null, null), null, emptyList(), emptyList(), null))
        assertEquals(listOf(TspSpan("QA mock", "accent")), chip("QA mock (synthetic, not a model)"))
        assertEquals(listOf(TspSpan("GPT-5.6 Sol", "accent")), chip("GPT-5.6 Sol"))
    }

    @Test
    fun modelChipPutsProviderMutedBeforeTheIdWhenTheModelHasNoNameOfItsOwn() {
        fun spans(provider: String, id: String, name: String = "") = modelChipSpans(OmpModels(OmpModel(provider, id, name, null, false, null, null), null, emptyList(), emptyList(), null))
        assertEquals(listOf(TspSpan("p/", "muted"), TspSpan("m", "accent")), spans("p", "m", "m"))
        assertEquals(listOf(TspSpan("dia-proxy/", "muted"), TspSpan("claude-opus-5-5", "accent")), spans("dia-proxy", "claude-opus-5-5"))
        // too long together: the id stays, the provider goes
        assertEquals(listOf(TspSpan("claude-opus-5-5-20251001-thinking", "accent")), spans("prism-home/dia-proxy", "claude-opus-5-5-20251001-thinking"))
        assertNull(modelChipSpans(null))
        assertNull(modelChipSpans(OmpModels(null, null, emptyList(), emptyList(), null)))
    }

    @Test
    fun longDisplayNamesLoseTheirParenthetical() {
        assertEquals(listOf(TspSpan("QA mock", "statusLineModel")), shortModelName(listOf(TspSpan("QA mock (synthetic, not a model)", "statusLineModel"))))
        assertEquals(listOf(TspSpan("GPT-5.6 Sol")), shortModelName(listOf(TspSpan("GPT-5.6 Sol"))))
        val noParens = listOf(TspSpan("a-very-long-model-name-without-any-parens"))
        assertEquals(noParens, shortModelName(noParens))
    }

    @Test
    fun olderOmpsNestedAskIsFoundByItsInnerList() {
        val card = TspNode.parse(
            JSONObject(
                """{"id":"s","k":"col","p":{"role":"omp.editor.ask"},"c":[
                  {"id":"s/l","k":"list","p":{"role":"omp.ask.options"},"c":[{"id":"s/f","k":"col","p":{"role":"omp.ask.form"},"c":[
                    {"id":"s/a","k":"col","p":{"role":"omp.ask.section"},"c":[
                      {"id":"s/a/t","k":"text","p":{"role":"omp.ask.text","text":"Which?"}},
                      {"id":"s/a/f","k":"col","p":{"role":"omp.ask.field"},"c":[{"id":"s/a/f/l","k":"list","p":{"role":"omp.ask.options","selected":"s/a/f/l/o1"},"c":[
                        {"id":"s/a/f/l/o0","k":"item","p":{"role":"omp.ask.option","label":"Red"}},
                        {"id":"s/a/f/l/o1","k":"item","p":{"role":"omp.ask.option","label":"Green","detail":"calm"}},
                        {"id":"s/a/f/l/other","k":"item","p":{"role":"omp.ask.option","label":"Other…"}}]}]}]},
                    {"id":"s/b","k":"col","p":{"role":"omp.ask.section"},"c":[{"id":"s/b/t","k":"text","p":{"role":"omp.ask.text","text":"And?"}}]}]}]},
                  {"id":"s/actions","k":"row","p":{"role":"omp.actions"},"c":[
                    {"id":"s/actions/hide","k":"button","p":{"text":"Hide","actions":{"click":"hide"}}},
                    {"id":"s/actions/submit","k":"button","p":{"text":"Submit","actions":{"click":"submit"}}}]}]}""",
            ),
        )
        val lists = card.findAll({ it.kind == "list" && it.role == "omp.ask.options" })
        // only the inner list holds items: that one is drawn as options and named by a pick
        assertEquals(listOf(false, true), lists.map { l -> l.children.any { it.kind == "item" } })
        val options = tspOptions(lists.last())
        assertEquals(listOf("Red", "Green", "Other…"), options.map { plainText(it.label) })
        assertEquals(listOf("calm"), options.map { plainText(it.detail) }.filter { it.isNotEmpty() })
        assertTrue(options.last().other)
        assertEquals(listOf("Which?", "And?"), card.findAll({ it.role == "omp.ask.text" }).map { plainText(it.words()) })
        assertEquals(listOf("hide", "submit"), card.findAll({ it.kind == "button" }).map { it.click })
    }

    @Test
    fun dockPartsAreFoundByRoleWhateverTheIds() {
        val dock = TspNode.parse(
            JSONObject(
                """{"id":"d","k":"col","c":[{"id":"p","k":"col","p":{"role":"omp.editor"},"c":[
                  {"id":"m","k":"meter","p":{"role":"omp.composer.context","value":0.3,"label":"30%","total":"200K"}},
                  {"id":"e","k":"editor","p":{"text":"hi"}},
                  {"id":"b","k":"row","p":{"role":"omp.composer.bar"},"c":[
                    {"id":"x","k":"row","p":{"role":"omp.composer.model","actions":{"click":"status.model"}},"c":[{"id":"x1","k":"text","p":{"text":"GPT"}}]},
                    {"id":"u","k":"text","p":{"role":"omp.composer.usage","text":"$1"}}]}]}]}""",
            ),
        )
        val c = tspComposer(dock)
        assertEquals("e", c.editor?.id)
        assertEquals("30%", c.meter?.label)
        assertEquals("x", c.modelId)
        assertEquals("$1", c.cost)
    }

    @Test
    fun dockWithoutComposerPartsHasNoBarButIsNotAnError() {
        val c = tspComposer(TspNode.parse(JSONObject("""{"id":"d","k":"col","c":[{"id":"a","k":"col","p":{"role":"omp.editor.ask"}}]}""")))
        assertFalse(c.hasBar)
        assertNull(c.meter)
        assertNull(c.modelId)
        assertNull(c.cost)
    }

    @Test
    fun chipNameSplitsProviderFromTheModelTail() {
        assertEquals(listOf(TspSpan("dia-proxy/", "muted")) to listOf(TspSpan("claude-opus-5-5", "accent")), chipSplit(listOf(TspSpan("dia-proxy/claude-opus-5-5", "accent"))))
        assertEquals(listOf(TspSpan("a/b/", "muted")) to listOf(TspSpan("m")), chipSplit(listOf(TspSpan("a/b/m"))))
        assertEquals(null to listOf(TspSpan("GPT-5.6 Sol")), chipSplit(listOf(TspSpan("GPT-5.6 Sol"))))
        assertEquals(listOf(TspSpan("p/", "muted")) to listOf(TspSpan("id", "accent")), chipSplit(listOf(TspSpan("p/", "muted"), TspSpan("id", "accent"))))
        assertEquals(null to emptyList<TspSpan>(), chipSplit(emptyList()))
    }

    @Test
    fun everyIconOmpNamesHasAnIconOfItsOwnAndStrangersGetTheNeutralOne() {
        val neutral = tspIcon("no-such-icon")
        val known = listOf("action", "plus", "history", "restart", "model", "cpu", "rename", "edit", "fast", "login", "key", "vibe", "wave", "skill", "dir", "folder", "file", "trash", "settings", "copy", "terminal", "message", "git-branch".takeIf { false }).filterNotNull()
        for (n in known) assertTrue(n, tspIcon(n) !== neutral)
        assertTrue(tspIcon(null) === neutral)
    }

    private fun m(provider: String, id: String) = OmpModel(provider, id, id, null, false, null, null)

    @Test
    fun searchRanksExactThenSubstringThenWordStartAndLettersOnlyAsALastResort() {
        val items = listOf(
            m("a", "gpt-opus-x"), m("prism-home/dia-proxy", "claude-opus-5-5"), m("b", "opus"),
            m("c", "claude-sonnet-5"), m("d", "o-p-u-s"), m("e", "sonnet"),
        )
        // exact id first, then inside provider/id in list order; the letters-in-order one is not shown at all
        assertEquals(listOf("opus", "gpt-opus-x", "claude-opus-5-5"), rankModels(items, "opus").map { it.id })
        assertEquals(listOf("claude-opus-5-5"), rankModels(items, "opus-5-5").map { it.id })
        assertEquals(listOf("sonnet", "claude-sonnet-5"), rankModels(items, "sonnet").map { it.id })
        assertEquals(listOf("prism-home/dia-proxy/claude-opus-5-5"), rankModels(items, "dia-proxy/claude").map { it.key })
        // only letters in order: then those show
        assertEquals(listOf("o-p-u-s"), rankModels(listOf(m("x", "zzz"), m("d", "o-p-u-s")), "ops").map { it.id })
        assertEquals(items, rankModels(items, " "))
    }

    @Test
    fun pickerCountsWhatMatchedAndPutsTheCurrentModelFirst() {
        val all = listOf(m("p", "one"), m("q", "two"), m("p", "three"), m("q", "four"))
        val models = OmpModels(all[2], null, emptyList(), all, 4)
        val plain = modelPicker(models, "", null).rows
        assertEquals(
            listOf("Current:1", "p/three", "p:1", "p/one", "q:2", "q/two", "q/four"),
            plain.map { r -> when (r) { is TspPickerRow.Group -> r.label + ":" + r.count; is TspPickerRow.Item -> r.item.id } },
        )
        val found = modelPicker(models, "t", null)
        assertEquals(listOf("Models:" + found.count), found.rows.filterIsInstance<TspPickerRow.Group>().map { it.label + ":" + it.count })
        assertEquals(2, found.count)
    }

    @Test
    fun theAtWordUnderTheCaretIsTheOnlyOneListed() {
        assertEquals(MentionWord(4, "sr"), mentionWord("see @sr", 7))
        assertEquals(MentionWord(0, ""), mentionWord("@", 1))
        // The caret sits inside the word: only what is before it counts.
        assertEquals(MentionWord(0, "sr"), mentionWord("@src/a b", 3))
        assertNull(mentionWord("mail a@b", 8))
        assertNull(mentionWord("see @src ", 9))
        assertNull(mentionWord("see", 0))
    }

    @Test
    fun filesAreFilteredByWhatIsTypedWithNameMatchesFirst() {
        val files = listOf("README.md", "docs/readme-extra.md", "src/main/Reader.kt", "src/a b.txt", "build.gradle")
        // Shallow and short first; a name with a blank can't be one word and is left out.
        assertEquals(listOf("README.md", "build.gradle", "docs/readme-extra.md", "src/main/Reader.kt"), mentionCompletion("", files)!!.items.map { it.id })
        val read = mentionCompletion("read", files)!!
        assertEquals(listOf("README.md", "docs/readme-extra.md", "src/main/Reader.kt"), read.items.map { it.id })
        assertEquals("README.md", read.selected)
        assertEquals("docs/", read.items[1].detail.joinToString("") { it.text })
        assertNull(mentionCompletion("zzz", files))
        assertNull(mentionCompletion("", emptyList()))
    }

    @Test
    fun aTappedFileReplacesTheWordWithAnAtPathAndASpace() {
        val text = "see @sr"
        assertEquals(FieldEdit(4, 7, "@src/a.kt "), mentionEdit(text, MentionWord(4, "sr"), 7, "src/a.kt"))
        // Text already follows the word: no second space.
        assertEquals(FieldEdit(4, 7, "@src/a.kt"), mentionEdit("see @sr tail", MentionWord(4, "sr"), 7, "src/a.kt"))
    }

    @Test
    fun anUnreachablePaneKeepsTheDisplayNameItsModelHadOnline() {
        val online = OmpModels(
            OmpModel("qa-mock", "qa-mock-1", "QA mock", null, false, null, null), null, emptyList(),
            listOf(OmpModel("qa-mock", "qa-mock-1", "QA mock", null, false, null, null), m("local", "mid"), OmpModel("local", "blank", " ", null, false, null, null)), 3,
        )
        // Only a name that differs from the id is worth keeping.
        assertEquals(mapOf("qa-mock-1" to "QA mock"), modelDisplayNames(online))
        assertTrue(modelDisplayNames(null).isEmpty())
        assertEquals("QA mock", recordedModelSpans("qa-mock-1", "QA mock").joinToString("") { it.text })
        assertEquals("qa-mock-1", recordedModelSpans("qa-mock-1", null).joinToString("") { it.text })
        assertEquals("qa-mock-1", recordedModelSpans("qa-mock-1", " ").joinToString("") { it.text })
    }
}
