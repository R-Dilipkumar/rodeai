package io.github.rdilipkumar.companion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.connectors.vault.MemoryNote
import kotlinx.coroutines.launch

/** The one memory note the model reads in every chat: see it, delete a line, or edit it all. */
@Composable
internal fun MemorySection(viewModel: CompanionViewModel) {
  val text by viewModel.memoryText.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var editing by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf<MemoryNote.Line?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(Unit) { problem = viewModel.loadMemory() }

  SectionTitle(
    "What it remembers",
    "Say \"remember…\" or \"forget…\" in a chat.",
  )
  SurfaceCard {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      problem?.let { Text(it, fontSize = 13.sp, color = harness.heavy) }
      val note = text
      if (note == null) {
        if (problem == null) Text("Reading the memory note…", fontSize = 13.sp, color = harness.ink2)
        return@Column
      }
      val lines = MemoryNote.lines(note)
      if (lines.isEmpty()) Text("Nothing yet. Say \"remember that…\" in a chat.", fontSize = 13.sp, color = harness.ink2)
      lines.groupBy { it.section }.forEach { (section, inSection) ->
        Eyebrow(section)
        inSection.forEachIndexed { index, line ->
          if (index > 0) HorizontalDivider(color = harness.line)
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(line.text, Modifier.weight(1f).padding(vertical = 6.dp), fontSize = 14.sp, color = harness.ink)
            TextButton(onClick = { deleting = line }) { Text("Delete") }
          }
        }
      }
      FilledTonalButton(onClick = {
        scope.launch {
          problem = viewModel.loadMemory()
          if (problem == null) editing = true
        }
      }) { Text("Edit the whole note") }
    }
  }

  deleting?.let { line ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      title = { Text("Forget this?") },
      text = { Text(line.text) },
      confirmButton = {
        TextButton(onClick = {
          deleting = null
          scope.launch { problem = viewModel.deleteMemoryLine(line) }
        }) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
    )
  }

  if (editing) {
    val opened = remember { text.orEmpty() }
    var draft by remember { mutableStateOf(opened) }
    var saveProblem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
      onDismissRequest = { editing = false },
      title = { Text("Memory note") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          saveProblem?.let { Text(it, fontSize = 13.sp, color = harness.heavy) }
          OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 380.dp),
          )
        }
      },
      confirmButton = {
        TextButton(onClick = {
          scope.launch {
            saveProblem = viewModel.saveMemory(draft, opened, "Edited the whole note")
            if (saveProblem == null) editing = false
          }
        }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
    )
  }
}
