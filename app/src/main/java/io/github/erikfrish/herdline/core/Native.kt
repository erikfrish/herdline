/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.core

/**
 * The Rust core (native/). Sessions are opaque IDs. Most calls are cheap;
 * [nextEvent] waits up to its timeout, and every call documented as blocking
 * (the host reads and writes: transcript, ingress, composer delivery and
 * steer, launcher discovery, attachments, TSP) waits on the host. None of
 * them may run on the main thread: [Connection] switches to its IO
 * dispatcher inside each such call, so its callers need not.
 */
object Native {
    init {
        System.loadLibrary("herdline")
        init()
    }

    private external fun init()

    /** A new Ed25519 identity, as OpenSSH private key text. */
    external fun generateKey(comment: String): String

    /** The `authorized_keys` line for a stored private key. */
    external fun publicKey(privateKey: String): String

    /**
     * Starts connecting with a route document (see `native/src/config.rs`);
     * progress arrives through [nextEvent]. The document holds secrets.
     */
    external fun connect(configJson: String): Long

    /**
     * Installs or updates Herdr on the route document's last host and returns
     * `{"exit_status": …, "output": …}`. Blocks for up to ten minutes; throws
     * when the host cannot be reached.
     */
    external fun setupHerdr(configJson: String): String

    /**
     * Puts back the Herdr config a `herdr_config` "changed" event reported,
     * given its `before` and `after` sums, and returns `{"result": …}`:
     * `restored`, `restored_not_reloaded`, `changed_since` or `no_backup`.
     * Blocks on the host; throws when it cannot be reached.
     */
    external fun undoHerdrConfig(session: Long, before: String, after: String): String

    /**
     * Starts [server] ("herdr-core" or "tern") on the route document's last
     * host and returns `{"exit_status": …, "output": …}`. Blocks up to a
     * minute; throws when the host cannot be reached.
     */
    external fun startServer(configJson: String, server: String): String

    /** `{"private": …, "info": {algorithm, fingerprint, comment, public}}`; throws when unreadable. */
    external fun importKey(text: String, passphrase: String?): String

    /** Certificate details as JSON; throws when it is not a certificate. */
    external fun certificateInfo(certificate: String, privateKey: String): String

    /** `{"entries": […], "skipped": […]}` from OpenSSH client configuration text. */
    external fun parseSshConfig(text: String): String

    /** The next event as JSON, or null after [timeoutMs] without one. */
    external fun nextEvent(id: Long, timeoutMs: Int): String?

    external fun takeFrame(id: Long): ByteArray?

    external fun takeView(id: Long): String?

    /** True when the key was sent; false leaves it to text input. */
    external fun key(id: Long, pane: String?, keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean): Boolean

    external fun chord(id: Long, pane: String?, codepoint: Int, metaState: Int)

    /** True when the text was queued for the pane; false when the core refused it (queue full, link not ready). */
    external fun text(id: Long, pane: String?, text: String): Boolean

    /** True when the paste was queued for the pane; false when the core refused it, as [text]. */
    external fun paste(id: Long, pane: String?, text: String): Boolean

    external fun touch(id: Long, pane: String, kind: Int, column: Int, row: Int, lines: Int)

    external fun resize(id: Long, cols: Int, rows: Int, cellWidth: Int, cellHeight: Int)

    /**
     * A terminal view is on screen (or no longer). A Tern connection reads
     * screens from the host only meanwhile and sends no frames otherwise; the
     * other backends stream and ignore it.
     */
    external fun setVisible(id: Long, visible: Boolean)

    /** Has the host prove the link alive within seconds; a dead one then ends as a disconnect. */
    external fun checkLiveness(id: Long)

    /**
     * Answers the sign-in's pending `auth_prompt`: a JSON array of strings, one per question, or null
     * to cancel. The text holds secrets.
     */
    external fun answerAuthPrompt(id: Long, answersJson: String?)

    /** Invokes an endpoint method; returns the request ID. */
    external fun request(id: Long, method: String, paramsJson: String): String

