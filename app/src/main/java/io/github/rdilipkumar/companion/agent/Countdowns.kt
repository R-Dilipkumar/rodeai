package io.github.rdilipkumar.companion.agent

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [what] happens in [secondsLeft] unless the user cancels. */
data class Countdown(val what: String, val secondsLeft: Int)

/** The few seconds before something that reaches another person, in which the user can stop it. */
class Countdowns(private val canShow: () -> Boolean = { true }) {
  private val oneAtATime = Mutex()
  private val _current = MutableStateFlow<Countdown?>(null)
  val current: StateFlow<Countdown?> = _current.asStateFlow()
  @Volatile private var cancelled = false

  /** True when the time ran out, false when the user cancelled or nothing could show the cancel button. */
  suspend fun run(what: String, seconds: Int = SECONDS): Boolean = oneAtATime.withLock {
    if (!canShow()) return false
    cancelled = false
    try {
      for (left in seconds downTo 1) {
        _current.value = Countdown(what, left)
        repeat(CHECKS_PER_SECOND) {
          delay(1000L / CHECKS_PER_SECOND)
          if (cancelled) return false
        }
      }
      true
    } finally {
      _current.value = null
    }
  }

  fun cancel() {
    cancelled = true
  }

  companion object {
    const val SECONDS = 3
    private const val CHECKS_PER_SECOND = 20
  }
}
