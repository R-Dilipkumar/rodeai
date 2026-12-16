package io.github.rdilipkumar.companion.record.shell

import io.github.rdilipkumar.companion.connectors.screen.ScreenNode
import io.github.rdilipkumar.companion.connectors.screen.WindowKind
import io.github.rdilipkumar.companion.record.Spots
import kotlin.system.exitProcess

/** Debug builds only, from adb: where each word on the screen is, so a test can put a finger on it. One `x y words` line each. */
object Places {
  @JvmStatic
  fun main(arguments: Array<String>) {
    ShellEyes().windows().filter { it.kind != WindowKind.KEYBOARD }.mapNotNull { it.root }.forEach(::print)
    System.out.flush()
    exitProcess(0)
  }

  private fun print(node: ScreenNode) {
    val words = listOfNotNull(node.text, node.description, node.hint).map(Spots::plain).filter { it.isNotEmpty() }.distinct()
    node.bounds?.let { box -> words.forEach { println("${(box.left + box.right) / 2} ${(box.top + box.bottom) / 2} ${it.replace('\n', ' ')}") } }
    node.children.forEach(::print)
  }
}
