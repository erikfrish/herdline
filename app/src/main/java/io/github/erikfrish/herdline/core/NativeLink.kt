package io.github.erikfrish.herdline.core

/**
 * The native calls a [Connection] makes. [Real] is the JNI [Native]; a test
 * fakes this to script the core's events and replies. The calls that block
 * on the host are the ones the [Connection] wraps in its IO dispatcher.
 */
internal interface NativeLink {
    fun connect(configJson: String): Long
    fun nextEvent(session: Long, timeoutMs: Int): String?
    fun takeFrame(session: Long): ByteArray?
    fun takeView(session: Long): String?
    fun disconnect(session: Long)
    fun checkLiveness(session: Long)
    fun answerAuthPrompt(session: Long, answersJson: String?)

    fun key(session: Long, pane: String?, keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean): Boolean
    fun chord(session: Long, pane: String?, codepoint: Int, metaState: Int)
    fun text(session: Long, pane: String?, text: String): Boolean
    fun paste(session: Long, pane: String?, text: String): Boolean
    fun touch(session: Long, pane: String, kind: Int, column: Int, row: Int, lines: Int)
    fun resize(session: Long, cols: Int, rows: Int, cellWidth: Int, cellHeight: Int)
    fun setVisible(session: Long, visible: Boolean)
    fun setTheme(session: Long, themeJson: String)
    fun selectionText(session: Long, startColumn: Int, startRow: Int, endColumn: Int, endRow: Int): String

    fun request(session: Long, method: String, paramsJson: String): String

    fun composerCheck(session: Long, pane: String, viewportJson: String?): String
    fun composerDeliver(session: Long, requestJson: String): String
    fun composerInstance(session: Long, pane: String): String
    fun composerHold(targetJson: String)
    fun composerUnlock(targetJson: String)
    fun composerSteer(session: Long, requestJson: String): String
    fun composerSteerEnter(session: Long, targetJson: String, receipt: String, viewportJson: String?): String
    fun composerSteerCancel(targetJson: String)

    fun transcript(session: Long, requestJson: String): String
    fun transcriptWatch(session: Long, requestJson: String, since: Long, waitMs: Long): String
    fun tspPoll(session: Long, pane: String, since: Long, waitMs: Long): String
    fun tspSend(session: Long, pane: String, messageJson: String): Boolean
    fun tspClose(session: Long, pane: String)
    fun ompControl(session: Long, request: String): String
    fun hostFiles(session: Long, request: String): String
    fun ingress(session: Long, requestJson: String): String
    fun agentLaunchers(session: Long): String
    fun startAgent(session: Long, requestJson: String): String
    fun restartAgent(session: Long, pane: String): String
    fun ompChatIntegration(session: Long, action: String): String
    fun claudeChatIntegration(session: Long, action: String): String
    fun geminiChatIntegration(session: Long, action: String): String
    fun undoHerdrConfig(session: Long, before: String, after: String): String
    fun probeBackends(session: Long): String
    fun hexStatus(session: Long): String
    fun hexUseModel(session: Long, model: String): String
    fun hexInstallModel(session: Long, model: String): String
    fun hexInstall(session: Long): String
    fun hexTranscribe(session: Long, wav: ByteArray): String
    fun runStart(session: Long, requestJson: String): Long
    fun runPoll(run: Long, since: Long, waitMs: Long): String
    fun runInput(run: Long, text: String)
    fun runStop(run: Long)
    fun runClose(run: Long)

    object Real : NativeLink {
        override fun connect(configJson: String) = Native.connect(configJson)
        override fun nextEvent(session: Long, timeoutMs: Int) = Native.nextEvent(session, timeoutMs)
        override fun takeFrame(session: Long) = Native.takeFrame(session)
        override fun takeView(session: Long) = Native.takeView(session)
        override fun disconnect(session: Long) = Native.disconnect(session)
        override fun checkLiveness(session: Long) = Native.checkLiveness(session)
        override fun answerAuthPrompt(session: Long, answersJson: String?) = Native.answerAuthPrompt(session, answersJson)

