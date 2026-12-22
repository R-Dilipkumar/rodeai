package io.github.rdilipkumar.companion.ui.panel

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextFieldDefaults
import io.github.rdilipkumar.companion.ui.harness
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.agent.ApprovalRequest
import io.github.rdilipkumar.companion.agent.BrainState
import io.github.rdilipkumar.companion.agent.ChatLine
import io.github.rdilipkumar.companion.agent.MoodTags

@Composable
internal fun PanelContent(app: CompanionApp, panel: FloatingPanel) {
  val expanded by panel.expanded.collectAsState()
  if (expanded) ExpandedPanel(app, panel) else Bubble(panel)
}

@Composable
private fun Bubble(panel: FloatingPanel) {
  Surface(
    modifier = Modifier
      .padding(8.dp)
      .size(52.dp)
      .clip(CircleShape)
      .pointerInput(Unit) {
        detectDragGestures { change, amount ->
          change.consume()
          panel.moveBubbleBy(amount.y)
        }
      }
      .clickable(onClickLabel = "Open the Rodeai panel") { panel.expand() },
    shape = CircleShape,
    color = MaterialTheme.colorScheme.primaryContainer,
    shadowElevation = 6.dp,
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Rodeai", tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
  }
}

@Composable
private fun ExpandedPanel(app: CompanionApp, panel: FloatingPanel) {
  val conversation = app.conversation
  val lines by conversation.lines.collectAsState()
  val brain by conversation.brain.collectAsState()
  val reading by conversation.readingInstructions.collectAsState()
  val writing by conversation.writing.collectAsState()
  val approval by app.approvals.pending.collectAsState()
  val typing by panel.typing.collectAsState()
  var draft by remember { mutableStateOf("") }

  Card(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
  ) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Rodeai", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = panel::openApp) { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open the app") }
        IconButton(onClick = panel::collapse) { Icon(Icons.Filled.Close, contentDescription = "Close the panel") }
      }
      LatestExchange(lines, brain, reading)
      approval?.let { ApprovalCard(it, onAnswer = { allowed, always -> app.approvals.answer(it.id, allowed, always) }) }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (typing) {
          TypingField(draft, onChange = { draft = it }, modifier = Modifier.weight(1f))
        } else {
          Text(
            text = draft.ifEmpty { "Type a request" },
            modifier = Modifier
              .weight(1f)
              .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
              .clickable(onClickLabel = "Type a request") { panel.setTyping(true) }
              .padding(horizontal = 14.dp, vertical = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (writing) {
          FilledIconButton(onClick = conversation::stopReply) { Icon(Icons.Filled.Stop, contentDescription = "Stop") }
        } else {
          FilledIconButton(
            onClick = {
              if (conversation.send(draft)) {
                draft = ""
                panel.setTyping(false)
              }
            },
            enabled = brain is BrainState.Ready && draft.isNotBlank(),
          ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
          }
        }
      }
    }
  }
}

@Composable
private fun TypingField(draft: String, onChange: (String) -> Unit, modifier: Modifier) {
  val focus = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current
  OutlinedTextField(
    value = draft,
    onValueChange = onChange,
    modifier = modifier.focusRequester(focus),
    placeholder = { Text("Type a request") },
    maxLines = 3,
    shape = RoundedCornerShape(24.dp),
    colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = harness.line, focusedBorderColor = harness.accent),
  )
  LaunchedEffect(Unit) {
    focus.requestFocus()
    keyboard?.show()
  }
}

@Composable
private fun LatestExchange(lines: List<ChatLine>, brain: BrainState, reading: Float?) {
  val colors = MaterialTheme.colorScheme
  val status = if (reading != null) "Reading its instructions: ${(reading * 100).toInt()}%…" else when (brain) {
    is BrainState.Ready -> null
    is BrainState.Resting -> "Resting to free memory."
    BrainState.NoModel -> "No brain yet. Open the app and get one in Models."
    is BrainState.Loading -> "Loading the brain (${brain.name})…"
    is BrainState.Failed -> brain.message
  }
  Column(
    Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
    val request = lines.lastOrNull { it.fromUser }
    val reply = lines.lastOrNull()?.takeIf { !it.fromUser }
    if (request == null) {
      Text("Ask me to do something on this phone.", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
      return@Column
    }
    Text(request.text, style = MaterialTheme.typography.bodyMedium, color = colors.primary)
    reply?.toolUses?.forEach { use ->
      Text(
        text = use.result.lineSequence().first().removeSuffix(":"),
        style = MaterialTheme.typography.labelMedium,
        color = if (use.result.startsWith("Error")) colors.error else colors.secondary,
      )
    }
    reply?.let { (if (it.endedMs == 0L) MoodTags.stripWhileWriting(it.text) else MoodTags.strip(it.text)).trim() }?.takeIf { it.isNotEmpty() }?.let {
      Text(it, style = MaterialTheme.typography.bodyMedium)
    }
    reply?.note?.takeIf { it.startsWith("Error") || it.startsWith("Stopped") }?.let {
      Text(it, style = MaterialTheme.typography.labelSmall, color = colors.error)
    }
  }
}

@Composable
private fun ApprovalCard(request: ApprovalRequest, onAnswer: (allowed: Boolean, always: Boolean) -> Unit) {
  Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(request.question, style = MaterialTheme.typography.bodyMedium)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onAnswer(false, false) }) { Text("Don't") }
        if (request.canAlwaysAllow) OutlinedButton(onClick = { onAnswer(true, true) }) { Text("Always") }
        Button(onClick = { onAnswer(true, false) }) { Text("Allow") }
      }
    }
  }
}