    /**
     * The host's installed agent launchers, as JSON `{"launchers": [{kind,label}]}`;
     * one read-only `command -v` probe over an SSH exec. Blocks: never call it
     * on the main thread.
     */
    external fun agentLaunchers(id: Long): String

    /** One explicit Herdr CLI start in a fenced fresh pane; blocks on the host. */
    external fun startAgent(id: Long, requestJson: String): String

    /**
     * Quits the OMP in [pane] and starts it again with its own command line (see
     * `herdr_core/restart.rs`); JSON `{outcome: ok}` or `{outcome: refused, reason}`.
     * Blocks on the host for up to about 30 seconds.
     */
    external fun restartAgent(id: Long, pane: String): String

    /**
     * The composer's checks for one pane, as JSON (see `composer.rs`), against
     * [viewportJson] (`viewportJson` in Viewport.kt), null when the view drew no frame.
     */
    external fun composerCheck(id: Long, pane: String, viewportJson: String?): String

    /**
     * Delivers composer text to the exact pane it names; returns the outcome as JSON.
     * May read the pane's agent instance on the host first: never call it on the main thread.
     */
    external fun composerDeliver(id: Long, requestJson: String): String

    /** The pane's OMP instance now, as JSON `{"instance": …}`; blocks on the host. */
    external fun composerInstance(id: Long, pane: String): String

    /** Holds a composer target (`{"node","session","pane"}`) until [composerUnlock]; process-wide. */
    external fun composerHold(targetJson: String)

    /** Releases a target held after an unconfirmed delivery. */
    external fun composerUnlock(targetJson: String)

    /**
     * A steer's first step: its paste alone, to the exact pane and agent
     * instance [requestJson] names; returns the outcome as JSON. Blocks on
     * the host: never call it on the main thread.
     */
    external fun composerSteer(id: Long, requestJson: String): String

    /**
     * A staged steer's one Enter, after its paste [receipt] was answered, with
     * the [viewportJson] captured at Enter (null: none drawn, refused); the
     * outcome as JSON. Blocks on the host: never call it on the main thread.
     */
    external fun composerSteerEnter(id: Long, targetJson: String, receipt: String, viewportJson: String?): String

    /** Ends the steer staged on a target without Enter; its paste stays in the pane. */
    external fun composerSteerCancel(targetJson: String)

    /** Reads a pane's agent transcript on the host; blocks, so never call it on the main thread. */
    external fun transcript(id: Long, requestJson: String): String

    /**
     * Waits up to [waitMs] for the session file of the instance [requestJson]
     * shows to change after revision [since], as JSON `{"rev","push"}`; with
     * `push` false nothing watches it and the caller polls. Blocks, so never
     * call it on the main thread.
     */
    external fun transcriptWatch(id: Long, requestJson: String, since: Long, waitMs: Long): String

    /**
     * The live view of an omp-native pane as JSON (`rev`, `available`, `dock`,
     * `layer`, `cards`, …): blocks up to [waitMs] for a revision after [since],
     * so never call it on the main thread. `{"rev":0,"available":false}` when
     * the pane has no omp-native host.
     */
    external fun tspPoll(id: Long, pane: String, since: Long, waitMs: Long): String

    /** Writes one TSP client message (`{"t":"ev",…}`, `{"t":"in",…}`) to the pane's host; false when there is no link. */
    external fun tspSend(id: Long, pane: String, messageJson: String): Boolean

    /** Drops the pane's TSP link: its Chat is gone. */
    external fun tspClose(id: Long, pane: String)

    /**
     * One control call to an ordinary OMP (`commands`, `models`, `set_model`, `set_thinking`,
     * `context`; see ingress/control.rs) as `{"ok":true,…}` or `{"ok":false,"reason"}`.
     * Blocks on the host: never call it on the main thread.
     */
    external fun ompControl(id: Long, request: String): String

    /**
     * The files under a host folder (`{"cwd":"/abs"}`), read-only and bounded, for `@` completion:
     * `{"ok":true,"files":[…],"truncated":false}` or `{"ok":false,"reason"}`.
     * Blocks on the host: never call it on the main thread.
     */
    external fun hostFiles(id: Long, request: String): String

