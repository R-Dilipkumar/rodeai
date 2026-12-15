package io.github.rdilipkumar.companion.agent.tools

/** Something a tool needs on the phone before it can work. The Tools tab shows each unmet one with a way to set it up. */
enum class Need(val missing: String) {
  CONTACTS("Needs Contacts and Calendar access"),
  CALLS("Needs permission to make calls"),
  ALL_FILES("Needs All files access"),
  SCREEN_CONTROL("Needs screen control"),
  SHIZUKU("Needs Shizuku"),
  TERMUX("Needs the Termux app and its permission"),
}
