package io.github.erikfrish.herdline.core.tsp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mappings from the real omp 19.4.1 documents the capture host sent (src/test/resources/tsp). */
class TspModelTest {
    private fun json(name: String) = JSONObject(javaClass.getResource("/tsp/$name.json")!!.readText())
    private fun node(name: String) = TspNode.parse(json(name))

    private fun layerOf(vararg kids: JSONObject) = JSONObject().put("id", "layer").put("k", "col").put("c", JSONArray(kids.toList()))

    @Test
    fun pollAnswerParsesIntoNodes() {
        val answer = JSONObject()
            .put("rev", 7).put("available", true).put("open", true).put("surface", "s:1").put("status", "state=idle").put("title", "omp")
            .put("dock", json("dock")).put("layer", layerOf(json("picker-model"), json("autocomplete-slash")))
            .put("cards", JSONArray().put(json("ask-card"))).put("focus", "main/6/x")
        val view = TspView.parse(answer.toString())
        assertTrue(view.available)
        assertEquals(7L, view.rev)
        assertEquals("s:1", view.surface)
        assertNull(view.exited)
        assertNull(view.error)
        assertEquals("dock", view.dock?.id)
        assertEquals(listOf("main/6"), view.cards.map { it.id })
        assertEquals("main/6/x", view.focus)
        assertEquals(2, view.layer?.children?.size)
    }

    @Test
    fun unavailablePaneAnswersNothing() {
        val view = TspView.parse("""{"rev":0,"available":false}""")
        assertFalse(view.available)
        assertNull(view.dock)
        assertTrue(view.cards.isEmpty())
    }

    @Test
    fun spanTokensMapToToneAndWeight() {
        assertEquals(TspStyle(tone = TspTone.Muted), spanStyle("muted"))
        assertEquals(TspStyle(tone = TspTone.Accent, bold = true), spanStyle("accent strong"))
        assertEquals(TspStyle(tone = TspTone.Error, strike = true), spanStyle("del"))
        assertEquals(TspStyle(mono = true, code = true), spanStyle("code"))
        assertTrue(spanStyle("hide").hidden)
        assertTrue(spanStyle("mark").mark)
        // omp's own theme tokens by what their names mean
        assertEquals(TspTone.Accent, spanStyle("statusLineModel").tone)
        assertEquals(TspTone.Warning, spanStyle("statusLineGitDirty").tone)
        assertEquals(TspTone.Muted, spanStyle("statusLineCost").tone)
        assertEquals(TspStyle(tone = TspTone.Muted, italic = true), spanStyle("thinkingText"))
        assertEquals(TspStyle(), spanStyle("somethingElse"))
        assertEquals(TspStyle(), spanStyle(null))
    }

    @Test
    fun searchHitsBecomeMarkedSpans() {
        assertEquals(listOf(TspSpan("gpt"), TspSpan("-6", "mark")), highlighted("gpt-6", listOf(3..4)))
        assertEquals(listOf(TspSpan("ab", "mark"), TspSpan("cd")), highlighted("abcd", listOf(0..1)))
        assertEquals(listOf(TspSpan("abc")), highlighted("abc", emptyList()))
    }

    @Test
    fun queueKeepsMessageOrderAndTargetsTheWithdrawActionAtItsRow() {
        val dock = TspNode.parse(JSONObject("""{"id":"dock","k":"col","c":[
            {"id":"q","k":"col","p":{"role":"omp.queue"},"c":[
                {"id":"steer","k":"row","p":{"role":"omp.queue.item","tone":"accent","actions":{"click":{"id":"withdraw"}}},"c":[
                    {"k":"icon","p":{"name":"send"}}, {"k":"text","p":{"spans":[{"t":"Check "},{"t":"logs"}]}},
                    {"k":"row","c":[{"k":"text","p":{"text":"Edit"}}]}]},
                {"id":"gone","k":"row","p":{"role":"omp.queue.item","hidden":true},"c":[{"k":"text","p":{"text":"Old"}}]},
                {"id":"next","k":"row","p":{"role":"omp.queue.item"},"c":[{"k":"text","p":{"text":"Report"}}]}
            ]}
        ]}"""))
        assertEquals(listOf(
            TspQueueItem("steer", "Check logs", TspTone.Accent, "withdraw"),
            TspQueueItem("next", "Report", null, null),
        ), tspQueueItems(dock))
        assertEquals(listOf("Check logs", "Report"), tspQueued(dock))
    }

