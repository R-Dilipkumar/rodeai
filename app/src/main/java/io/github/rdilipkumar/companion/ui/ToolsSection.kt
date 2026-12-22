package io.github.rdilipkumar.companion.ui

import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rdilipkumar.companion.agent.ApprovalRequest
import io.github.rdilipkumar.companion.agent.BrainState
import io.github.rdilipkumar.companion.agent.tools.Need
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.connectors.custom.CustomAction
import io.github.rdilipkumar.companion.connectors.custom.CustomParam
import io.github.rdilipkumar.companion.connectors.custom.CustomTool
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.custom.CustomToolsConnector
import io.github.rdilipkumar.companion.connectors.custom.Workflows
import io.github.rdilipkumar.companion.settings.ToolConfig
import kotlinx.coroutines.launch

private const val SEARCH_FROM = 6

@Composable
fun ToolsSection(viewModel: CompanionViewModel, isMet: (Need) -> Boolean, setUp: (Need) -> Unit) {
  val configs by viewModel.toolConfigs.collectAsStateWithLifecycle()
  val connectorChoices by viewModel.settings.connectorChoices.collectAsStateWithLifecycle()
  val developer by viewModel.settings.developerUnlocked.collectAsStateWithLifecycle()
  val customTools by viewModel.customTools.collectAsStateWithLifecycle()
  val customError by viewModel.customToolsError.collectAsStateWithLifecycle()
  val brain by viewModel.brain.collectAsStateWithLifecycle()
  var editing by remember { mutableStateOf<CustomTool?>(null) }
  var makingByHand by rememberSaveable { mutableStateOf(false) }
  var asking by rememberSaveable { mutableStateOf(false) }
  var recording by rememberSaveable { mutableStateOf(false) }
  var showBuiltIn by rememberSaveable { mutableStateOf(false) }
  var query by rememberSaveable { mutableStateOf("") }
  val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
  fun matches(text: String) = words.all { it in text.lowercase() }

  SectionTitle(
    "Your tools",
    "Show the app a job once, like calling your mom, and it can do it from then on.",
  )
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Button(onClick = { recording = true }) { Text("Record") }
    OutlinedButton(onClick = { asking = true }, enabled = brain is BrainState.Ready) { Text("Ask") }
    OutlinedButton(onClick = { makingByHand = true }) { Text("Make one by hand") }
  }
  if (brain !is BrainState.Ready) Text("Load a model first (Settings › Models).", fontSize = 12.sp, color = harness.ink2)
  customError?.let { Text(it, color = harness.heavy, fontSize = 13.sp) }
  if (customTools.size >= SEARCH_FROM) {
    OutlinedTextField(
      value = query,
      onValueChange = { query = it },
      label = { Text("Search your tools") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
  if (customTools.isEmpty()) {
    Text("None yet. Tap Record and do it once.", fontSize = 13.sp, lineHeight = 18.sp, color = harness.ink2)
  }
  customTools
    .filter { custom -> matches("${custom.name} ${custom.description} ${CustomTools.appOf(custom)} ${CustomTools.plainSteps(custom).joinToString(" ")}") }
    .sortedBy { it.name }
    .forEach { custom ->
      SurfaceCard(padded = false) {
        ToolRow(
          viewModel = viewModel,
          tool = viewModel.toolFor(custom),
          config = configs[custom.name] ?: ToolConfig(),
          enabled = true,
          developer = false,
          onEdit = { editing = custom },
          steps = CustomTools.plainSteps(custom),
          app = CustomTools.appOf(custom).takeIf { it.isNotBlank() }?.let(viewModel::appLabel),
        )
      }
    }

  SectionTitle(
    "Built-in tools",
    "What your tools are made of.",
  )
  OutlinedButton(onClick = { showBuiltIn = !showBuiltIn }) { Text(if (showBuiltIn) "Hide built-in tools" else "Show built-in tools") }
  if (showBuiltIn) {
    viewModel.connectors.all.forEach { connector ->
      val connectorOn = connectorChoices[connector.id] ?: connector.onByDefault
      val tools = connector.tools.filter { tool -> customTools.none { it.name == tool.spec.name } }
      if (tools.isEmpty()) return@forEach
      SurfaceCard(padded = false) {
        Column(Modifier.padding(bottom = 6.dp)) {
          val onCount = tools.count { (configs[it.spec.name] ?: ToolConfig()).isOn(it.spec) }
          ConnectorHeader(
            title = connector.title,
            description = connector.description,
            counts = if (connectorOn) "$onCount of ${tools.size} on" else "Off",
            on = connectorOn,
            onSwitch = { viewModel.setConnectorOn(connector.id, it) },
            unmet = tools.flatMap { it.spec.needs }.toSet().filterNot(isMet),
            setUp = setUp,
            switchable = connector !is CustomToolsConnector,
          )
          tools.forEach { tool ->
            HorizontalDivider(color = harness.line)
            ToolRow(
              viewModel = viewModel,
              tool = tool,
              config = configs[tool.spec.name] ?: ToolConfig(),
              enabled = connectorOn,
              developer = developer,
              onEdit = null,
            )
          }
        }
      }
    }
  }

  if (recording) RecordDialog(viewModel) { recording = false }
  if (asking) NewToolDialog(viewModel) { asking = false }
  if (makingByHand || editing != null) {
    ToolEditor(viewModel = viewModel, start = editing) {
      makingByHand = false
      editing = null
    }
  }
}

/** Asks the chat to make a tool: it finds the app, tries a way, and saves what worked. */
@Composable
private fun NewToolDialog(viewModel: CompanionViewModel, onClose: () -> Unit) {
  var what by rememberSaveable { mutableStateOf("") }
  var problem by remember { mutableStateOf<String?>(null) }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text("New tool") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          "Say what it should do. The chat works it out.",
          fontSize = 13.sp,
          lineHeight = 18.sp,
        )
        OutlinedTextField(
          value = what,
          onValueChange = { what = it },
          label = { Text("Like: calls a contact by name") },
          modifier = Modifier.fillMaxWidth(),
        )
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
      }
    },
    confirmButton = {
      TextButton(enabled = what.isNotBlank(), onClick = {
        problem = viewModel.askChatToMake(what)
        if (problem == null) onClose()
      }) { Text("Ask the chat") }
    },
    dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
  )
}

