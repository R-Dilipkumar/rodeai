package io.github.rdilipkumar.companion.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One thing noticed while recording. [atMs] is the phone's uptime clock, the one its touches and events carry. */
@Serializable
sealed interface Seen {
  val atMs: Long
}

/** A finger came down. [movedPx] is how far it went before lifting, null when the source can't tell. */
@Serializable
@SerialName("touch")
data class Touched(
  override val atMs: Long,
  val under: UnderFinger,
  /** Whether a copy made right after still had the same thing there; false on a list that was moving. */
  val steady: Boolean = true,
  val movedPx: Int? = null,
  val heldMs: Long? = null,
  /** It began where a swipe means back: at the left or right edge. */
  val fromEdge: Boolean = false,
) : Seen

/** An app said one of its buttons was pressed. [spot] has only a label when the event came without its button. */
@Serializable
@SerialName("click")
data class Clicked(override val atMs: Long, val spot: Spot, val held: Boolean = false) : Seen

/** A field now holds [text]. Never made for a password field. */
@Serializable
@SerialName("typed")
data class Typed(override val atMs: Long, val field: Spot, val text: String) : Seen

@Serializable
@SerialName("scroll")
data class Scrolled(override val atMs: Long, val app: String) : Seen

/** Another screen came up. */
@Serializable
@SerialName("screen")
data class Showed(override val atMs: Long, val app: String, val name: String) : Seen

/** The phone began an ordinary phone call the user made. */
@Serializable
@SerialName("call")
data class CallBegan(override val atMs: Long) : Seen
