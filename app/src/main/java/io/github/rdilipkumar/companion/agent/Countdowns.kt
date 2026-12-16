package io.github.rdilipkumar.companion.agent

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [what] happens in [secondsLeft] unless the user cancels. */
data class Countdown(val what: String, val secondsLeft: Int)

enum class CountdownEnd { RAN_OUT, CANCELLED, NOT_SEEN }

/**
 * The few seconds before something that reaches another person, in which the user can stop it. [isSeen] waits until the
 * cancel button is really on screen, and says false when it can't be.
 */
class Countdowns(private val isSeen: suspend () -> Boolean = { true }) {
  private val oneAtATime = Mutex()
  private val _current = MutableStateFlow<Countdown?>(null)
  val current: StateFlow<Countdown?> = _current.asStateFlow()
  @Volatile private var cancelled = false

  /** Only [CountdownEnd.RAN_OUT] is a go-ahead. */
  suspend fun run(what: String, seconds: Int = SECONDS): CountdownEnd = oneAtATime.withLock {
    cancelled = false
    try {
      _current.value = Countdown(what, seconds)
      if (!isSeen()) return CountdownEnd.NOT_SEEN
      for (left in seconds downTo 1) {
        _current.value = Countdown(what, left)
        repeat(CHECKS_PER_SECOND) {
          delay(1000L / CHECKS_PER_SECOND)
          if (cancelled) return CountdownEnd.CANCELLED
        }
      }
      CountdownEnd.RAN_OUT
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
