package io.github.erikfrish.herdline.core

/** A [NativeLink] whose calls do nothing and answer nothing, for a test to override what it scripts. */
internal open class FakeNativeLink : NativeLink {
    override fun connect(configJson: String): Long = 7
    override fun nextEvent(session: Long, timeoutMs: Int): String? = null
    override fun takeFrame(session: Long): ByteArray? = null
    override fun takeView(session: Long): String? = null
    override fun disconnect(session: Long) {}
    override fun checkLiveness(session: Long) {}
    override fun answerAuthPrompt(session: Long, answersJson: String?) {}
    override fun key(session: Long, pane: String?, keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean) = false
    override fun chord(session: Long, pane: String?, codepoint: Int, metaState: Int) {}
    override fun text(session: Long, pane: String?, text: String) = true
    override fun paste(session: Long, pane: String?, text: String) = true
    override fun touch(session: Long, pane: String, kind: Int, column: Int, row: Int, lines: Int) {}
    override fun resize(session: Long, cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {}
    override fun setVisible(session: Long, visible: Boolean) {}
    override fun setTheme(session: Long, themeJson: String) {}
    override fun selectionText(session: Long, startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) = ""
    override fun request(session: Long, method: String, paramsJson: String) = "r1"
    override fun composerCheck(session: Long, pane: String, viewportJson: String?) = "{}"
    override fun composerDeliver(session: Long, requestJson: String) = "{}"
    override fun composerInstance(session: Long, pane: String) = "{}"
    override fun composerHold(targetJson: String) {}
    override fun composerUnlock(targetJson: String) {}
    override fun composerSteer(session: Long, requestJson: String) = "{}"
    override fun composerSteerEnter(session: Long, targetJson: String, receipt: String, viewportJson: String?) = "{}"
    override fun composerSteerCancel(targetJson: String) {}
    override fun transcript(session: Long, requestJson: String) = "{}"
    override fun transcriptWatch(session: Long, requestJson: String, since: Long, waitMs: Long) = """{"rev":$since,"push":false}"""
    override fun tspPoll(session: Long, pane: String, since: Long, waitMs: Long) = "{}"
    override fun tspSend(session: Long, pane: String, messageJson: String) = false
    override fun tspClose(session: Long, pane: String) {}
    override fun ompControl(session: Long, request: String) = "{}"
    override fun hostFiles(session: Long, request: String) = """{"ok":true,"files":[],"truncated":false}"""
    override fun ingress(session: Long, requestJson: String) = "{}"
    override fun agentLaunchers(session: Long) = "{}"
    override fun startAgent(session: Long, requestJson: String) = "{}"
    override fun restartAgent(session: Long, pane: String) = "{}"
    override fun ompChatIntegration(session: Long, action: String) = "{}"
    override fun claudeChatIntegration(session: Long, action: String) = "{}"
    override fun geminiChatIntegration(session: Long, action: String) = "{}"
    override fun undoHerdrConfig(session: Long, before: String, after: String) = "{}"
    override fun probeBackends(session: Long) = """{"backends":[]}"""
    override fun hexStatus(session: Long) = "{}"
    override fun hexUseModel(session: Long, model: String) = "{}"
    override fun hexInstallModel(session: Long, model: String) = "{}"
    override fun hexInstall(session: Long) = "{}"
    override fun hexTranscribe(session: Long, wav: ByteArray) = "{}"
    override fun runStart(session: Long, requestJson: String) = 1L
    override fun runPoll(run: Long, since: Long, waitMs: Long) = """{"rev":1,"text":"","mid_line":false,"ended":true,"exit":0}"""
    override fun runInput(run: Long, text: String) {}
    override fun runStop(run: Long) {}
    override fun runClose(run: Long) {}
}
