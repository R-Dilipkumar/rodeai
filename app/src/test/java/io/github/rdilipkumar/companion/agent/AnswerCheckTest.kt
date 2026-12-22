package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.connectors.phone.PhoneTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerCheckTest {
  private val worked = step("Paused.")
  private val failed = step("Error: nothing is playing")
  private val refused = step(ToolRunner.REFUSED)

  private fun step(result: String) = GemmaPrompt.ToolUse(ToolCall("phone", mapOf("action" to "media", "value" to "pause")), result)

  private fun check(said: String, vararg steps: GemmaPrompt.ToolUse, mayAskAgain: Boolean = true) =
    AnswerCheck.of(said, steps.toList(), PhoneTools.all, mayAskAgain)

  @Test
  fun aPromiseWithoutAnActionIsAskedAgainOnce() {
    assertEquals(AnswerCheck.AskAgain, check("I'll pause the music for you."))
    assertEquals(AnswerCheck.Keep, check("I'll pause the music for you.", mayAskAgain = false))
  }

  @Test
  fun aClaimAfterAFailureIsAskedAgain() {
    assertEquals(AnswerCheck.AskAgain, check("I've paused the music.", failed))
    assertEquals(AnswerCheck.Keep, check("I've paused the music.", worked))
  }

  @Test
  fun anAnswerIsKept() = assertEquals(AnswerCheck.Keep, check("The capital of Japan is Tokyo."))

  @Test
  fun aHiddenRefusalIsSaid() {
    assertTrue(check("I've paused the music.", refused) is AnswerCheck.SayRefused)
    assertTrue(check("I'll try it again.", step("Error: The user said no or didn't answer, so \"svc wifi disable\" didn't run.")) is AnswerCheck.SayRefused)
    assertEquals(AnswerCheck.Keep, check("I've paused one, but not the other.", worked, refused))
  }

  @Test
  fun aQuestionAboutTheUserThatTheNotesCantAnswerGetsTheirOwnWords() {
    val nothing = GemmaPrompt.ToolUse(ToolCall("notes", mapOf("action" to "search", "text" to "gym locker")), "Found nothing about \"gym locker\" in the notes.")
    assertEquals(AnswerCheck.SayUnknown, AnswerCheck.of("Your notes don't mention a gym locker.", listOf(nothing), emptyList(), mayAskAgain = true, asked = "what is my gym locker code?"))
    assertEquals(AnswerCheck.Keep, AnswerCheck.of(AnswerCheck.UNKNOWN, listOf(nothing), emptyList(), mayAskAgain = true, asked = "what is my gym locker code?"))
    assertEquals(AnswerCheck.Keep, AnswerCheck.of("Tokyo.", listOf(nothing), emptyList(), mayAskAgain = false, asked = "what is the capital of Japan?"))
    assertEquals(AnswerCheck.SayUnknown, AnswerCheck.of("I do not have information about your car's number plate.", emptyList(), emptyList(), mayAskAgain = true, asked = "what is my car's number plate?"))
    val battery = "I don't have access to your battery level."
    assertEquals(AnswerCheck.AskAgain, AnswerCheck.of(battery, emptyList(), emptyList(), mayAskAgain = true, asked = "what's my battery level?"))
    assertEquals(AnswerCheck.SayUnknown, AnswerCheck.of(battery, emptyList(), emptyList(), mayAskAgain = false, asked = "what's my battery level?"))
    assertEquals(AnswerCheck.Keep, AnswerCheck.of("Kavya is your sister.", emptyList(), emptyList(), mayAskAgain = true, asked = "what is my sister called?"))
  }
}