    @Test
    fun dockExtrasKeepVisibleRewindAndAskWithoutRepeatingComposer() {
        val dock = json("dock")
        dock.getJSONArray("c")
            .put(JSONObject("""{"k":"row","p":{"role":"omp.rewind.bar"}}"""))
            .put(JSONObject("""{"k":"col","p":{"role":"omp.editor"}}"""))
            .put(JSONObject("""{"k":"row","p":{"role":"omp.composer.bar"}}"""))
            .put(JSONObject("""{"k":"col","p":{"role":"omp.queue"}}"""))
            .put(JSONObject("""{"k":"card","p":{"role":"omp.ask","hidden":true}}"""))
            .put(JSONObject("""{"k":"col","p":{"role":"omp.editor.ask"}}"""))
        assertEquals(listOf("omp.rewind.bar", "omp.editor.ask"), tspDockExtras(TspNode.parse(dock)).map { it.role })
    }

    @Test
    fun composerBarGivesMeterModelRateAndCost() {
        val c = tspComposer(node("dock"))
        assertEquals("dock/composer/0/line/input", c.editor?.id)
        assertEquals("/mo", c.editor?.str("text"))
        val meter = c.meter!!
        assertEquals("dock/composer/0/context", meter.id)
        assertEquals("24%", meter.label)
        assertEquals("1M", meter.total)
        assertEquals(0.24f, meter.value, 1e-6f)
        assertNull(meter.tone)
        assertEquals("status.context", meter.action)
        assertEquals("dock/composer/0/bar/model", c.modelId)
        assertEquals("status.model", c.modelClick)
        assertEquals("QA mock", plainText(c.modelName))
        assertEquals("statusLineModel", c.modelName.single().style)
        assertEquals("high", c.effort?.str("level"))
        assertEquals("thinking.cycle", c.effort?.click)
        assertEquals("95.7 tok/s", c.rate)
        assertEquals("$2.91", c.cost)
        assertEquals("status.cost", c.costClick)
        assertTrue(c.hasBar)
    }

    @Test
    fun meterTurnsWarningAndErrorAtItsThresholds() {
        fun meter(v: Double) = tspComposer(
            JSONObject().put("id", "dock").put("k", "col").put(
                "c",
                JSONArray().put(
                    JSONObject().put("id", "m").put("k", "meter").put(
                        "p", JSONObject().put("role", "omp.composer.context").put("value", v).put("thresholds", JSONObject().put("warn", 0.5).put("bad", 0.9)),
                    ),
                ),
            ).let { TspNode.parse(it) },
        ).meter!!
        assertNull(meter(0.49).tone)
        assertEquals(TspTone.Warning, meter(0.5).tone)
        assertEquals(TspTone.Error, meter(0.95).tone)
    }

    @Test
    fun emptyDockHasNoBar() {
        val c = tspComposer(null)
        assertFalse(c.hasBar)
        assertNull(c.meter)
        assertNull(c.editor)
    }

    @Test
    fun layerSortsCompletionPickerAndOverlay() {
        val layer = tspLayer(TspNode.parse(layerOf(json("autocomplete-slash"), json("picker-model"), json("report"))))
        assertEquals("omp.autocomplete", layer.completion?.role)
        assertEquals("picker", layer.picker?.kind)
        assertEquals("omp.overlay.report", layer.overlay?.role)
        // a mention picker is a completion, not a sheet
        val mention = tspLayer(TspNode.parse(layerOf(json("mention-picker"))))
        assertEquals("omp.mention-picker", mention.completion?.role)
        assertNull(mention.picker)
        assertNull(tspLayer(null).picker)
    }

