package io.github.rdilipkumar.companion.ui

import io.github.rdilipkumar.companion.models.SpeechCatalog
import io.github.rdilipkumar.companion.models.ModelCatalog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.BuildConfig
import io.github.rdilipkumar.companion.agent.AgentPrompts
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import java.util.Locale
import kotlin.math.roundToInt
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState
import io.github.rdilipkumar.companion.voice.options.ListenOptions
import io.github.rdilipkumar.companion.voice.options.VoiceOptions

@Composable
fun SettingsScreen(viewModel: CompanionViewModel, modifier: Modifier = Modifier, onOpenModels: () -> Unit = {}) {
  val voiceId by viewModel.settings.voiceId.collectAsStateWithLifecycle()
  val listenId by viewModel.settings.listenId.collectAsStateWithLifecycle()
  val saveChats by viewModel.settings.saveChats.collectAsStateWithLifecycle()
  val localModels by viewModel.localModels.collectAsStateWithLifecycle()
  val selectedPath by viewModel.selectedPath.collectAsStateWithLifecycle()
  val installed by viewModel.speechInstalled.collectAsStateWithLifecycle()
  val connectorChoices by viewModel.settings.connectorChoices.collectAsStateWithLifecycle()
  val screenControl by viewModel.screenControl.collectAsStateWithLifecycle()
  val panelOn by viewModel.settings.panelOn.collectAsStateWithLifecycle()
  val shizuku by viewModel.shizuku.collectAsStateWithLifecycle()
  val shizukuRefused by viewModel.shizukuRefused.collectAsStateWithLifecycle()
  val askFirst by viewModel.settings.askFirst.collectAsStateWithLifecycle()
  val showTouches by viewModel.settings.showTouches.collectAsStateWithLifecycle()
  val keepReady by viewModel.settings.keepModelReady.collectAsStateWithLifecycle()
  val restUntilCalled by viewModel.settings.restUntilCalled.collectAsStateWithLifecycle()
  val workWhileLocked by viewModel.settings.workWhileLocked.collectAsStateWithLifecycle()
  var showInstructions by rememberSaveable { mutableStateOf(false) }
  val developerUnlocked by viewModel.settings.developerUnlocked.collectAsStateWithLifecycle()
  val customInstructions by viewModel.settings.customInstructions.collectAsStateWithLifecycle()
  val temperature by viewModel.settings.temperature.collectAsStateWithLifecycle()
  val thinking by viewModel.thinking.collectAsStateWithLifecycle()
  val maxSteps by viewModel.settings.maxToolSteps.collectAsStateWithLifecycle()
  var instructionsDraft by rememberSaveable(customInstructions) { mutableStateOf(customInstructions ?: AgentPrompts.TOOL_INSTRUCTIONS) }
  var instructionsSaved by rememberSaveable { mutableStateOf(false) }
  var confirmReset by rememberSaveable { mutableStateOf(false) }
  var temperatureDraft by remember(temperature) { mutableFloatStateOf(temperature) }
  var stepsDraft by remember(maxSteps) { mutableIntStateOf(maxSteps) }
  val context = LocalContext.current

  LifecycleResumeEffect(Unit) {
    viewModel.refreshModels()
    viewModel.refreshShizuku()
    onPauseOrDispose {}
  }

  Column(modifier.verticalScroll(rememberScrollState())) {
    ScreenHeader("Settings")
    Column(
      Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {

      val inUse = localModels.firstOrNull { it.path == selectedPath } ?: localModels.singleOrNull()
      Card(Modifier.fillMaxWidth().clickable(onClick = onOpenModels)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Models", style = MaterialTheme.typography.bodyLarge)
            Text(
              inUse?.let { "${ModelCatalog.friendlyName(it.name)} · voice models" } ?: "No model yet. Download one here.",
              fontSize = 13.sp,
              color = harness.ink2,
            )
          }
          FilledTonalButton(onClick = onOpenModels) { Text("Open") }
        }
      }

      AppearanceSection(viewModel.settings)

      SectionTitle("Safety and openness", "")
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
          SwitchRow(
            name = "Turbo",
            description = "Acts right away instead of asking first. Uninstalling, deleting and anything else that can't be undone still asks.",
            checked = !askFirst,
            enabled = true,
            onChange = { turbo -> viewModel.settings.setAskFirst(!turbo) },
          )
          SwitchRow(
            name = "Show where it touches",
            description = "A ring where it taps in other apps.",
            checked = showTouches,
            enabled = true,
            onChange = viewModel.settings::setShowTouches,
          )
        }
      }

      SectionTitle("Hands-free", "For Listen, with the screen off too.")
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
          SwitchRow(
            name = "Rest until called",
            description = "Frees the model's memory after a quiet minute. Your wake phrase loads it again.",
            checked = restUntilCalled,
            enabled = true,
            onChange = viewModel.settings::setRestUntilCalled,
          )
          SwitchRow(
            name = "Work while locked",
            description = "Music, volume, flashlight and switches like Do Not Disturb. Anyone nearby could use them.",
            checked = workWhileLocked,
            enabled = true,
            onChange = viewModel.settings::setWorkWhileLocked,
          )
        }
      }

      SectionTitle("Speed")
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
          SwitchRow(
            name = "Keep the model ready",
            description = "Stays loaded so it answers at once. Uses about 6 GB of memory.",
            checked = keepReady,
            enabled = true,
            onChange = viewModel::setKeepModelReady,
          )
          SwitchRow(
            name = "Think before acting",
            description = "Plans each step first. About 3 times slower.",
            checked = thinking,
            enabled = true,
            onChange = viewModel::setThinking,
          )
        }
      }

      SectionTitle(
        "Screen control (experimental)",
        "Taps and types in other apps. It can still tap the wrong thing.",
      )
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (screenControl != null) "On" else "Off", style = MaterialTheme.typography.bodyLarge)
            if (screenControl == null) {
              Text(
                "Restricted? App info › ⋮ › Allow restricted settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              FilledTonalButton(onClick = { openScreenControlSettings(context) }) {
                Text(if (screenControl != null) "Turn off" else "Turn on")
              }
              if (screenControl == null) {
                FilledTonalButton(onClick = { openAppInfo(context) }) { Text("App info") }
              }
            }
          }
          SwitchRow(
            name = "Floating bubble",
            description = "Chat from any app.",
            checked = panelOn,
            enabled = true,
            onChange = viewModel::setPanelOn,
          )
        }
      }

      SectionTitle(
        "Shizuku",
        "Recommended. Lets it switch settings and close apps in one step, no root.",
      )
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          val (status, help) = when (shizuku) {
            ShizukuState.NOT_INSTALLED -> "Not installed" to "Install Shizuku and start it with Wireless debugging."
            ShizukuState.NOT_RUNNING -> "Installed, not running" to "It stops on restart. Open it and start it again."
            ShizukuState.NEEDS_ALLOW -> "Running, Rodeai not allowed yet" to "Tap Allow Rodeai."
            ShizukuState.READY -> "Ready" to "The shell tool can use it now."
          }
          Text(status, style = MaterialTheme.typography.bodyLarge)
          Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          if (shizukuRefused && shizuku == ShizukuState.NEEDS_ALLOW) {
            Text(
              "Not allowed. Allow Rodeai inside Shizuku.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          }
          when (shizuku) {
            ShizukuState.NEEDS_ALLOW -> FilledTonalButton(onClick = viewModel::allowShizuku) { Text("Allow Rodeai") }
            ShizukuState.NOT_RUNNING -> FilledTonalButton(onClick = { openShizuku(context) }) { Text("Open Shizuku") }
            else -> Unit
          }
        }
      }

      MemorySection(viewModel)
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
          SwitchRow(
            name = "Save chats",
            description = "Keeps each chat as a text file on this phone, so it can recall them.",
            checked = saveChats,
            enabled = true,
            onChange = viewModel.settings::setSaveChats,
          )
        }
      }

      SectionTitle("Reset to default", "")
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
          FilledTonalButton(onClick = { confirmReset = true }) { Text("Reset all settings") }
        }
      }
      if (confirmReset) {
        AlertDialog(
          onDismissRequest = { confirmReset = false },
          title = { Text("Reset all settings?") },
          text = { Text("Every setting goes back to how it was at install. Models and notes stay. Can't be undone.") },
          confirmButton = {
            TextButton(onClick = {
              confirmReset = false
              viewModel.resetSettings()
            }) { Text("Reset") }
          },
          dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
      }

      SectionTitle("About", "Rodeai ${BuildConfig.VERSION_NAME}. Runs only on this phone. Full guide: docs/guide.md on GitHub.")

      SectionTitle("Developer")
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
          SwitchRow(
            name = "Developer options",
            description = "See and edit what the model is told.",
            checked = developerUnlocked,
            enabled = true,
            onChange = viewModel.settings::setDeveloperUnlocked,
          )
        }
      }

      if (developerUnlocked) {
        Card(Modifier.fillMaxWidth()) {
          Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("What the model is told", style = MaterialTheme.typography.titleSmall)
            FilledTonalButton(onClick = { showInstructions = !showInstructions }) {
              Text(if (showInstructions) "Hide" else "Show")
            }
            if (showInstructions) {
              SelectionContainer {
                Text(viewModel.instructions(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
              }
            }
            Text("Edit the instructions (Reset to default puts them back)", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
              value = instructionsDraft,
              onValueChange = {
                instructionsDraft = it
                instructionsSaved = false
              },
              modifier = Modifier.fillMaxWidth(),
              textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
              minLines = 6,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
              FilledTonalButton(onClick = {
                viewModel.saveInstructions(instructionsDraft)
                instructionsSaved = true
              }) { Text("Save") }
              FilledTonalButton(onClick = {
                viewModel.resetInstructions()
                instructionsDraft = AgentPrompts.TOOL_INSTRUCTIONS
                instructionsSaved = true
              }) { Text("Reset to default") }
            }
            if (instructionsSaved) {
              Text("Saved. The next request uses these instructions.", style = MaterialTheme.typography.bodySmall)
            }
            Text(
              "Temperature: ${String.format(Locale.ROOT, "%.1f", temperatureDraft)} (lower is steadier, higher is more varied)",
              style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
              value = temperatureDraft,
              onValueChange = { temperatureDraft = (it * 10).roundToInt() / 10f },
              onValueChangeFinished = { viewModel.settings.setTemperature(temperatureDraft) },
              valueRange = 0f..1.5f,
              steps = 14,
            )
            Text("Most tool steps per request: $stepsDraft", style = MaterialTheme.typography.bodyMedium)
            Slider(
              value = stepsDraft.toFloat(),
              onValueChange = { stepsDraft = it.roundToInt() },
              onValueChangeFinished = { viewModel.settings.setMaxToolSteps(stepsDraft) },
              valueRange = 1f..20f,
              steps = 18,
            )
          }
        }
      }
    }
  }
}