@Composable
private fun ToolRow(
  viewModel: CompanionViewModel,
  tool: Tool,
  config: ToolConfig,
  enabled: Boolean,
  developer: Boolean,
  onEdit: (() -> Unit)?,
  steps: List<String> = emptyList(),
  app: String? = null,
) {
  var open by rememberSaveable(tool.spec.name) { mutableStateOf(false) }
  var confirmDelete by remember { mutableStateOf(false) }
  val description = config.description ?: tool.spec.description
  Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      val on = config.isOn(tool.spec)
      Tile(icon = HarnessIcons.Tool, bg = if (on && enabled) harness.accentSoft else harness.free, fg = if (on && enabled) harness.accent else harness.ink2)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(tool.spec.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace, color = harness.ink)
        Text(description, fontSize = 12.sp, lineHeight = 17.sp, color = harness.ink2, maxLines = if (open) Int.MAX_VALUE else 2)
        app?.let { Text("Uses $it", fontSize = 11.sp, color = harness.ink2) }
      }
      Switch(checked = on, onCheckedChange = { viewModel.setToolOn(tool.spec.name, it) }, enabled = enabled)
    }
    if (steps.isNotEmpty()) {
      Column(Modifier.padding(top = 6.dp, start = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        steps.forEachIndexed { index, step ->
          Text("${index + 1}. $step", fontSize = 12.sp, lineHeight = 16.sp, color = harness.ink, maxLines = if (open) Int.MAX_VALUE else 1)
        }
      }
    }
    if (!open) return@Column
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(riskWords(tool.spec.risk), style = MaterialTheme.typography.labelMedium)
      if (tool.spec.params.isEmpty()) {
        Text("Takes no values.", style = MaterialTheme.typography.bodySmall)
      } else {
        tool.spec.params.forEach { param ->
          val choices = if (param.choices.isEmpty()) "" else " One of: ${param.choices.joinToString()}."
          Text(
            "${param.name}${if (param.required) "" else " (optional)"}: ${param.description}$choices",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Ask me before it runs", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = config.asksFirst(tool.spec), onCheckedChange = { viewModel.setToolAskFirst(tool.spec.name, it) })
      }
      if (developer) DescriptionEditor(viewModel, tool, config)
      TryTool(viewModel, tool)
      if (onEdit != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = onEdit) { Text("Edit") }
          OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
      }
    }
  }
  if (confirmDelete) {
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text("Delete ${tool.spec.name}?") },
      text = { Text(error ?: "The chat won't be able to use it any more. This can't be undone.") },
      confirmButton = {
        TextButton(onClick = {
          error = viewModel.deleteCustomTool(tool.spec.name)
          if (error == null) confirmDelete = false
        }) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
  }
}