    @Test
    fun slashCompletionListsItsItems() {
        val completion = tspCompletion(node("autocomplete-slash"))!!
        assertEquals("dock/composer/0/^complete/0/list", completion.listId)
        assertEquals(5, completion.items.size)
        assertEquals("exit", plainText(completion.items[0].label))
        assertEquals("Exit the application", plainText(completion.items[0].detail))
        assertEquals("history", completion.items[2].icon)
        assertEquals("prism-home/dia-proxy/claude-opus-5-5", completion.items[1].hint)
        assertEquals(completion.items[0].id, completion.selected)
    }

    @Test
    fun mentionPickerCompletionSelectsOnThePickerNode() {
        val completion = tspCompletion(node("mention-picker"))!!
        assertEquals("dock/composer/0/^complete", completion.listId)
        assertEquals(5, completion.items.size)
        assertEquals("file:__pycache__/", completion.items[0].id)
        assertEquals("__pycache__/", plainText(completion.items[0].label))
        assertEquals("dir", completion.items[0].hint)
        assertEquals("folder", completion.items[0].icon)
        assertTrue(completion.items[0].mono)
    }

    @Test
    fun modelPickerRowsGroupsAndFacts() {
        val picker = tspPicker(node("picker-model"))
        assertEquals("layer/0", picker.id)
        assertEquals("Search, @ for roles…", picker.placeholder)
        assertEquals("", picker.query)
        assertEquals(108, picker.total)
        assertEquals("all", picker.scope)
        assertEquals(listOf("commandcode", "qa-mock"), picker.scopes.map { it.label })
        assertEquals(TspMark("Co", "commandcode"), picker.scopes[0].mark)
        // one column kept on a phone: the highest priority one
        assertEquals(listOf("Int"), picker.columns.map { it.head })
        assertEquals(listOf("Task / Main"), picker.actions.map { it.label })
        val groups = picker.rows.filterIsInstance<TspPickerRow.Group>()
        assertEquals("Recent", groups.first().label)
        assertEquals(2, groups.first().count)
        val items = picker.rows.filterIsInstance<TspPickerRow.Item>().map { it.item }
        assertEquals(items.size, picker.count)
        val haiku = items.first { it.id == "commandcode/claude-haiku-5-5" }
        assertEquals("37", haiku.facts.single()?.text)
        assertEquals(listOf("smol", "tiny", "memory", "widget", "judge"), haiku.chips.map { it.text })
        assertEquals("commandcode/", haiku.prefix)
        assertTrue(haiku.mono)
        val qa = items.first { it.id == "qa-mock/qa-mock-1" }
        assertTrue(qa.current)
        assertTrue(qa.selected)
        assertEquals(listOf(TspBadge("free", TspTone.Success)), qa.badges)
        assertNull(qa.facts.single())
        assertEquals("qa-mock/", qa.prefix)
    }

    @Test
    fun providerPrefixKeepsSlashedModelNames() {
        val items = tspPicker(node("picker-model")).rows.filterIsInstance<TspPickerRow.Item>().map { it.item }
        val qwen = items.first { it.id == "commandcode/Qwen/Qwen3.8-Max-0902" }
        assertEquals("commandcode/", qwen.prefix)
        assertEquals("Qwen/Qwen3.8-Max-0902", plainText(qwen.label))
    }

    @Test
    fun searchHitsMarkTheMatchingLetters() {
        val items = tspPicker(node("picker-model")).rows.filterIsInstance<TspPickerRow.Item>().map { it.item }
        val sol = items.first { it.id == "commandcode/gpt-5.6-sol" }
        assertEquals(listOf(TspSpan("gpt", "mark"), TspSpan("-5.6-sol")), sol.label)
    }

