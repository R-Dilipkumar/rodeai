package io.github.rdilipkumar.companion.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class StageDirectionsTest {
  @Test
  fun anyWayOfWritingASoundBecomesTheTagTheVoiceKnows() {
    assertEquals("<breath> Okay.", StageDirections.normalize("<deep breath> Okay."))
    assertEquals("<breath> Okay.", StageDirections.normalize("<deepbreath> Okay."))
    assertEquals("<breath> Okay.", StageDirections.normalize("*takes a deep breath* Okay."))
    assertEquals("<sigh> Oh no.", StageDirections.normalize("*sighs* Oh no."))
    assertEquals("<laugh> Nice.", StageDirections.normalize("(laughs softly) Nice."))
    assertEquals("<laugh> Nice.", StageDirections.normalize("<chuckle> Nice."))
  }

  @Test
  fun anActionWithNoSoundIsNotReadOut() {
    assertEquals(" Hi there.", StageDirections.normalize("*smiles* Hi there."))
    assertEquals(" Hi there.", StageDirections.normalize("(pauses) Hi there."))
    assertEquals(" Hi there.", StageDirections.normalize("<pause> Hi there."))
    assertEquals(" Hi there.", StageDirections.normalize("<something new> Hi there."))
  }

  @Test
  fun ordinaryBracketsAndEmphasisStay() {
    assertEquals("My cat (the small one) is fine.", StageDirections.normalize("My cat (the small one) is fine."))
    listOf("It's warm (humidity 70%).", "Music (The Beatles) is on.", "It is (paused).", "A (breathable case).").forEach { assertEquals(it, StageDirections.normalize(it)) }
    assertEquals("<breath> Okay.", StageDirections.normalize("*exhales* Okay."))
    assertEquals("That is *really* good.", StageDirections.normalize("That is *really* good."))
  }

  @Test
  fun theTagsAlreadyRightStayRight() {
    assertEquals("<sigh> Oh no.", StageDirections.normalize("<sigh> Oh no."))
    assertEquals("<breath>", StageDirections.normalize("<breath>"))
  }

  @Test
  fun aSoundReachesTheVoiceThroughTheSplitter() {
    val splitter = SentenceSplitter()
    assertEquals(listOf("<breath> Okay then."), (splitter.add("*deep breath* Okay then.") + splitter.finish()).map { it.text })
  }
}
