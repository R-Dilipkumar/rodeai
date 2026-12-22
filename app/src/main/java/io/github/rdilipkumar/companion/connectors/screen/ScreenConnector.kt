package io.github.rdilipkumar.companion.connectors.screen

import android.util.Log
import io.github.rdilipkumar.companion.agent.Approvals
import io.github.rdilipkumar.companion.agent.GemmaPrompt
import io.github.rdilipkumar.companion.agent.LogPlace
import io.github.rdilipkumar.companion.agent.ToolRunner
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import kotlinx.coroutines.currentCoroutineContext

private const val TAG = "Companion"

class ScreenConnector(private val approvals: Approvals) : Connector {
  override val id = "screen"
  override val title = "Screen and touch (experimental)"
  override val description =
    "Off until you turn it on: it can still tap the wrong thing. Reads the screen and taps, types and scrolls in other " +
      "apps for you. Needs Screen control too. " +
      "Asks you first before it taps things like Send, Pay or Delete."
  override val onByDefault = false

  override val tools = listOf(
    Tool(ScreenTools.screen) {
      when (it.action(ScreenTools.actions)) {
        "read" -> service().read()
        "tap" -> tap(it)
        "type" -> type(it)
        else -> scroll(it)
      }
    },
    Tool(ScreenTools.phoneButton) { service().press(it.text("button")) },
  )

  override suspend fun promptAddition(): String = ScreenTools.GUIDE

  override suspend fun onReplyStarted() {
    ScreenService.current.value?.forgetList()
  }

  // Asked from the floating panel over another app, the small model asked "what app are you in?"
  // instead of reading the screen, so the screen goes in with the request.
  override suspend fun requestContext(): GemmaPrompt.ToolUse? {
    val service = ScreenService.current.value ?: return null
    if (!service.otherAppInFront()) return null
    return GemmaPrompt.ToolUse(ToolCall(ScreenTools.screen.name, mapOf("action" to "read")), service.read())
  }

  private suspend fun tap(arguments: ToolArguments): String {
    val service = service()
    val item = currentItem(service, arguments.wholeNumber("number")) ?: return outdated("tapped", service.read())
    if (RiskyActions.asksFirst(item.label)) {
      confirm(service, "Tap ${item.describe()}?", always = RiskyActions.isPermanent(item.label) || steered())
      // The answer can take minutes, and a list may show something else in that place by then.
      if (!service.stillShows(item)) return outdated("tapped", service.read())
    }
    return service.tap(item, arguments.yesNoOrNull("hold") ?: false)
  }

  private suspend fun type(arguments: ToolArguments): String {
    val service = service()
    val number = arguments.wholeNumber("number")
    val text = arguments.text("text")
    val item = if (service.listIsOutdated()) {
      val screen = service.read()
      service.onlySafeField() ?: return outdated("typed", screen)
    } else {
      val chosen = service.item(number)
      if (!service.stillShows(chosen)) return outdated("typed", service.read())
      if (chosen.role == ItemRole.TEXT || chosen.role == ItemRole.LIST) service.onlySafeField() ?: chosen else chosen
    }
    if (item.role != ItemRole.FIELD && RiskyActions.asksFirst(item.label)) {
      throw ToolInputException("${item.describe()} is a button, not a text box. Tap it only if the user wants it pressed.")
    }
    val enter = arguments.yesNoOrNull("enter") ?: RiskyActions.isSearchField(item.label)
    return service.type(item, text, enter) { fieldLabel ->
      if (RiskyActions.isMessageField(fieldLabel) || RiskyActions.isMessageField(item.label)) {
        confirm(service, "Type \"$text\" into \"$fieldLabel\" and press Enter? That may send it.", always = steered())
      } else if (steered() && !ToolRunner.inUsersWords(text, currentCoroutineContext()[LogPlace]?.userWords)) {
        confirm(service, "Type \"$text\" into \"$fieldLabel\" and press Enter? It read text from the screen, a file, a note or a command first, which could be steering it.", always = true)
      }
    }
  }

