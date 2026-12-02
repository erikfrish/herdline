package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.core.AskDialog
import io.github.erikfrish.herdline.core.AskDraft
import io.github.erikfrish.herdline.core.AskQuestion
import io.github.erikfrish.herdline.core.AskRefusal
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.AgentChoiceRow
import io.github.erikfrish.herdline.ui.components.ChoiceColors
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import io.github.erikfrish.herdline.core.OmpAsk
import io.github.erikfrish.herdline.core.OmpControl
import kotlinx.coroutines.launch

/** An `ask` of an ordinary OMP as the omp-native card draws it: questions with radio or check rows, a text field, Submit. */
@Composable
fun OmpAskCard(dialog: AskDialog, control: OmpControl, c: TspColors, modifier: Modifier = Modifier) {
    val drafts = remember(dialog.id) { mutableStateMapOf<String, AskDraft>() }
    var sending by remember(dialog.id) { mutableStateOf(false) }
    var refused by remember(dialog.id) { mutableStateOf<AskRefusal?>(null) }
    var refusedReason by remember(dialog.id) { mutableStateOf("") }
    // After "uncertain" OMP may already have the answer: stay locked for this dialog, as the ingress forms do.
    var uncertain by remember(dialog.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(c.accent.copy(alpha = 0.05f)).border(1.dp, c.accent.copy(alpha = 0.28f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp).testTag("ask:card"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.ask_title), color = c.accent, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold))
        for (q in dialog.questions) {
            val draft = drafts[q.id] ?: AskDraft()
            QuestionView(q, draft, c) { drafts[q.id] = it; if (!uncertain) refused = null }
        }
        val ready = OmpAsk.ready(dialog, drafts)
        refused?.let { Text(when (it) {
            AskRefusal.Gone -> stringResource(R.string.ask_refused_gone)
            AskRefusal.BadAnswer -> stringResource(R.string.ask_refused_bad_answer)
            AskRefusal.Uncertain -> stringResource(R.string.ask_refused_uncertain)
            AskRefusal.Other -> stringResource(R.string.ask_refused_other) + " ($refusedReason)"
        }, color = c.chat.err, fontSize = 13.sp, modifier = Modifier.testTag("ask:refused")) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = {
                    val answers = OmpAsk.answers(dialog, drafts) ?: return@Button
                    sending = true
                    refused = null
                    scope.launch {
                        val reason = control.answer(dialog.id, answers)
                        sending = false
                        if (reason != null) {
                            refusedReason = reason
                            refused = OmpAsk.refusal(reason)
                            if (refused == AskRefusal.Uncertain) uncertain = true
                        }
                        control.refreshDialogs()
                    }
                },
                enabled = OmpAsk.canSubmit(ready, sending, uncertain),
                modifier = Modifier.testTag("ask:submit"),
            ) { Text(stringResource(R.string.ask_submit), maxLines = 1, softWrap = false, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
        }
    }
}

@Composable
private fun QuestionView(q: AskQuestion, draft: AskDraft, c: TspColors, change: (AskDraft) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            q.header?.let { TspBadgeChip(it, c.accent, Modifier) }
            if (q.required && OmpAsk.problem(q, draft) != null) Text(stringResource(R.string.ask_required), color = c.dim, fontSize = 11.sp)
        }
        Text(q.question, color = c.text, style = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium))
        if (q.isText) {
            OutlinedTextField(
                value = draft.text, onValueChange = { change(draft.copy(text = it)) }, modifier = Modifier.fillMaxWidth(),
                singleLine = q.text != "textarea", textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = when (q.text) {
                    "number", "integer", "range" -> KeyboardType.Number
                    "email" -> KeyboardType.Email
                    "url" -> KeyboardType.Uri
                    else -> KeyboardType.Text
                }),
            )
            return@Column
        }
        val tone = ChoiceColors(c.accent, c.text, c.muted, c.dim)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (o in q.options) {
                AgentChoiceRow(
                    AnnotatedString(o.label), o.description?.let { AnnotatedString(it) }, o.label in draft.selected, q.multi, enabled = true, recommended = o.label in q.recommended, colors = tone,
                ) { change(OmpAsk.toggle(q, draft, o.label)) }
            }
            if (q.other) {
                AgentChoiceRow(
                    AnnotatedString(stringResource(R.string.ask_other)), null, draft.otherOn, q.multi, enabled = true, recommended = false, colors = tone,
                ) { change(OmpAsk.toggleOther(q, draft)) }
            }
        }
        if (q.other) {
            if (draft.otherOn) {
                OutlinedTextField(
                    value = draft.other, onValueChange = { change(draft.copy(other = it)) }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, placeholder = { Text(stringResource(R.string.ask_type_own)) }, textStyle = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