        override fun key(session: Long, pane: String?, keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean) =
            Native.key(session, pane, keyCode, metaState, unicode, repeat)
        override fun chord(session: Long, pane: String?, codepoint: Int, metaState: Int) =
            Native.chord(session, pane, codepoint, metaState)
        override fun text(session: Long, pane: String?, text: String) = Native.text(session, pane, text)
        override fun paste(session: Long, pane: String?, text: String) = Native.paste(session, pane, text)
        override fun touch(session: Long, pane: String, kind: Int, column: Int, row: Int, lines: Int) =
            Native.touch(session, pane, kind, column, row, lines)
        override fun resize(session: Long, cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) =
            Native.resize(session, cols, rows, cellWidth, cellHeight)
        override fun setVisible(session: Long, visible: Boolean) = Native.setVisible(session, visible)
        override fun setTheme(session: Long, themeJson: String) = Native.setTheme(session, themeJson)
        override fun selectionText(session: Long, startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) =
            Native.selectionText(session, startColumn, startRow, endColumn, endRow)

        override fun request(session: Long, method: String, paramsJson: String) = Native.request(session, method, paramsJson)

        override fun composerCheck(session: Long, pane: String, viewportJson: String?) =
            Native.composerCheck(session, pane, viewportJson)
        override fun composerDeliver(session: Long, requestJson: String) = Native.composerDeliver(session, requestJson)
        override fun composerInstance(session: Long, pane: String) = Native.composerInstance(session, pane)
        override fun composerHold(targetJson: String) = Native.composerHold(targetJson)
        override fun composerUnlock(targetJson: String) = Native.composerUnlock(targetJson)
        override fun composerSteer(session: Long, requestJson: String) = Native.composerSteer(session, requestJson)
        override fun composerSteerEnter(session: Long, targetJson: String, receipt: String, viewportJson: String?) =
            Native.composerSteerEnter(session, targetJson, receipt, viewportJson)
        override fun composerSteerCancel(targetJson: String) = Native.composerSteerCancel(targetJson)

        override fun transcript(session: Long, requestJson: String) = Native.transcript(session, requestJson)
        override fun transcriptWatch(session: Long, requestJson: String, since: Long, waitMs: Long) =
            Native.transcriptWatch(session, requestJson, since, waitMs)
        override fun tspPoll(session: Long, pane: String, since: Long, waitMs: Long) = Native.tspPoll(session, pane, since, waitMs)
        override fun tspSend(session: Long, pane: String, messageJson: String) = Native.tspSend(session, pane, messageJson)
        override fun tspClose(session: Long, pane: String) = Native.tspClose(session, pane)
        override fun ompControl(session: Long, request: String) = Native.ompControl(session, request)
        override fun hostFiles(session: Long, request: String) = Native.hostFiles(session, request)
        override fun ingress(session: Long, requestJson: String) = Native.ingress(session, requestJson)
        override fun agentLaunchers(session: Long) = Native.agentLaunchers(session)
        override fun startAgent(session: Long, requestJson: String) = Native.startAgent(session, requestJson)
        override fun restartAgent(session: Long, pane: String) = Native.restartAgent(session, pane)
        override fun ompChatIntegration(session: Long, action: String) = Native.ompChatIntegration(session, action)
        override fun claudeChatIntegration(session: Long, action: String) = Native.claudeChatIntegration(session, action)
        override fun geminiChatIntegration(session: Long, action: String) = Native.geminiChatIntegration(session, action)
        override fun undoHerdrConfig(session: Long, before: String, after: String) = Native.undoHerdrConfig(session, before, after)
        override fun probeBackends(session: Long) = Native.probeBackends(session)
        override fun hexStatus(session: Long) = Native.hexStatus(session)
        override fun hexUseModel(session: Long, model: String) = Native.hexUseModel(session, model)
        override fun hexInstallModel(session: Long, model: String) = Native.hexInstallModel(session, model)
        override fun hexInstall(session: Long) = Native.hexInstall(session)
        override fun hexTranscribe(session: Long, wav: ByteArray) = Native.hexTranscribe(session, wav)
        override fun runStart(session: Long, requestJson: String) = Native.runStart(session, requestJson)
        override fun runPoll(run: Long, since: Long, waitMs: Long) = Native.runPoll(run, since, waitMs)
        override fun runInput(run: Long, text: String) = Native.runInput(run, text)
        override fun runStop(run: Long) = Native.runStop(run)
        override fun runClose(run: Long) = Native.runClose(run)
    }
}
