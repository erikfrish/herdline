package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.RunOutput
import io.github.erikfrish.herdline.core.ShellRun
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.RUN_SILENT_MS
import io.github.erikfrish.herdline.ui.chat.RunCommands
import io.github.erikfrish.herdline.ui.chat.runAsksFirst
import io.github.erikfrish.herdline.ui.chat.shellCommand
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.glass.GlassAlertDialog
import io.github.erikfrish.herdline.ui.glass.GlassField
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The chat's gutters and the paddings of a block and its output, both sides. */
private const val OUTPUT_INSET_DP = 72

/** A monospace glyph's width to its size. */
private const val GLYPH = 0.6f

/** A line that waits for a yes, a no or a choice. */
private val QUESTION = Regex(""".*(\?|[\[(][yY](es)?/[nN]o?[\])]\s*[:?]?)""")

/** The whole line must be the prompt, so output that only mentions a password is none. */
private val PASSWORD_PROMPT = Regex(
    """(\[sudo[^\]]*\].*|doas \(.*\) password|(\(\S+@\S+\) |\S+@\S+'s )?password( for .*)?|enter (password|passphrase).*|пароль( для .*)?|密码)\s*[:：]""",
    RegexOption.IGNORE_CASE,
)

/** What names the run of [code]: its first line that is a command. */
internal fun runTitle(code: String): String =
    code.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: code.trim().lineSequence().first()

/** The password prompt [output]'s command waits at, or null. */
internal fun passwordPrompt(output: RunOutput): String? =
    output.text.substringAfterLast('\n').trim().takeIf { !output.ended && output.midLine && PASSWORD_PROMPT.matches(it) }

/** The question [output]'s command waits at, or null: its last line, with the cursor still on it. */
internal fun runQuestion(output: RunOutput): String? =
    output.text.substringAfterLast('\n').trim().takeIf { !output.ended && output.midLine && QUESTION.matches(it) }

/**
 * Run for the shell blocks of the chat in [pane], starting nothing while not [ready], with the questions it brings
 * up over the chat. [onFailed] tells why the host took no command.
 */
@Composable
internal fun rememberRunCommands(connection: Connection, pane: String?, ready: Boolean, palette: List<Long>, onFailed: (HostError) -> Unit): RunCommands? {
    val scope = rememberCoroutineScope()
    val held by connection.runs.held.collectAsState()
    val failed by rememberUpdatedState(onFailed)
    var ask by remember(connection) { mutableStateOf<Pair<String, String>?>(null) }
    var answering by remember(connection) { mutableStateOf<ShellRun?>(null) }
    val width = (LocalConfiguration.current.screenWidthDp - OUTPUT_INSET_DP).coerceAtLeast(0)
    val cols = with(LocalDensity.current) { (width.dp.toPx() / (ChatType.toolOutput.fontSize.toPx() * GLYPH)).toInt() }.coerceIn(20, 200)

    fun start(command: String, code: String) {
        if (pane == null) return
        val cwd = connection.view.value?.panes?.firstOrNull { it.id == pane }?.cwd?.takeIf { it.startsWith("/") }
        // Undispatched: the block shows its run in the very frame of the tap.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.runs.start(pane, command, runTitle(code), cwd, cols).onFailure { failed(it.hostError) }
        }
    }

    ask?.let { (command, code) ->
        ConfirmDialog(
            title = stringResource(R.string.run_confirm_title),
            text = code.trim().let { if (it.length > 600) it.take(600) + "…" else it },
            confirm = stringResource(R.string.chat_run),
            onConfirm = { ask = null; start(command, code) },
            onDismiss = { ask = null },
        )
    }
    if (pane == null) return null
    val mine = remember(held, pane) { held.filter { it.pane == pane } }
    mine.forEach { run ->
        key(run) {
            RunAnswer(run, asked = answering === run, onAsk = { answering = run }, onDismiss = { if (answering === run) answering = null }) { line ->
                answering = null
                scope.launch { connection.runs.enter(run, line).onFailure { failed(it.hostError) } }
            }
        }
    }
    return remember(connection, pane, mine, cols, ready, palette) {
        RunCommands(
            runs = mine.associateBy { it.command },
            palette = palette,
            run = if (!ready) null else { language, code ->
                val command = shellCommand(language, code)
                when {
                    command == null -> Unit
                    runAsksFirst(code) -> ask = command to code
                    else -> start(command, code)
                }
            },
            answer = { answering = it },
            stop = connection.runs::stop,
            close = connection.runs::close,
        )
    }
}

/**
 * The window that takes one line for [run]: it comes up by itself when the command asks for a password or a yes or
 * no, and on Reply ([asked]). Put away, it stays away until the command asks anew.
 */
@Composable
private fun RunAnswer(run: ShellRun, asked: Boolean, onAsk: () -> Unit, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    val output by run.output.collectAsState()
    val password = passwordPrompt(output)
    val question = runQuestion(output)
    val ask by rememberUpdatedState(onAsk)
    LaunchedEffect(output.rev) {
        if (password == null && question == null) return@LaunchedEffect
        // A question may be the middle of a line still being printed.
        if (password == null) delay(RUN_SILENT_MS)
        ask()
    }
    LaunchedEffect(output.ended) { if (output.ended) onDismiss() }
    if (!asked || output.ended) return
    // A new prompt gets a new, empty field: what was typed for the last one is dropped.
    key(password != null, if (password != null) output.rev else 0) {
        var typed by remember { mutableStateOf("") }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        // An empty answer takes a question's default; an empty password is a slip.
        val ready = password == null || typed.isNotEmpty()
        GlassAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(run.title, style = ChatType.toolName, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    (password ?: question)?.let { Text(it.trimEnd(':', '：', ' '), Modifier.testTag("run:question")) }
                    GlassField(
                        typed, { typed = it },
                        label = { Text(stringResource(if (password != null) R.string.run_password else R.string.run_answer)) },
                        supportingText = if (password != null) ({ Text(stringResource(R.string.run_password_note)) }) else null,
                        singleLine = true,
                        visualTransformation = if (password != null) PasswordVisualTransformation() else VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (password != null) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Send, autoCorrectEnabled = false,
                        ),
                        keyboardActions = KeyboardActions(onSend = { if (ready) onSend(typed) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag(if (password != null) "run:password" else "run:answer"),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { onSend(typed) }, enabled = ready, modifier = Modifier.testTag("run:send")) { Text(stringResource(R.string.run_send)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
