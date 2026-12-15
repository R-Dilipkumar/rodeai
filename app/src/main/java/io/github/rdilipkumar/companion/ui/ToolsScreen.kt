package io.github.rdilipkumar.companion.ui

import io.github.rdilipkumar.companion.agent.tools.Need
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import io.github.rdilipkumar.companion.connectors.custom.TermuxRunner
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState

@Composable
fun ToolsScreen(viewModel: CompanionViewModel, modifier: Modifier = Modifier, onOpenLog: () -> Unit = {}) {
  val context = LocalContext.current
  val screenControl by viewModel.screenControl.collectAsStateWithLifecycle()
  val shizuku by viewModel.shizuku.collectAsStateWithLifecycle()
  val hasFiles by viewModel.hasFileAccess.collectAsStateWithLifecycle()
  val askTermux = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refreshPermissions() }
  val termuxReady by viewModel.termuxReady.collectAsStateWithLifecycle()
  val hasContacts by viewModel.hasContacts.collectAsStateWithLifecycle()
  val canCall by viewModel.canCall.collectAsStateWithLifecycle()
  val askCalls = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refreshPermissions() }
  val askContacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { viewModel.refreshPermissions() }

  LifecycleResumeEffect(Unit) {
    viewModel.refreshPermissions()
    onPauseOrDispose {}
  }

  fun isMet(need: Need): Boolean = when (need) {
    Need.CONTACTS -> hasContacts
    Need.CALLS -> canCall
    Need.ALL_FILES -> hasFiles
    Need.SCREEN_CONTROL -> screenControl != null
    Need.SHIZUKU -> shizuku == ShizukuState.READY
    Need.TERMUX -> termuxReady
  }

  fun setUp(need: Need) {
    when (need) {
      Need.CONTACTS -> askContacts.launch(arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALENDAR))
      Need.CALLS -> askCalls.launch(android.Manifest.permission.CALL_PHONE)
      Need.ALL_FILES -> context.startActivity(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri()),
      )
      Need.SCREEN_CONTROL -> openScreenControlSettings(context)
      Need.SHIZUKU -> if (shizuku == ShizukuState.NEEDS_ALLOW) viewModel.allowShizuku() else openShizuku(context)
      Need.TERMUX -> if (viewModel.termuxInstalled()) {
        askTermux.launch(TermuxRunner.PERMISSION)
      } else {
        context.startActivity(Intent(Intent.ACTION_VIEW, "https://f-droid.org/packages/com.termux/".toUri()))
      }
    }
  }

  val c = harness
  Column(modifier.verticalScroll(rememberScrollState())) {
    ScreenHeader("Tools") { TextButton(onClick = onOpenLog) { Text("Log") } }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
      SurfaceCard {
        Eyebrow("What it can reach")
        Text(
          "Set up only what you need.",
          fontSize = 13.sp,
          lineHeight = 18.sp,
          color = c.ink2,
        )
        Need.entries.forEach { need ->
          Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
              Text(needName(need), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.ink)
              Text(if (isMet(need)) "Ready" else need.missing, fontSize = 12.sp, color = if (isMet(need)) c.good else c.ink2)
            }
            if (!isMet(need)) TextButton(onClick = { setUp(need) }) { Text("Set up") }
          }
        }
      }
      ToolsSection(viewModel, ::isMet, ::setUp)
    }
  }
}

private fun needName(need: Need): String = when (need) {
  Need.CONTACTS -> "Contacts and calendar (read_data)"
  Need.CALLS -> "Phone calls"
  Need.ALL_FILES -> "Files (all files access)"
  Need.SCREEN_CONTROL -> "Screen control (experimental)"
  Need.SHIZUKU -> "Shizuku (recommended)"
  Need.TERMUX -> "Termux (bash, python, curl)"
}
