package io.github.rdilipkumar.companion.connectors.people

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import io.github.rdilipkumar.companion.agent.Approvals
import io.github.rdilipkumar.companion.agent.CountdownEnd
import io.github.rdilipkumar.companion.agent.Countdowns
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.Need
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.apps.Links
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object CallTools {
  const val WHO = "who"

  val call = ToolSpec(
    name = "call",
    description = "Calls a person by their name in the contacts, or a phone number. The user has ${Countdowns.SECONDS} seconds to cancel.",
    params = listOf(ToolParam(WHO, ParamType.TEXT, "The person's name, like Mom, or a number.")),
    risk = Risk.CHANGE,
    needs = setOf(Need.CONTACTS, Need.CALLS),
    sendsOut = { true },
    explain = { "call ${it[WHO]}." },
  )
}

class CallConnector(
  private val context: Context,
  private val people: People,
  private val picks: Picks,
  private val approvals: Approvals,
  private val countdowns: Countdowns,
) : Connector {
  override val id = "calls"
  override val title = "Calls"
  override val description = "Calls a contact or a number. You always get ${Countdowns.SECONDS} seconds to cancel, and emergency numbers are never called."
  override val onByDefault = true
  override val tools = listOf(Tool(CallTools.call) { call(it.text(CallTools.WHO)) })

  private suspend fun call(said: String): String {
    val (name, number) = if (Links.isPhoneNumber(said)) said to Links.cleanNumber(said) else whoIs(said)
    return callNumber(number, name)
  }

  /** Every call this app makes goes through here: never an emergency number, always with time to cancel. */
  suspend fun callNumber(number: String, name: String = number): String {
    refuseEmergency(number)
    if (context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      throw ToolFailure("This app isn't allowed to make calls yet. The user can allow it in the Tools tab under What it can reach.")
    }
    when (countdowns.run("Calling $name")) {
      CountdownEnd.RAN_OUT -> Unit
      CountdownEnd.CANCELLED -> throw ToolFailure("The call to $name was cancelled, so nobody was called.")
      CountdownEnd.NOT_SEEN -> throw ToolFailure("The Cancel button couldn't be shown, so nobody was called. The user can open Rodeai and ask again.")
    }
    try {
      context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), Bundle())
    } catch (e: SecurityException) {
      throw ToolFailure("Android didn't allow the call: ${e.message}", e)
    }
    if (!callBegins()) throw ToolFailure("Android was asked to call $name, but no call started.")
    return "Calling $name."
  }

  private suspend fun whoIs(said: String): Pair<String, String> {
    val all = withContext(Dispatchers.IO) { people.all() }
    picks.find(said, all)?.let { (person, number) -> return person.name to number }
    val options = PeopleMatcher.matching(said, all).flatMap { person -> person.numbers.map { person to it } }
    if (options.isEmpty()) throw ToolFailure("No contact matches \"$said\".")
    if (options.size == 1) return options.single().let { (person, number) -> person.name to number }
    val chosen = approvals.choose("Which one is \"$said\"?", options.map { (person, number) -> "${person.name}, $number" })
      ?: throw ToolFailure("Several contacts match \"$said\" and the user didn't pick one, so nobody was called.")
    val (person, number) = options[chosen]
    withContext(Dispatchers.IO) { picks.remember(said, person, number) }
    return person.name to number
  }

  private fun refuseEmergency(number: String) {
    val emergency = try {
      context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(number)
    } catch (e: RuntimeException) {
      throw ToolFailure("The phone couldn't say whether $number is an emergency number, so it wasn't called.", e)
    }
    if (emergency) throw ToolFailure("$number is an emergency number, and those are never called automatically. The user has to dial it.")
  }

  /** The phone's sound goes into call mode once a call is really under way; no permission is needed to see it. */
  private suspend fun callBegins(): Boolean {
    val audio = context.getSystemService(AudioManager::class.java)
    repeat(CALL_CHECKS) {
      if (audio.mode == AudioManager.MODE_IN_CALL) return true
      delay(CALL_CHECK_MS)
    }
    return false
  }

  private companion object {
    const val CALL_CHECKS = 80
    const val CALL_CHECK_MS = 100L
  }
}
