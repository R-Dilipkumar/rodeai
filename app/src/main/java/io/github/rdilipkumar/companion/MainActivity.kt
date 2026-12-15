package io.github.rdilipkumar.companion

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.service.CompanionService
import io.github.rdilipkumar.companion.service.ModelReadyService
import io.github.rdilipkumar.companion.ui.AppScreen
import io.github.rdilipkumar.companion.ui.HarnessTheme
import io.github.rdilipkumar.companion.ui.TextSizeChoice
import io.github.rdilipkumar.companion.ui.ThemeChoice
import io.github.rdilipkumar.companion.ui.CompanionViewModel

class MainActivity : ComponentActivity() {
  private val viewModel: CompanionViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    setContent {
      val themeId by viewModel.settings.themeId.collectAsStateWithLifecycle()
      val textSizeId by viewModel.settings.textSizeId.collectAsStateWithLifecycle()
      HarnessTheme(ThemeChoice.byId(themeId), TextSizeChoice.byId(textSizeId)) {
        AppScreen(viewModel)
      }
    }
    if (savedInstanceState == null) handleDebugIntent(intent)
  }

  override fun onStart() {
    super.onStart()
    (application as CompanionApp).setAppInFront(true)
    if (viewModel.settings.keepModelReady.value) ModelReadyService.start(this)
  }

  override fun onStop() {
    (application as CompanionApp).setAppInFront(false)
    super.onStop()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleDebugIntent(intent)
  }

  // Lets adb drive a test without tapping the phone. Debug builds only, because this activity is
  // open to other apps: adb shell am start -n <package>/.MainActivity --es debug_prompt "hi"
  private fun handleDebugIntent(intent: Intent?) {
    if (!BuildConfig.DEBUG || intent == null) return
    if (intent.hasExtra("debug_tab")) viewModel.requestedTab.value = intent.getIntExtra("debug_tab", 0)
    intent.getStringExtra("debug_model")?.let(viewModel::chooseModel)
    intent.getStringExtra("debug_prompt")?.let(viewModel::sendWhenReady)
    if (intent.getBooleanExtra("debug_stop", false)) viewModel.stop()
    if (intent.hasExtra("debug_mute")) viewModel.voice.testMute = intent.getBooleanExtra("debug_mute", false)
    if (intent.hasExtra("debug_silence_mic")) viewModel.voice.mic.testSilenceMic = intent.getBooleanExtra("debug_silence_mic", false)
    intent.getStringExtra("debug_voice_option")?.let(viewModel::chooseVoice)
    intent.getStringExtra("debug_listen_option")?.let(viewModel::chooseListen)
    if (intent.hasExtra("debug_rest_after_ms")) viewModel.voice.testRestAfterMs = intent.getLongExtra("debug_rest_after_ms", 60_000)
    if (intent.hasExtra("debug_rest")) viewModel.settings.setRestUntilCalled(intent.getBooleanExtra("debug_rest", false))
    if (intent.hasExtra("debug_locked")) viewModel.settings.setWorkWhileLocked(intent.getBooleanExtra("debug_locked", false))
    if (intent.hasExtra("debug_pacing")) viewModel.setPacing(intent.getBooleanExtra("debug_pacing", true))
    if (intent.hasExtra("debug_sounds")) viewModel.setRealSounds(intent.getBooleanExtra("debug_sounds", true))
    if (intent.getBooleanExtra("debug_voice_start", false)) CompanionService.start(this)
    if (intent.getBooleanExtra("debug_voice_stop", false)) CompanionService.stop(this)
    intent.getStringExtra("debug_wav")?.let(viewModel.voice.mic::feedTestAudio)
    intent.getStringExtra("debug_connector")?.split(":")?.takeIf { it.size == 2 }?.let { (id, on) ->
      viewModel.setConnectorOn(id, on.toBooleanStrict())
    }
  }
}