internal fun openScreenControlSettings(context: Context) {
  context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
}

internal fun openShizuku(context: Context) {
  context.packageManager.getLaunchIntentForPackage(ShizukuShell.SHIZUKU_PACKAGE)?.let(context::startActivity)
}

private fun openAppInfo(context: Context) {
  context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
}

@Composable
internal fun SectionTitle(title: String, description: String = "") {
  Column(Modifier.padding(top = 10.dp, start = 4.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = MaterialTheme.typography.titleSmall.fontFamily, color = harness.ink)
    if (description.isNotEmpty()) Text(description, fontSize = 13.sp, lineHeight = 18.sp, color = harness.ink2)
  }
}

@Composable
private fun OptionRow(name: String, description: String, selected: Boolean, missing: Boolean, onSelect: () -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
      .padding(horizontal = 8.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 8.dp))
    Column(Modifier.weight(1f)) {
      Text(name, style = MaterialTheme.typography.bodyLarge)
      Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (missing) {
        Text(
          "Not on this phone yet. Get it in Models, under Voice parts.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }
    }
  }
}

@Composable
internal fun SwitchRow(name: String, description: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .clickable(enabled = enabled) { onChange(!checked) }
      .padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = harness.ink)
      Text(description, fontSize = 12.sp, lineHeight = 17.sp, color = harness.ink2)
    }
    Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
  }
}
