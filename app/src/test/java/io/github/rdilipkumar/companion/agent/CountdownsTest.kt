package io.github.rdilipkumar.companion.agent

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CountdownsTest {
  @Test
  fun `it goes ahead when nobody cancels`() = runBlocking {
    val countdowns = Countdowns()
    assertEquals(CountdownEnd.RAN_OUT, countdowns.run("Calling Mom", seconds = 1))
    assertNull(countdowns.current.value)
  }

  @Test
  fun `cancel stops it`() = runBlocking {
    val countdowns = Countdowns()
    val result = async { countdowns.run("Calling Mom", seconds = 3) }
    delay(200)
    countdowns.cancel()
    assertEquals(CountdownEnd.CANCELLED, result.await())
  }

  @Test
  fun `with nowhere to show a cancel button it doesn't go ahead`() = runBlocking {
    assertEquals(CountdownEnd.NOT_SEEN, Countdowns(isSeen = { false }).run("Calling Mom", seconds = 1))
  }
}
