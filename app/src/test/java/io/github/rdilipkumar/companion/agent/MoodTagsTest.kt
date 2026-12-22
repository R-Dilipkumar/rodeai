package io.github.rdilipkumar.companion.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class MoodTagsTest {
  @Test
  fun tagsForTheVoiceAreLeftOut() {
    assertEquals("Hi there.", MoodTags.strip("[happy] Hi there."))
    assertEquals("Oh no.", MoodTags.strip("<sigh> Oh no."))
    assertEquals("Okay.", MoodTags.strip("<deep breath> Okay."))
    assertEquals("Hi ", MoodTags.stripWhileWriting("Hi <si"))
    assertEquals("", MoodTags.stripWhileWriting("[hap"))
  }

  @Test
  fun ordinaryBracketsAndSignsStay() {
    listOf("Yes, 3 < 5.", "It holds when x < 5 and y > 3.", "Use a[0] and List<String> here.", "[Maps](https://example.com)", "I <3 it", "It is 3 <")
      .forEach { assertEquals(it, MoodTags.strip(it)) }
  }
}