    /**
     * One call to an OMP instance's ingress endpoint (send, status, state or
     * withdraw; see core/Ingress.kt); blocks on the host, so never call it
     * on the main thread.
     */
    external fun ingress(id: Long, requestJson: String): String

    /**
     * `status`, `install` or `uninstall` of the Chat integration in the
     * host's OMP extension discovery (see core/OmpChatIntegration.kt); one
     * JSON line. Blocks on the host, so never call it on the main thread.
     */
    external fun ompChatIntegration(id: Long, action: String): String

    /**
     * `status`, `install` or `uninstall` of the Herdline hook in the host's
     * Claude Code settings (`~/.claude/settings.json`); one JSON line with
     * `state` absent, installed, outdated, disabled or error. Blocks on the host.
     */
    external fun claudeChatIntegration(id: Long, action: String): String

    /**
     * `status`, `install` or `uninstall` of Herdline's Gemini launcher and session hook on the
     * host (`~/.herdline/gemini`, `~/.local/bin/gemini`, `~/.gemini/settings.json`); one JSON line
     * with the same shape as [claudeChatIntegration]. Blocks on the host.
     */
    external fun geminiChatIntegration(id: Long, action: String): String

    /**
     * Opens one attachment upload over an SSH exec with stdin into the
     * host's private staging directory (see docs/attachments.md). Answers
     * `{"outcome":"open","upload":N}` or a refusal; blocks.
     */
    external fun attachmentBegin(id: Long, requestJson: String): String

    /** Streams [length] bytes of [bytes] to upload [upload]; blocks for backpressure, throws once it failed. */
    external fun attachmentWrite(upload: Long, bytes: ByteArray, length: Int)

    /** Ends upload [upload]: the host checks size and [sha256]. Answers staged or a refusal; blocks. */
    external fun attachmentFinish(upload: Long, sha256: String): String

    /** Abandons upload [upload]; the host removes its directory. Idempotent, never blocks. */
    external fun attachmentCancel(upload: Long)

    /** Removes a staged attachment's directory on the host; blocks. */
    external fun attachmentDiscard(id: Long, attachmentJson: String)

    /** Hex dictation on the host: its install state, version and models, as JSON; blocks. */
    /** Probes which supported backends are installed or running on this host. Blocks. */
    external fun probeBackends(id: Long): String

    external fun hexStatus(id: Long): String

    /** Switches the host's Hex to an installed [model]; blocks. */
    external fun hexUseModel(id: Long, model: String): String

    /** Downloads [model] on the host and selects it; blocks. */
    external fun hexInstallModel(id: Long, model: String): String

    /** Installs Hex on the host; blocks. */
    external fun hexInstall(id: Long): String

    /** Transcribes a 16 kHz mono 16-bit [wav] with the host's Hex; blocks. */
    external fun hexTranscribe(id: Long, wav: ByteArray): String

    /**
     * Runs `{"command", "cwd", "cols"}` on the host in a terminal of its own, outside every backend's tabs, and
     * answers its run ID; it ends with the link. Blocks; throws when the host did not take it.
     */
    external fun runStart(id: Long, requestJson: String): Long

    /** The run's output (`rev`, `text`, `mid_line`, `ended`, `exit`) once past [since], or after [waitMs]; blocks. */
    external fun runPoll(run: Long, since: Long, waitMs: Long): String

    /** Types [text] into the run's terminal; blocks, and throws once the command ended. */
    external fun runInput(run: Long, text: String)

    /** Ends the run's command; its output stays readable. */
    external fun runStop(run: Long)

    /** Ends the run and forgets it. */
    external fun runClose(run: Long)

    external fun setTheme(id: Long, themeJson: String)

    external fun selectionText(id: Long, startColumn: Int, startRow: Int, endColumn: Int, endRow: Int): String

    external fun disconnect(id: Long)

    const val TOUCH_TAP = 0
    const val TOUCH_SCROLL_UP = 1
    const val TOUCH_SCROLL_DOWN = 2
}