    @Test
    fun pickerWithoutSearchOrItemsSaysItIsEmpty() {
        val p = tspPicker(TspNode.parse(JSONObject("""{"id":"p","k":"picker","p":{"noun":"sessions","query":"zz"}}""")))
        assertEquals("No sessions match “zz”", p.empty)
        assertEquals(0, p.count)
        val none = tspPicker(TspNode.parse(JSONObject("""{"id":"p","k":"picker","p":{"noun":"sessions","query":null,"message":"Loading…","state":"loading"}}""")))
        assertNull(none.query)
        assertEquals("Loading…", none.empty)
        assertTrue(none.loading)
    }

    @Test
    fun factNumbersAndAges() {
        assertEquals("1.1M", factNumber(1_050_000.0))
        assertEquals("12M", factNumber(12_000_000.0))
        assertEquals("200K", factNumber(200_000.0))
        assertEquals("7", factNumber(7.0))
        assertEquals("59s", agoText(59_999.0))
        assertEquals("2m", agoText(150_000.0))
        assertEquals("3h", agoText(3 * 3600_000.0))
        assertEquals("2d", agoText(2 * 86400_000.0))
    }

    @Test
    fun markColoursAreSeededByProvider() {
        assertEquals(markSlot("commandcode", 6), markSlot("commandcode", 6))
        assertTrue(markSlot("qa-mock", 6) in 0 until 6)
        // the sheets' own seed: 7, h = h*31 + code
        var h = 7L
        for (ch in "ab") h = (h * 31 + ch.code) and 0xFFFFFFFFL
        assertEquals((h % 6).toInt(), markSlot("ab", 6))
    }

    @Test
    fun askOptionsKeepToneSelectionAndOther() {
        val card = node("ask-card")
        val list = card.find { it.kind == "list" && it.role == "omp.ask.options" }!!
        val options = tspOptions(list)
        assertEquals(listOf("Red — warm", "Green", "Blue", "Other…"), options.map { plainText(it.label) })
        assertEquals(listOf(false, true, false, false), options.map { it.selected })
        assertEquals(listOf(false, true, false, false), options.map { it.accent })
        assertEquals(listOf(false, false, false, true), options.map { it.other })
        assertEquals("main/6/body/g0/q0/f0", list.id)
    }

    @Test
    fun askCardButtonsCarryTheirActions() {
        val card = node("ask-card")
        val buttons = card.findAll({ it.kind == "button" })
        assertEquals(listOf("Cancel", "Note", "Submit"), buttons.map { it.str("text") })
        assertEquals(listOf("cancel", "note", "submit"), buttons.map { it.click })
        assertEquals("primary", buttons.last().str("variant"))
        assertEquals("Which colour do you prefer?", plainText(card.find { it.role == "omp.ask.legend" }!!.words()))
    }

    @Test
    fun reportOverlayClosesWithItsCloseButton() {
        val report = node("report")
        assertEquals("layer/report/0/actions/close" to "close", tspDismissAction(report))
        assertEquals("Context", plainText(report.text("head")).substringBefore(" ·"))
        // no close button: Escape does it
        assertNull(tspDismissAction(TspNode.parse(JSONObject("""{"id":"o","k":"overlay","p":{}}"""))))
    }

    @Test
    fun noticesCollectToastsOnce() {
        val toast = JSONObject().put("id", "t1").put("k", "toast").put("p", JSONObject().put("text", "Session-only model").put("sub", "Alt+M"))
        val view = TspView.parse(JSONObject().put("rev", 1).put("available", true).put("layer", layerOf(toast)).put("dock", json("dock")).toString())
        assertEquals(listOf("t1" to "Session-only model · Alt+M"), tspNotices(view))
    }

