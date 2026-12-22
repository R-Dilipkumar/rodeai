package io.github.rdilipkumar.companion.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun AppScreen(viewModel: CompanionViewModel) {
  var tab by rememberSaveable { mutableIntStateOf(TAB_CHAT) }
  val requestedTab by viewModel.requestedTab.collectAsStateWithLifecycle()
  LaunchedEffect(requestedTab) { requestedTab?.let { tab = it } }
  val chatRequests by viewModel.chatRequests.collectAsStateWithLifecycle()
  LaunchedEffect(chatRequests) { if (chatRequests > 0) tab = TAB_CHAT }
  Scaffold(
    containerColor = harness.bg,
    bottomBar = {
      Column {
        // The chat shows a waiting question itself; on any other page it would be answered by nobody and count as no.
        if (tab != TAB_CHAT) ApprovalBar(viewModel)
        HorizontalDivider(color = harness.line)
        NavigationBar(containerColor = harness.surface, tonalElevation = 0.dp) {
          tabs.forEach { (id, label, icon) ->
            NavigationBarItem(
              selected = (parentOf[tab] ?: tab) == id,
              onClick = { tab = id },
              icon = { Icon(icon, contentDescription = null) },
              label = { Text(label, fontWeight = if ((parentOf[tab] ?: tab) == id) FontWeight.SemiBold else FontWeight.Medium) },
              colors = NavigationBarItemDefaults.colors(
                selectedIconColor = harness.accent,
                selectedTextColor = harness.ink,
                indicatorColor = harness.accentSoft,
                unselectedIconColor = harness.ink2,
                unselectedTextColor = harness.ink2,
              ),
            )
          }
        }
      }
    },
  ) { padding ->
    val content = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
    BackHandler(enabled = tab in parentOf) { tab = parentOf.getValue(tab) }
    when (tab) {
      TAB_CHAT -> ChatScreen(viewModel, content, onOpenModels = { tab = TAB_MODELS })
      TAB_MODELS -> ModelsScreen(viewModel, content, onBack = { tab = TAB_SETTINGS })
      TAB_TOOLS -> ToolsScreen(viewModel, content, onOpenLog = { tab = TAB_LOG })
      TAB_LOG -> LogScreen(viewModel, content, onBack = { tab = TAB_TOOLS })
      else -> SettingsScreen(viewModel, content, onOpenModels = { tab = TAB_MODELS })
    }
    RecordingReview(viewModel)
  }
}

private val tabs = listOf(
  Triple(0, "Chat", HarnessIcons.Chat),
  Triple(3, "Tools", HarnessIcons.Tools),
  Triple(2, "Settings", HarnessIcons.Settings),
)

private const val TAB_CHAT = 0
private const val TAB_MODELS = 1
private const val TAB_SETTINGS = 2
private const val TAB_TOOLS = 3
private const val TAB_LOG = 4

/** Pages opened from a tab, and the tab they belong to. */
private val parentOf = mapOf(TAB_MODELS to TAB_SETTINGS, TAB_LOG to TAB_TOOLS)