private fun riskWords(risk: Risk): String = when (risk) {
  Risk.READ -> "Only reads: it runs straight away."
  Risk.CHANGE -> "Changes something on the phone."
  Risk.DANGER -> "Can't be undone: it always asks you first."
}

@Composable
private fun DescriptionEditor(viewModel: CompanionViewModel, tool: Tool, config: ToolConfig) {
  val builtIn = remember(tool.spec.name) { viewModel.connectors.all.flatMap { it.tools }.first { it.spec.name == tool.spec.name }.spec.description }
  var text by rememberSaveable(tool.spec.name, config.description) { mutableStateOf(config.description ?: builtIn) }
  OutlinedTextField(
    value = text,
    onValueChange = { text = it },
    label = { Text("What the chat reads (developer)") },
    modifier = Modifier.fillMaxWidth(),
  )
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    FilledTonalButton(
      onClick = { viewModel.setToolDescription(tool.spec.name, text.trim().takeIf { it.isNotEmpty() && it != builtIn }) },
    ) { Text("Save") }
    if (config.description != null) {
      OutlinedButton(onClick = { viewModel.setToolDescription(tool.spec.name, null) }) { Text("Reset") }
    }
  }
}

/** Fields for the tool's values and a button that runs it now, with the same checks as when the chat uses it. */
@Composable
private fun TryTool(viewModel: CompanionViewModel, tool: Tool) {
  val scope = rememberCoroutineScope()
  val values = remember(tool.spec.name) { mutableStateMapOf<String, String>() }
  var result by remember(tool.spec.name) { mutableStateOf<String?>(null) }
  var running by remember { mutableStateOf(false) }
  tool.spec.params.forEach { param ->
    OutlinedTextField(
      value = values[param.name].orEmpty(),
      onValueChange = { values[param.name] = it },
      label = { Text(param.name) },
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
  OutlinedButton(
    enabled = !running,
    onClick = {
      running = true
      scope.launch {
        result = viewModel.tryTool(tool, values.toMap())
        running = false
      }
    },
  ) { Text(if (running) "Running…" else "Try it now") }
  result?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) } }
}

@Composable
internal fun ApprovalBar(viewModel: CompanionViewModel) {
  val approval by viewModel.approvals.pending.collectAsStateWithLifecycle()
  val activity = LocalContext.current as? Activity
  fun allow(request: ApprovalRequest, always: Boolean = false) {
    viewModel.answerApproval(request.id, true, always)
    if (request.stepAside) activity?.moveTaskToBack(true)
  }
  // One with options has its own screen, see CardActivity.
  approval?.takeIf { it.options.isEmpty() }?.let { request ->
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
      Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(request.question, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { viewModel.answerApproval(request.id, false) }) { Text("Don't") }
          if (request.canAlwaysAllow) OutlinedButton(onClick = { allow(request, always = true) }) { Text("Always allow") }
          Button(onClick = { allow(request) }) { Text("Allow") }
        }
      }
    }
  }
}

private class ParamField(name: String, description: String) {
  var name by mutableStateOf(name)
  var description by mutableStateOf(description)
  fun toParam() = CustomParam(name.trim(), description.trim())
}

/**
 * Makes a tool by hand, or edits [start]. A tool is steps; a tool saved by an earlier version as one command or link
 * keeps its command, which can still be edited.
 */