    @Test
    fun unknownKindsFallBackToTheirText() {
        val n = TspNode.parse(
            JSONObject(
                """{"id":"x","k":"chart","p":{"title":"Frontier"},"c":[{"id":"x/1","k":"mystery","p":{"spans":[{"t":"a","s":"muted"},{"t":"b"}]}},{"id":"x/2","k":"text","p":{"text":"hidden","hidden":true}}]}""",
            ),
        )
        assertEquals("Frontier\nab", tspFallbackText(n))
    }

    @Test
    fun rateAndEffortRead() {
        assertEquals("95.7 tok/s", rateText(95.66, "tok/s"))
        assertEquals("120 tok/s", rateText(119.6, "tok/s"))
        assertEquals("◒", effortGlyph("high"))
        assertEquals("⦸", effortGlyph("off"))
        assertEquals("○", effortGlyph("minimal"))
        assertEquals("◌", effortGlyph("auto"))
    }

    // ─── events ───────────────────────────────────────────────────────────────

    @Test
    fun actionEventsSplitNameAndValue() {
        val plain = JSONObject(TspEvents.action("dock/composer/0/bar/model", "status.model", "s:1"))
        assertEquals("ev", plain.getString("t"))
        val ev = plain.getJSONObject("ev")
        assertEquals("action", ev.getString("ev"))
        assertEquals("status.model", ev.getString("act"))
        assertEquals("s:1", ev.getString("sf"))
        assertFalse(ev.has("value"))
        val valued = JSONObject(TspEvents.action("n", "scope=provider:x")).getJSONObject("ev")
        assertEquals("scope", valued.getString("act"))
        assertEquals("provider:x", valued.getString("value"))
        assertFalse(valued.has("sf"))
        val scope = JSONObject(TspEvents.actionValue("layer/0", "scope", "all")).getJSONObject("ev")
        assertEquals("all", scope.getString("value"))
    }

    @Test
    fun selectAndActivateNameTheListAndItem() {
        val s = JSONObject(TspEvents.select("list", "item")).getJSONObject("ev")
        assertEquals("select", s.getString("ev"))
        assertEquals("list", s.getString("id"))
        assertEquals("item", s.getString("item"))
        assertEquals("activate", JSONObject(TspEvents.activate("list", "item")).getJSONObject("ev").getString("ev"))
    }

    @Test
    fun editReplacesTheWholeText() {
        val ev = JSONObject(TspEvents.replace("ed", 3, "/mod", 4, "s:1")).getJSONObject("ev")
        assertEquals("edit", ev.getString("ev"))
        assertEquals(0, ev.getInt("from"))
        assertEquals(3, ev.getInt("to"))
        assertEquals(3, ev.getInt("len"))
        assertEquals("/mod", ev.getString("text"))
        assertEquals(4, ev.getInt("cursor"))
        // a caret past the end is held to it
        assertEquals(2, JSONObject(TspEvents.replace("ed", 0, "ab", 9)).getJSONObject("ev").getInt("cursor"))
    }

    @Test
    fun keysGoToOmpsTerminal() {
        val m = JSONObject(TspEvents.keys(TspEvents.ESCAPE))
        assertEquals("in", m.getString("t"))
        assertEquals("\u001b", m.getString("data"))
    }

    @Test
    fun searchKeysAppendOrEraseBackToTheSharedStart() {
        assertEquals("a", TspEvents.searchKeys("", "a"))
        assertEquals("b", TspEvents.searchKeys("qa", "qab"))
        assertEquals("\u007f\u007f", TspEvents.searchKeys("qa", ""))
        assertEquals("\u007fxyz", TspEvents.searchKeys("qab", "qaxyz"))
        assertEquals("\u007f\u007fc", TspEvents.searchKeys("qab", "qc"))
        // an emoji is one key to erase
        assertEquals("\u007f", TspEvents.searchKeys("a😀", "a"))
        assertEquals("", TspEvents.searchKeys("same", "same"))
    }
}
