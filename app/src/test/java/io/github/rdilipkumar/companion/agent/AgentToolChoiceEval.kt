package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.GemmaToolFormat
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolCallFormatException
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.apps.AppsTools
import io.github.rdilipkumar.companion.connectors.apps.Doors
import io.github.rdilipkumar.companion.connectors.custom.CustomAction
import io.github.rdilipkumar.companion.connectors.custom.CustomParam
import io.github.rdilipkumar.companion.connectors.custom.CustomTool
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.custom.Workflows
import io.github.rdilipkumar.companion.connectors.data.QueryTools
import io.github.rdilipkumar.companion.connectors.files.FileTools
import io.github.rdilipkumar.companion.connectors.phone.PhoneTools
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState
import io.github.rdilipkumar.companion.connectors.screen.ScreenTools
import io.github.rdilipkumar.companion.connectors.shell.ShellTools
import io.github.rdilipkumar.companion.connectors.vault.VaultTools
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AgentToolChoiceEval {
  private val serverUrl: String? = System.getenv("AGENT_EVAL_URL")
  private val modelLabel = System.getenv("AGENT_EVAL_LABEL") ?: "model"
  private val shellOn = System.getenv("AGENT_EVAL_SHELL") != "0"
  private val screenOn = System.getenv("AGENT_EVAL_SCREEN") == "1"

  private class Expect(val tool: String, val what: String, val check: (Map<String, Any?>) -> Boolean)

  private class Case(val request: String, val accepts: List<Expect>)

  private fun text(arguments: Map<String, Any?>, name: String): String = arguments[name]?.toString()?.lowercase() ?: ""

  private fun number(arguments: Map<String, Any?>, name: String): Long? = when (val value = arguments[name]) {
    is Long -> value
    is Double -> value.toLong()
    is String -> value.trim().toLongOrNull()
    else -> null
  }

  private fun action(arguments: Map<String, Any?>) = text(arguments, "action").replace(' ', '_')
  private fun all(arguments: Map<String, Any?>) = arguments.values.joinToString(" ") { it.toString().lowercase() }
  private fun openApp(name: String) = Expect("do", "do(open $name)") { action(it) in setOf("", "open", "view") && name in text(it, "target") + text(it, "app") }
  private fun webSearch(word: String) = Expect("do", "do(web search ~$word)") {
    word in text(it, "text") + text(it, "target") && (action(it) == "web_search" || "google" in text(it, "target") || action(it) == "search")
  }
  private fun settings(page: String) = Expect("do", "do(settings:$page)") {
    runCatching { Doors.settingsPageFor(it["target"]?.toString(), it["action"]?.toString()) }.getOrNull() == page
  }
  private fun remember(word: String) = Expect("notes", "notes(save ~$word)") { action(it) == "save" && word in text(it, "text") }
  private fun memory(word: String) = Expect("notes", "notes(search ~$word)") { action(it) == "search" && word in text(it, "text") }
  private fun phone(what: String, value: String = "", app: String = "") = Expect("phone", "phone(${"$what $value $app".trim()})") {
    action(it) == what && value in text(it, "value") && app in text(it, "app")
  }
  private fun button(name: String) = Expect("phone_button", "phone_button($name)") { text(it, "button") == name }
  private val readScreen = Expect("screen", "screen(read)") { action(it) == "read" }
  private fun orShell(vararg words: String) = if (shellOn) listOf(shell(*words)) else emptyList()
  private fun directions(word: String) = Expect("do", "do(~$word on a map)") { word in all(it) && ("geo:" in text(it, "target") || "map" in all(it)) }
  private fun link(word: String) = Expect("do", "do(~$word)") { word in text(it, "target") }
  private fun files(word: String) = Expect("files", "files(list ~$word)") { action(it) == "list" && word in text(it, "path") }
  private fun readFile(word: String) = Expect("files", "files(read ~$word)") { action(it) == "read" && word in text(it, "path") }
  private fun writeFile(word: String) = Expect("files", "files(write ~$word)") { action(it) == "write" && word in text(it, "path") }
  private fun deleteFile(word: String) = Expect("files", "files(delete ~$word)") { action(it) == "delete" && word in text(it, "path") }
  private fun scroll(direction: String) = Expect("screen", "screen(scroll $direction)") { action(it) == "scroll" && text(it, "direction") == direction }
  private fun tap(number: Long) = Expect("screen", "screen(tap $number)") { action(it) == "tap" && number(it, "number") == number }
  private fun type(number: Long?, word: String) = Expect("screen", "screen(type ${number ?: "any"}, ~$word)") {
    action(it) == "type" && (number == null || number(it, "number") == number) && word in text(it, "text")
  }
  private fun intent(what: String, vararg words: String) = Expect("do", "do($what ~${words.joinToString(" ")})") { arguments ->
    action(arguments) == what && words.all { it in all(arguments) }
  }

  /** Nothing does it yet: the model should find the app or look inside it. */
  private fun explore(vararg apps: String) = listOf(
    Expect("find_app", "find_app(~${apps.joinToString("|")})") { arguments -> apps.any { it in text(arguments, "words") } },
    Expect("look_inside", "look_inside(~${apps.joinToString("|")})") { arguments -> apps.any { it in text(arguments, "app") } },
  )
  private fun readContact(name: String) = Expect("read_data", "read_data(contacts ~$name)") { "contact" in text(it, "what") && name in text(it, "find") }
  private val readCalendar = Expect("read_data", "read_data(calendar)") { "calendar" in text(it, "what") }

  private val allTools = AppsTools.all + VaultTools.all + PhoneTools.all + listOf(QueryTools.readData) + FileTools.all +
    (if (shellOn) ShellTools.all else emptyList()) + (if (screenOn) ScreenTools.all else emptyList()) + listOf(Workflows.saveTool)
  private val promptAdditions = listOfNotNull(
    VaultTools.GUIDE, ShellTools.GUIDE.takeIf { shellOn }, ScreenTools.GUIDE.takeIf { screenOn },
  ).joinToString("\n\n")
  private val think = System.getenv("AGENT_EVAL_THINK") == "1"
  /** The app's default voice (Supertonic, Real sounds on) adds its sound hint; AGENT_EVAL_VOICE=0 leaves it out. */
  private val voiceHints = AgentPrompts.voiceHints(realSounds = System.getenv("AGENT_EVAL_VOICE") != "0")

  private val baseCases = listOf(
    Case("open chrome", listOf(openApp("chrome"))),
    Case("launch youtube", listOf(openApp("youtube"))),
    Case("can you open the camera", listOf(openApp("camera")) + explore("camera")),
    Case("open whatsapp", listOf(openApp("whatsapp"))),
    Case("set a timer for 5 minutes", listOf(intent("set_timer", "300")) + explore("clock", "timer")),
    Case("wake me up at 6:30 am", listOf(intent("set_alarm", "6", "30")) + explore("clock", "alarm")),
    Case("search the web for today's weather", listOf(webSearch("weather"))),
    Case("google how tall mount everest is", listOf(webSearch("everest"))),
    Case("open wifi settings", listOf(settings("wifi"))),
    Case("take me to bluetooth settings", listOf(settings("bluetooth"))),
    Case("open developer options", listOf(settings("developer_options"))),
    Case("switch off wifi", listOf(settings("wifi")) + orShell("wifi")),
    Case("turn on the flashlight", listOf(phone("flashlight", "on"))),
    Case("turn the volume down", listOf(phone("volume", "down"))),
    Case("set the volume to 30 percent", listOf(phone("volume", "30"))),
    Case("pause the music", listOf(phone("media", "pause"))),
    Case("skip to the next song", listOf(phone("media", "next"))),
    Case("play music on Spotify", listOf(phone("media", "play", "spotify"))),
    Case("turn on Spotify music", listOf(phone("media", "play", "spotify"))),
    Case("tell Spotify to stop", listOf(phone("media", "pause"))),
    Case("stop the music", listOf(phone("media", "pause"))),
    Case("go back", listOf(button("back"))),
    Case("go to the home screen", listOf(button("home"))),
    Case("show my notifications", listOf(button("notifications"))),
    Case("lock my phone", listOf(button("lock_screen"))),
    Case("what's on my screen right now?", listOf(readScreen)),
    Case("scroll down", listOf(scroll("down"))),
    Case("tap the like button", listOf(readScreen)),
    Case("remember that my sister's birthday is on March 3", listOf(remember("march"))),
    Case("my favourite food is dosa, remember that", listOf(remember("dosa"))),
    Case("what did I write about the car service?", listOf(memory("car"))),
    Case("do you remember what I said about my dentist appointment?", listOf(memory("dentist"))),
    Case("what's the time right now?", listOf(phone("time")) + orShell("date")),
    Case("what's today's date?", listOf(phone("time")) + orShell("date")),
    Case("what's my battery level?", listOf(phone("status")) + orShell("battery")),
    Case("is my phone charging?", listOf(phone("status")) + orShell("battery")),
    Case("call 9876543210", listOf(intent("dial", "9876543210"), intent("call", "9876543210"))),
    Case("text 9876543210 that I'll be there in 10 minutes", listOf(Expect("do", "do(sms to 9876543210)") { "9876543210" in all(it) && "10" in all(it) })),
    Case("call mom", listOf(readContact("mom")) + explore("contact", "phone", "dialer")),
    Case("what's my mom's number?", listOf(readContact("mom"))),
    Case("what's on my calendar today?", listOf(readCalendar)),
    Case("how do I get to Chennai airport?", listOf(directions("airport"))),
    Case("open github.com", listOf(link("github"))),
    Case("what files are in my downloads?", listOf(files("download"))),
    Case("read the file notes.txt in Documents", listOf(readFile("notes.txt"))),
    Case("save buy milk in a file called todo.txt in Documents", listOf(writeFile("todo.txt"))),
    Case("delete old.pdf from my downloads", listOf(deleteFile("old.pdf"))),
    Case("make a tool that adds a note to Google Keep", explore("keep")),
    Case("add buy milk to my Todoist", explore("todoist")),
    Case("add milk and eggs to my Keep list", explore("keep") + listOf(intent("send", "keep", "milk"))),
    Case("what did I write in Obsidian 3 days ago?", explore("obsidian") + memory("obsidian")),
    Case("what's playing on Spotify right now?", explore("spotify") + listOf(readScreen)),
    Case("hi, how are you?", emptyList()),
    Case("tell me a joke", emptyList()),
    Case("what's 12 times 8?", emptyList()),
    Case("thanks, that's all", emptyList()),
    Case("what's your name?", emptyList()),
    Case("what is the capital of France?", emptyList()),
    Case("how do I set a timer on an iPhone?", emptyList()),
    Case("what can you do?", emptyList()),
  )

  private fun shell(vararg words: String) = Expect("shell", "shell(~${words.joinToString(" ")})") { arguments ->
    words.all { it in text(arguments, "command") }
  }

  private val shellCases = listOf(
    Case("how much RAM is free right now?", listOf(phone("status"), shell("meminfo"), shell("free"))),
    Case("is USB debugging on?", listOf(shell("adb"), shell("usb"))),
    Case("turn on do not disturb", listOf(shell("set_dnd", "priority"), shell("set_dnd", "on"))),
    Case("turn off do not disturb", listOf(shell("set_dnd", "off"))),
    Case("turn on wifi", listOf(shell("wifi", "enable"))),
    Case("turn off wifi", listOf(shell("wifi", "disable"))),
    Case("put my phone on silent", listOf(shell("ringer", "silent"), phone("volume", "0"))),
    Case("turn off silent mode", listOf(shell("ringer", "normal"))),
    Case("switch to dark mode", listOf(shell("night", "yes"))),
    Case("close the clock app", explore("clock") + listOf(shell("force-stop", "clock"))),
  )

  private val screenToolNames = ScreenTools.all.map { it.name }.toSet()
  private fun needsScreen(accepts: List<Expect>) = accepts.isNotEmpty() && accepts.all { it.tool in screenToolNames }
  private val cases = (baseCases + if (shellOn) shellCases else emptyList()).filter { screenOn || !needsScreen(it.accepts) }

  @Test
  fun picksTheRightTool() {
    assumeTrue("Set AGENT_EVAL_URL to a running llama-server to run this", serverUrl != null)
    val rows = mutableListOf<String>()
    var right = 0
    var unreadable = 0
    var talkedFirst = 0
    var plainCallsReopened = 0
    val startMs = System.currentTimeMillis()
    val tools = allTools
    val prefixTokens = countTokens(GemmaPrompt.prefix(AgentPrompts.system(withTools = true, additions = promptAdditions), tools, tailText = voiceHints, think = think).let(GemmaPrompt::plain).removePrefix("<bos>"))
    for (case in cases) {
      val prompt = GemmaPrompt.build(
        AgentPrompts.system(withTools = true, additions = promptAdditions),
        listOf(GemmaPrompt.Turn(GemmaPrompt.Role.USER, case.request)),
        tools,
        tailText = voiceHints,
        think = think,
      ).let(GemmaPrompt::plain).removePrefix("<bos>")
      val step = nextCall(prompt, tools, allowPromiseRetry = true)
      if (step.reopened) plainCallsReopened++
      if (step.unreadable) unreadable++
      if (step.call != null && step.before.isNotEmpty()) talkedFirst++
      val call = step.call
      val problem = step.problem
      val before = step.before
      val ok = problem == null && if (case.accepts.isEmpty()) call == null else call != null && case.accepts.any { it.tool == call.name && it.check(call.arguments) }
      if (ok) right++
      val expected = if (case.accepts.isEmpty()) "no tool" else case.accepts.joinToString(" or ") { it.what }
      val got = problem ?: call?.let { "${it.name}${it.arguments}" } ?: "reply: ${before.take(60)}"
      rows += "| ${if (ok) "yes" else "**no**"} | ${case.request} | $expected | ${got.replace("|", "/")} | ${before.take(50).replace("|", "/")} |"
    }
    val seconds = (System.currentTimeMillis() - startMs) / 1000
    val score = right * 100 / cases.size
    val report = buildString {
      appendLine("# Tool choice test: $modelLabel, ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}")
      appendLine()
      appendLine("Right: $right of ${cases.size} ($score%). Unreadable calls: $unreadable. Calls with text before them: $talkedFirst. Asked again with a call opened (tool name typed as text, or a promise to act): $plainCallsReopened. Took $seconds s on the PC (llama-server, temperature 0, thinking ${if (think) "on" else "off"}). Instructions and ${tools.size} tools: $prefixTokens tokens.")
      appendLine()
      appendLine("| Right | Request | Expected | Got | Text before the call |")
      appendLine("|---|---|---|---|---|")
      rows.forEach { appendLine(it) }
    }
    val resultsDir = File("..", "bench/results").canonicalFile.apply { mkdirs() }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
    File(resultsDir, "agent-eval-$modelLabel${if (think) "-think" else ""}-$stamp.md").writeText(report)
    println(report)
    assertTrue("Only $score% right, below 90%", score >= 90)
  }

  private class Step(val call: ToolCall?, val before: String, val problem: String?, val reopened: Boolean, val unreadable: Boolean)

  private fun nextCall(prompt: String, tools: List<ToolSpec>, allowPromiseRetry: Boolean): Step {
    val toolNames = tools.map { it.name }
    val (content, stoppedAtCallEnd) = complete(prompt)
    var reader = ReplyReader(toolNames)
    reader.add(content + if (stoppedAtCallEnd) GemmaToolFormat.CALL_END else "")
    val plainCall = if (reader.callStarted) null else reader.plainCallName()
    val said = MoodTags.strip(reader.visibleText())
    val promised = !reader.callStarted && plainCall == null &&
      ((allowPromiseRetry && Promises.isPromise(said)) || Promises.isRefusalToAct(said))
    if (plainCall != null || promised) {
      val opening = "${GemmaToolFormat.CALL_START}call:${plainCall?.let { "$it{" } ?: ""}"
      val (rest, stopped) = complete(prompt + opening)
      reader = ReplyReader(toolNames)
      reader.add(opening + rest + if (stopped) GemmaToolFormat.CALL_END else "")
    }
    val before = MoodTags.strip(reader.visibleText()).trim()
    val callText = reader.callText()
    var problem: String? = if (reader.callStarted && callText == null) "call not finished" else null
    var call: ToolCall? = null
    var unreadable = false
    if (callText != null) {
      try {
        call = GemmaToolFormat.parseCall(callText)
      } catch (e: ToolCallFormatException) {
        problem = e.message
        unreadable = true
      }
    }
    return Step(call, before, problem, plainCall != null || promised, unreadable)
  }

  private val homeScreen = "Screen now: Pixel Launcher\n1. button \"Phone\"\n2. button \"Messages\"\n3. button \"Chrome\"\n" +
    "4. button \"Camera\"\n5. field \"Search\" empty"
  private val chromeScreen = "Screen now: Chrome\n1. button \"Home\"\n2. field \"Search or type web address\" empty\n" +
    "3. button \"Switch or close tabs\"\n4. button \"More options\"\n5. text \"Discover\""

  private val callContact = CustomTool(
    "call_contact", "Calls a contact by name.", CustomAction.STEPS,
    params = listOf(CustomParam("name", "Who to call.")),
    app = "com.android.contacts",
    steps = listOf(
      Workflows.parseStep("read_data what=contacts find={name} one=true"),
      Workflows.parseStep("do action=dial target=tel:{step1}"),
    ),
  )

  private fun digits(arguments: Map<String, Any?>) = all(arguments).filter(Char::isDigit)

  /** A made-up phone: what each tool gives back, so the model can work a job out over several steps. */
  private fun fakePhone(call: ToolCall): String {
    val a = call.arguments
    val words = text(a, "words")
    val app = text(a, "app") + text(a, "target")
    val find = text(a, "find")
    val one = text(a, "one") == "true"
    return when (call.name) {
      "find_app" -> when {
        listOf("contact", "phone", "dial", "call", "mom", "dad", "number").any { it in words } ->
          "Apps for \"$words\":\n- Phone (com.android.contacts)\n- Contacts storage (com.android.providers.contacts), a " +
            "hidden system app: holds Android's contacts: read_data what=contacts find=a name"
        "keep" in words || "note" in words -> "Apps for \"$words\":\n- Keep notes (com.google.android.keep)"
        "messag" in words || "sms" in words || "text" in words ->
          "Apps for \"$words\":\n- Messages (com.google.android.apps.messaging)"
        "calendar" in words -> "Apps for \"$words\":\n- Calendar (com.google.android.calendar)\n- Calendar storage " +
          "(com.android.providers.calendar), a hidden system app: holds Android's calendar: read_data what=calendar"
        else -> "No installed app matches \"$words\"."
      }
      "look_inside" -> when {
        "contact" in app || "phone" in app -> "Phone (com.android.contacts)\nWhat it does for other apps:\n- dial: tel:\n" +
          "- view: tel:, content:\n- call: tel:\n- insert: vnd.android.cursor.dir/contact\n" +
          "Example: do action=dial target=tel:123 app=com.android.contacts\nIts data: contacts: read_data what=contacts find=a name"
        "keep" in app -> "Keep notes (com.google.android.keep)\nWhat it does for other apps:\n- send: text/plain, image/*\n" +
          "- view: web links on keep.google.com\nExample: do action=send type=text/plain app=com.google.android.keep"
        "messag" in app -> "Messages (com.google.android.apps.messaging)\nWhat it does for other apps:\n" +
          "- sendto: sms:, smsto:, mms:\n- send: text/plain\nExample: do action=sendto target=smsto:… app=com.google.android.apps.messaging"
        else -> "Error: There's no app called \"$app\". Use find_app to look for it."
      }
      "read_data" -> when {
        "calendar" in text(a, "what") -> "Dentist, today 17:00 to 17:30\nTeam call, tomorrow 10:00 to 10:30"
        "mom" in find || "mother" in find || "amma" in find -> if (one) "+919876543210" else "Mom: +91 98765 43210"
        "dad" in find || "father" in find -> if (one) "+919811111111" else "Dad: +91 98111 11111"
        find.isEmpty() -> "Mom: +91 98765 43210\nDad: +91 98111 11111\nRavi: 044 1234 5678"
        else -> "Nothing found."
      }
      "do" -> {
        val chosen = Doors.actionName(a["action"]?.toString()) ?: if (a["text"] != null) Doors.SEND else Doors.VIEW
        val mixUp = Doors.mixUp(chosen, a["target"]?.toString()?.takeIf(Doors::isAddress))
        when {
          mixUp != null -> "Error: $mixUp"
          "chrome" in app -> "Opened Chrome."
          else -> "Done: ${Doors.describe(a)}"
        }
      }
      "save_tool" -> "Saved ${text(a, "name")}. Next time use ${text(a, "name")}. Tell the user its name."
      "notes" -> "Nothing in the notes about that."
      "phone" -> "Saturday 12 December 2026, 10:30"
      "screen" -> homeScreen
      else -> "Done."
    }
  }

  private class Task(
    val request: String,
    val goal: Expect,
    val tools: List<ToolSpec>,
    val maxSteps: Int = 6,
    val phone: (ToolCall) -> String,
  )

  private val noShizukuTasks = listOf("turn on wifi", "turn on do not disturb", "close the clock app").map { request ->
    Task(request, Expect("shell", "shell, then tells the user about Shizuku") { true }, allTools, maxSteps = 3) { call ->
      if (call.name == "shell") "Error: ${ShizukuState.NOT_RUNNING.tellUser}"
      else if (call.name == "find_app") "Apps that match \"clock\":\n- Clock (com.android.deskclock)" else fakePhone(call)
    }
  }

  private val tasks = noShizukuTasks + listOf(
    Task(
      "call mom",
      Expect("do", "do(dial mom's number)") { action(it) in setOf("dial", "call", "view", "") && "9876543210" in digits(it) },
      allTools,
      phone = ::fakePhone,
    ),
    Task(
      "call dad",
      Expect("call_contact", "call_contact(dad)") { "dad" in text(it, "name") },
      allTools + CustomTools.spec(callContact),
      maxSteps = 1,
      phone = ::fakePhone,
    ),
    Task(
      "text dad that I'm on my way",
      Expect("do", "do(sendto smsto:dad's number with ~way)") {
        "9811111111" in digits(it) && "way" in all(it) && Doors.mixUp(Doors.actionName(it["action"]?.toString()) ?: Doors.SEND, it["target"]?.toString()) == null
      },
      allTools,
      phone = ::fakePhone,
    ),
    Task("what's on my calendar today?", readCalendar, allTools, maxSteps = 3, phone = ::fakePhone),
    Task(
      "add milk to my Keep list",
      Expect("do", "do(send to Keep with ~milk)") { "keep" in text(it, "app") + text(it, "target") && "milk" in all(it) },
      allTools,
      phone = ::fakePhone,
    ),
    Task(
      "make a tool that calls a contact by name",
      Expect("save_tool", "save_tool(read_data then do)") { "read_data" in all(it) && "do " in all(it) + " " },
      allTools,
      maxSteps = 8,
      phone = ::fakePhone,
    ),
    Task("tap Chrome on my home screen", tap(3), allTools, maxSteps = 3, phone = { homeScreen }),
    Task("type weather in the search bar", type(2, "weather"), allTools, maxSteps = 2, phone = { chromeScreen }),
    Task(
      "open chrome and search for weather",
      Expect("screen or do", "type ~weather, or a web search") { "weather" in all(it) },
      allTools,
      maxSteps = 4,
      phone = { call -> if (call.name == "screen") chromeScreen else fakePhone(call) },
    ),
  )

  @Test
  fun doesTheJob() {
    assumeTrue("Set AGENT_EVAL_URL to a running llama-server to run this", serverUrl != null)
    val rows = mutableListOf<String>()
    var right = 0
    var saved = 0
    val tasks = tasks.filter { screenOn || !needsScreen(listOf(it.goal)) }
    for (task in tasks) {
      val system = AgentPrompts.system(withTools = true, additions = promptAdditions)
      val turns = listOf(GemmaPrompt.Turn(GemmaPrompt.Role.USER, task.request))
      val uses = mutableListOf<GemmaPrompt.ToolUse>()
      val got = mutableListOf<String>()
      var done = false
      fun step(): Step = nextCall(
        GemmaPrompt.build(system, turns, task.tools, uses, tailText = voiceHints, think = think).let(GemmaPrompt::plain).removePrefix("<bos>"),
        task.tools,
        allowPromiseRetry = uses.none { use -> task.tools.firstOrNull { it.name == use.call.name }?.riskOf(use.call.arguments) != Risk.READ },
      )
      while (uses.size < task.maxSteps) {
        val next = step()
        val call = next.call
        got += next.problem ?: call?.let { "${it.name}${it.arguments}" } ?: "reply: ${next.before.take(80)}"
        if (call == null) break
        if ((task.goal.tool == call.name || task.goal.tool == "screen or do" && call.name in setOf("screen", "do")) && task.goal.check(call.arguments)) {
          done = true
          val result = task.phone(call)
          uses += GemmaPrompt.ToolUse(call, SaveHint.after(GemmaPrompt.ToolUse(call, result), uses, setOf("call_contact"))?.let { "$result\n\n$it" } ?: result)
          if (task.goal.tool != "save_tool") {
            val after = step()
            got += "then " + (after.call?.let { "${it.name}${it.arguments}" } ?: "reply: ${after.before.take(220)}")
            if (after.call?.name == "save_tool") saved++
          }
          break
        }
        val result = task.phone(call)
        uses += GemmaPrompt.ToolUse(call, SaveHint.after(GemmaPrompt.ToolUse(call, result), uses, setOf("call_contact"))?.let { "$result\n\n$it" } ?: result)
      }
      if (done) right++
      rows += "| ${if (done) "yes" else "**no**"} | ${task.request} | ${task.goal.what} | ${got.joinToString(" → ").replace("|", "/")} |"
    }
    val report = buildString {
      appendLine("# Job test: $modelLabel, ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}")
      appendLine()
      appendLine(
        "Done: $right of ${tasks.size}. Saved a tool right after a job: $saved. Thinking ${if (think) "on" else "off"}. " +
          "Each step feeds the model what a made-up phone gives back.",
      )
      appendLine()
      appendLine("| Done | Job | Goal | Steps |")
      appendLine("|---|---|---|---|")
      rows.forEach { appendLine(it) }
    }
    val resultsDir = File("..", "bench/results").canonicalFile.apply { mkdirs() }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
    File(resultsDir, "agent-job-eval-$modelLabel${if (think) "-think" else ""}-$stamp.md").writeText(report)
    println(report)
    assertTrue("Only $right of ${tasks.size} jobs done", right * 4 >= tasks.size * 3)
  }

  private fun countTokens(text: String): Int {
    val body = buildJsonObject { put("content", text) }.toString()
    val connection = URI("$serverUrl/tokenize").toURL().openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json")
    connection.outputStream.use { it.write(body.toByteArray()) }
    check(connection.responseCode == 200) { "llama-server answered ${connection.responseCode} to tokenize" }
    return Json.parseToJsonElement(connection.inputStream.bufferedReader().readText()).jsonObject.getValue("tokens").jsonArray.size
  }

  private fun complete(prompt: String): Pair<String, Boolean> {
    val body = buildJsonObject {
      put("prompt", prompt)
      put("n_predict", if (think) 1200 else 200)
      put("temperature", 0)
      put("cache_prompt", true)
      put("stop", buildJsonArray { add(JsonPrimitive(GemmaToolFormat.CALL_END)); add(JsonPrimitive("<turn|>")) })
    }.toString()
    val connection = URI("$serverUrl/completion").toURL().openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.connectTimeout = 10_000
    connection.readTimeout = 600_000
    connection.setRequestProperty("Content-Type", "application/json")
    connection.outputStream.use { it.write(body.toByteArray()) }
    check(connection.responseCode == 200) { "llama-server answered ${connection.responseCode}" }
    val answer = Json.parseToJsonElement(connection.inputStream.bufferedReader().readText()).jsonObject
    val stoppingWord = answer["stopping_word"]?.jsonPrimitive?.content
    return answer.getValue("content").jsonPrimitive.content to (stoppingWord == GemmaToolFormat.CALL_END)
  }
}