@Composable
private fun ToolEditor(viewModel: CompanionViewModel, start: CustomTool?, onClose: () -> Unit) {
  val editingName = start?.name
  val action = start?.action ?: CustomAction.STEPS
  var name by rememberSaveable { mutableStateOf(start?.name.orEmpty()) }
  var description by rememberSaveable { mutableStateOf(start?.description.orEmpty()) }
  var template by rememberSaveable { mutableStateOf(start?.template.orEmpty()) }
  var app by rememberSaveable { mutableStateOf(start?.app.orEmpty()) }
  var stepsText by rememberSaveable { mutableStateOf(start?.steps.orEmpty().joinToString("\n", transform = Workflows::formatStep)) }
  val params = remember { mutableStateListOf<ParamField>().apply { start?.params?.forEach { add(ParamField(it.name, it.description)) } } }
  var saveError by remember { mutableStateOf<String?>(null) }

  val stepParse = remember(stepsText) { runCatching { Workflows.parseSteps(stepsText) } }
  val steps = stepParse.getOrDefault(emptyList())
  val tool = if (action == CustomAction.STEPS) {
    CustomTool(
      name.trim(), description.trim(), action, "",
      Workflows.valuesUsed(steps).map { CustomParam(it, "The ${it.replace('_', ' ')}.") }, app.trim(), steps,
    )
  } else {
    CustomTool(name.trim(), description.trim(), action, template.trim(), params.map { it.toParam() }, app.trim())
  }
  val problems = remember(tool, stepParse) {
    listOfNotNull(stepParse.exceptionOrNull()?.message) + viewModel.customToolProblems(tool, editingName)
  }

  Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(Modifier.fillMaxSize()) {
      Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(if (editingName != null) "Edit $editingName" else "Make a tool by hand", style = MaterialTheme.typography.titleLarge)
        Text(
          "Steps in order, one per line. {blanks} are filled in each time.",
          style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(name, { name = it }, label = { Text("Name, like call_contact") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
          description,
          { description = it },
          label = { Text("What it does (the chat reads this)") },
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(app, { app = it }, label = { Text("App it uses, like Phone (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (action == CustomAction.STEPS) {
          OutlinedTextField(
            stepsText,
            { stepsText = it },
            label = { Text("Steps, one per line: tool key=value key=value") },
            supportingText = {
              Text(
                "Like: read_data what=contacts find={name} one=true, then on the next line do action=dial target=tel:{step1}. " +
                  "{step1} is what step 1 gave back; {today} is the date.",
              )
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
          )
          steps.forEachIndexed { index, step -> Text("${index + 1}. ${CustomTools.plainStep(step)}", style = MaterialTheme.typography.bodySmall) }
          if (tool.params.isNotEmpty()) {
            Text("Blanks the chat fills in: ${tool.params.joinToString { it.name }}", style = MaterialTheme.typography.bodySmall)
          }
        } else {
          OutlinedTextField(template, { template = it }, label = { Text("Its command or link") }, modifier = Modifier.fillMaxWidth())
          Text("Blanks the chat fills in", style = MaterialTheme.typography.titleSmall)
          params.forEachIndexed { index, field ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(field.name, { field.name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(0.4f))
              OutlinedTextField(field.description, { field.description = it }, label = { Text("What it is") }, modifier = Modifier.weight(0.6f))
            }
            TextButton(onClick = { params.removeAt(index) }) { Text("Remove ${field.name.ifBlank { "this blank" }}") }
          }
          TextButton(onClick = { params.add(ParamField("", "")) }, enabled = params.size < CustomTools.MAX_PARAMS) { Text("Add a blank") }
        }

        problems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (problems.isEmpty()) {
          Text("Try it before saving:", style = MaterialTheme.typography.titleSmall)
          TryTool(viewModel, viewModel.toolFor(tool))
          // This dialog covers the page, where the question would show.
          ApprovalBar(viewModel)
        }
        saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TextButton(onClick = onClose) { Text("Cancel") }
          Button(
            enabled = problems.isEmpty(),
            onClick = {
              saveError = viewModel.saveCustomTool(tool, editingName)
              if (saveError == null) onClose()
            },
          ) { Text("Save") }
        }
      }
    }
  }
}

@Composable
private fun ConnectorHeader(
  title: String,
  description: String,
  counts: String,
  on: Boolean,
  onSwitch: (Boolean) -> Unit,
  unmet: List<Need>,
  setUp: (Need) -> Unit,
  switchable: Boolean = true,
) {
  Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = harness.ink)
        Text(counts, fontSize = 12.sp, color = harness.ink2)
      }
      if (switchable) Switch(checked = on, onCheckedChange = onSwitch)
    }
    if (description.isNotBlank()) Text(description, fontSize = 12.sp, lineHeight = 17.sp, color = harness.ink2)
    if (on) {
      unmet.forEach { need ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text("Some tools: ${need.missing.replaceFirstChar { it.lowercase() }}", Modifier.weight(1f), fontSize = 12.sp, color = harness.heavy)
          TextButton(onClick = { setUp(need) }) { Text("Set up") }
        }
      }
    }
  }
}