  private suspend fun scroll(arguments: ToolArguments): String {
    val service = service()
    val direction = arguments.text("direction").lowercase()
    if (direction !in ScreenTools.directions) {
      throw ToolInputException("direction must be one of ${ScreenTools.directions.joinToString()}, got \"$direction\"")
    }
    val number = arguments.wholeNumberOrNull("number")
    val list = if (number == null) null else currentItem(service, number) ?: return outdated("scrolled", service.read())
    return service.scroll(direction, list)
  }

  private suspend fun currentItem(service: ScreenService, number: Long): ScreenItem? {
    if (service.listIsOutdated()) return null
    val item = service.item(number)
    return if (service.stillShows(item)) item else null
  }

  private fun outdated(action: String, screen: String): String =
    "Nothing was $action yet, because you didn't have the newest screen list. Here it is; use its numbers.\n$screen"

  /** The model has read text from outside, the screen included, so nothing may leave the phone without a yes, not even in Turbo. */
  private suspend fun steered(): Boolean = currentCoroutineContext()[LogPlace]?.outsideTextSeen == true

  private suspend fun confirm(service: ScreenService, question: String, always: Boolean = false) {
    Log.i(TAG, "Risky step: $question")
    if (!approvals.ask(question, always, stepAside = true)) throw ToolFailure("The user said no or didn't answer, so it wasn't done.")
    service.waitForOtherAppInFront()
  }

  private fun service(): ScreenService = ScreenService.current.value
    ?: throw ToolFailure("Screen control is off, so the screen can't be read or touched. The user can turn it on in Settings.")
}

object RiskyActions {
  private val riskyTap = Regex(
    "\\b(send|pay\\w*|buy|purchas\\w*|order|checkout|check out|book|subscri\\w*|unsubscri\\w*|install|uninstall|" +
      "delete|remov\\w*|transfer\\w*|withdraw\\w*|donat\\w*|sell|post|publish|submit|confirm|approve|accept|allow|" +
      "forward|share|call|log ?out|sign ?out|reset|erase|format|block|report)\\b",
    RegexOption.IGNORE_CASE,
  )
  private val messageField = Regex("\\b(message|reply|comment|chat|post|tweet|email|mail)\\b", RegexOption.IGNORE_CASE)
  private val searchField = Regex("\\bsearch", RegexOption.IGNORE_CASE)

  fun isSearchField(label: String): Boolean = searchField.containsMatchIn(label)

  fun isRiskyTap(label: String): Boolean = riskyTap.containsMatchIn(label)

  private val someone = Regex("\\b(send|call|post|share|reply|forward)\\b", RegexOption.IGNORE_CASE)

  /** A tap that reaches another person, rather than paying for or removing something. */
  fun reachesSomeone(label: String): Boolean = someone.containsMatchIn(label)

  private val permanentTap = Regex(
    "\\b(delete|remov\\w*|erase|format|uninstall|reset|clear (?:all|data|storage|history|chat\\w*)|empty|trash|discard|leave (?:group|chat|channel))\\b",
    RegexOption.IGNORE_CASE,
  )

  /** A tap that can't be undone asks even with asking switched off. */
  fun isPermanent(label: String): Boolean = permanentTap.containsMatchIn(label)

  private val connectionSwitch = Regex("\\b(aero?plane|airplane|flight mode|mobile data|cellular data|hotspot|tethering)\\b", RegexOption.IGNORE_CASE)

  /** A switch that can take the phone, or a device on its hotspot, offline. */
  fun cutsConnection(label: String): Boolean = connectionSwitch.containsMatchIn(label)

  fun asksFirst(label: String): Boolean = isRiskyTap(label) || isPermanent(label) || cutsConnection(label)

  fun isMessageField(label: String): Boolean = messageField.containsMatchIn(label)
}
