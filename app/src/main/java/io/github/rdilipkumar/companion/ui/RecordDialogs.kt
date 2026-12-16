package io.github.rdilipkumar.companion.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState
import io.github.rdilipkumar.companion.record.OpenApp
import io.github.rdilipkumar.companion.record.RecordingState
import io.github.rdilipkumar.companion.record.ToolMaker
import io.github.rdilipkumar.companion.connectors.custom.CustomAction
import io.github.rdilipkumar.companion.ui.panel.CountdownCard
import io.github.rdilipkumar.companion.ui.panel.Overlay
import kotlinx.coroutines.launch

/** Names the new tool and starts recording it. */
@Composable
fun RecordDialog(viewModel: CompanionViewModel, startName: String = "", onClose: () -> Unit) {
  val context = LocalContext.current
  val shizuku by viewModel.shizuku.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var starting by remember { mutableStateOf(false) }
  var name by rememberSaveable { mutableStateOf(startName) }
  var problem by remember { mutableStateOf<String?>(null) }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text("Record a tool") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Name it, tap Record, then do the job once by hand. Tap Stop when you're done.", fontSize = 14.sp, lineHeight = 20.sp)
        OutlinedTextField(name, { name = it }, label = { Text("Like: call my mom") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (shizuku != ShizukuState.READY) {
          Text("It needs Shizuku to see what you do and to run the script.", fontSize = 13.sp, color = harness.heavy)
          TextButton(onClick = { if (shizuku == ShizukuState.NEEDS_ALLOW) viewModel.allowShizuku() else openShizuku(context) }) { Text("Set up Shizuku") }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
      }
    },
    confirmButton = {
      Button(
        enabled = name.isNotBlank() && shizuku == ShizukuState.READY && !starting,
        onClick = {
          starting = true
          scope.launch {
            problem = viewModel.recording.start(name.trim())
            starting = false
            if (problem == null) onClose()
          }
        },
      ) { Text(if (starting) "Starting…" else "Record") }
    },
    dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
  )
}

/** What the recording became: try it, save it, or do it again. Shown over whatever tab is open. */
@Composable
fun RecordingReview(viewModel: CompanionViewModel) {
  val state by viewModel.recording.state.collectAsStateWithLifecycle()
  (state as? RecordingState.Reading)?.let { reading ->
    Dialog(onDismissRequest = {}) {
      SurfaceCard {
        Text(reading.doing, fontSize = 16.sp, color = harness.ink)
        LinearProgressIndicator(Modifier.fillMaxWidth())
      }
    }
  }
  val review = state as? RecordingState.Review ?: return
  val draft = review.draft
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var recordAgain by remember { mutableStateOf(false) }
  var showSteps by rememberSaveable { mutableStateOf(false) }
  var running by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<String?>(null) }
  var afterAllowed by remember { mutableStateOf<(() -> Unit)?>(null) }
  val askCalls = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) afterAllowed?.invoke() else result = "Without permission to make calls it can't call anyone."
    afterAllowed = null
  }

  fun withCalls(then: () -> Unit) {
    val ready = draft.called == null || context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    if (ready) return then()
    afterAllowed = then
    askCalls.launch(Manifest.permission.CALL_PHONE)
  }

  if (recordAgain) {
    RecordDialog(viewModel, startName = draft.title) { recordAgain = false }
    return
  }
  Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false)) {
    Surface(Modifier.fillMaxSize(), color = harness.bg) {
      Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text(draft.title.replaceFirstChar(Char::uppercase), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = harness.ink)
        review.note?.let { Text(it, fontSize = 13.sp, color = harness.heavy) }
        draft.problem?.let { Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = harness.heavy) }
        if (draft.tool != null) {
          SurfaceCard {
            draft.summary.forEachIndexed { index, line ->
              Text(line, fontSize = if (index == 0) 18.sp else 14.sp, lineHeight = 21.sp, color = if (index == 0) harness.ink else harness.ink2)
            }
          }
        }
        if (draft.whoWasIt.isNotEmpty()) {
          Text("Who did you call?", fontSize = 16.sp, color = harness.ink)
          draft.whoWasIt.forEach { called ->
            OutlinedButton(onClick = { viewModel.recording.itWas(called) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
              Text("${called.person.name}, ${called.number}")
            }
          }
        }
        TextButton(onClick = { showSteps = !showSteps }) { Text(if (showSteps) "Hide what I saw" else "Show what I saw (${draft.steps.size} steps)") }
        if (showSteps) {
          draft.steps.forEachIndexed { index, step ->
            Text("${index + 1}. ${if (step is OpenApp) "Open ${appName(context, step.app)}" else ToolMaker.plain(step)}", fontSize = 13.sp, lineHeight = 18.sp, color = harness.ink2)
          }
          draft.tool?.takeIf { it.action == CustomAction.SCRIPT }?.let { tool ->
            SelectionContainer { Text(tool.template, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace, color = harness.ink) }
          }
        }
        (result ?: review.tried)?.let { Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = harness.ink) }
        draft.tool?.let { tool ->
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !running, onClick = { withCalls { viewModel.saveRecorded(tool)?.let { result = it } } }) { Text("Save") }
            OutlinedButton(
              enabled = !running,
              onClick = {
                withCalls {
                  running = true
                  scope.launch {
                    result = viewModel.tryRecorded(draft)
                    running = false
                  }
                }
              },
            ) { Text(if (running) "Trying…" else "Try it") }
          }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(enabled = !running, onClick = { recordAgain = true }) { Text("Record again") }
          TextButton(enabled = !running, onClick = { viewModel.recording.finish(saved = false) }) { Text("Throw away") }
        }
      }
    }
  }
}

private fun appName(context: Context, app: String): String = try {
  context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(app, 0)).toString()
} catch (e: PackageManager.NameNotFoundException) {
  app
}

/** The countdown inside the app, for when it can't be shown over other apps. */
@Composable
fun CountdownInApp(viewModel: CompanionViewModel) {
  val countdown by viewModel.countdowns.current.collectAsStateWithLifecycle()
  val shown = countdown ?: return
  if (Overlay.possible(LocalContext.current)) return
  Dialog(onDismissRequest = viewModel.countdowns::cancel) { CountdownCard(shown, viewModel.countdowns::cancel) }
}
