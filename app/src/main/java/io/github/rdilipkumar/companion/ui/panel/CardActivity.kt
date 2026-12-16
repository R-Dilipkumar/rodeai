package io.github.rdilipkumar.companion.ui.panel

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.ui.HarnessTheme
import io.github.rdilipkumar.companion.ui.TextSizeChoice
import io.github.rdilipkumar.companion.ui.ThemeChoice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Cancel button of a countdown, or a choice, over whatever app is open. A see-through screen and not a floating
 * window: Settings and some banking apps hide those, and a call must never go out with its Cancel button hidden. Leaving
 * this screen means no.
 */
class CardActivity : ComponentActivity() {
  private val app get() = application as CompanionApp

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    if (app.countdowns.current.value != null) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    }
    setContent {
      val themeId by app.settings.themeId.collectAsStateWithLifecycle()
      val textSizeId by app.settings.textSizeId.collectAsStateWithLifecycle()
      val countdown by app.countdowns.current.collectAsStateWithLifecycle()
      val request by app.approvals.pending.collectAsStateWithLifecycle()
      val choice = request?.takeIf { it.options.isNotEmpty() }
      BackHandler(onBack = ::sayNo)
      LaunchedEffect(countdown == null && choice == null) {
        if (countdown != null || choice != null) return@LaunchedEffect
        // A countdown often follows a choice right away.
        delay(LINGER_MS)
        finish()
      }
      HarnessTheme(ThemeChoice.byId(themeId), TextSizeChoice.byId(textSizeId)) {
        Box(Modifier.safeDrawingPadding()) {
          countdown?.let { CountdownCard(it, app.countdowns::cancel) } ?: choice?.let { asked -> ChoiceCard(asked) { app.approvals.pick(asked.id, it) } }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    _onScreen.value = true
  }

  override fun onStop() {
    super.onStop()
    if (isChangingConfigurations) return
    _onScreen.value = false
    sayNo()
    finish()
  }

  private fun sayNo() {
    app.countdowns.cancel()
    app.approvals.pending.value?.takeIf { it.options.isNotEmpty() }?.let { app.approvals.pick(it.id, null) }
  }

  companion object {
    private const val LINGER_MS = 250L
    private val _onScreen = MutableStateFlow(false)
    val onScreen: StateFlow<Boolean> = _onScreen.asStateFlow()

    fun name(context: Context) = ComponentName(context, CardActivity::class.java)

    fun open(context: Context) = context.startActivity(Intent().setComponent(name(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
  }
}
