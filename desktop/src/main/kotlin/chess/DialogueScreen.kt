package chess

import androidx.compose.foundation.background
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Component
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.serialization.json.JsonObject

@Composable
internal fun BoardCommentary(
    controller: DialogueController,
    game: Game,
    events: List<JsonObject>,
    automatic: Boolean,
    onAutomaticChange: (Boolean) -> Unit,
    onSettings: () -> Unit,
) {
    val reply = controller.latestGameReply?.takeIf { it.first == game.id }?.second
    var message by remember(game.id) { mutableStateOf("") }
    var pending by remember(game.id) { mutableStateOf(false) }
    LaunchedEffect(controller.busy) {
        if (!controller.busy && pending) {
            if (controller.status == null) message = ""
            pending = false
        }
    }
    Column(Modifier.fillMaxWidth().background(Panel, Shape).padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("SCP-1875 commentary", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (controller.isLoaded) {
                TextButton({ onAutomaticChange(!automatic) }) {
                    Text(if (automatic) "Auto on" else "Auto off", fontSize = 12.sp)
                }
            } else {
                TextButton(onSettings) { Text("Set up model", fontSize = 12.sp) }
            }
        }
        val text = when {
            !controller.isLoaded && controller.busy -> controller.status.orEmpty()
            !controller.isLoaded -> "Load a model to enable commentary."
            controller.generating -> "Generating commentary…"
            controller.failed -> controller.status.orEmpty()
            else -> reply?.dialogue ?: if (automatic) "I’ll have a word after my move." else "Ask about this position."
        }
        val replyScroll = rememberScrollState()
        LaunchedEffect(text) { replyScroll.scrollTo(0) }
        Box(Modifier.widthIn(min = 128.dp).fillMaxWidth().height(if (controller.isLoaded) 64.dp else 36.dp)) {
            Column(Modifier.fillMaxSize().verticalScroll(replyScroll).padding(end = 12.dp)) {
                Text(text, color = if (controller.failed && controller.isLoaded) MaterialTheme.colors.error else Muted,
                    fontSize = 13.sp)
            }
            if (replyScroll.maxValue > 0) {
                VerticalScrollbar(rememberScrollbarAdapter(replyScroll),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
        if (controller.isLoaded) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(message, { if (it.length <= 4096) message = it }, placeholder = { Text("Ask about the game") },
                    modifier = Modifier.weight(1f), singleLine = true, enabled = !controller.busy)
                if (controller.generating) TextButton(controller::cancel) { Text("Cancel") }
                else TextButton({
                    pending = true
                    controller.respond(message.trim(), game.humanSource, game, events)
                }, enabled = !controller.busy && message.isNotBlank()) { Text("Send") }
            }
        }
    }
}

@Composable
internal fun DialogueScreen(
    controller: DialogueController,
    owner: Component,
    player: String,
    game: Game?,
    events: List<JsonObject>,
    onBack: () -> Unit,
) {
    val settings = controller.document.settings
    val memory = controller.document.profile(player)
    val busy = controller.busy
    var path by remember(settings.modelPath) { mutableStateOf(settings.modelPath) }
    var threads by remember(settings.workers) { mutableStateOf(settings.workers.toString()) }
    var prompt by remember(settings.prompt) { mutableStateOf(settings.prompt) }
    var message by remember { mutableStateOf("") }
    val turnCount = memory.archivedTurns + memory.exchanges.size
    var sentAt by remember { mutableStateOf<Long?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val transcript = rememberLazyListState()

    LaunchedEffect(turnCount, busy) {
        if (!busy) {
            if (sentAt?.let { turnCount > it } == true) message = ""
            sentAt = null
        }
    }
    LaunchedEffect(turnCount) {
        if (memory.exchanges.isNotEmpty()) transcript.scrollToItem(memory.exchanges.lastIndex)
    }

    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(onBack) { Text("← Back") }
        Text("SCP-1875 dialogue", fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
        Text(game?.let { "Game #${it.id} · ${it.moves.size} plies · $player" } ?: "Conversation with $player",
            color = Muted, fontSize = 14.sp)

        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(.85f).fillMaxHeight().background(Panel, Shape)
                .verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Model settings", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(path, { path = it }, label = { Text("Granite or Qwen GGUF path") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), enabled = !busy)
                OutlinedButton({
                    val chooser = JFileChooser().apply {
                        dialogTitle = "Choose a Granite or Qwen GGUF"
                        fileFilter = FileNameExtensionFilter("GGUF model", "gguf")
                    }
                    if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) path = chooser.selectedFile.absolutePath
                }, enabled = !busy) { Text("Browse") }
                OutlinedTextField(threads, { if (it.length <= 2 && it.all(Char::isDigit)) threads = it },
                    label = { Text("CPU workers · 0 for automatic") }, singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(prompt, { if (it.length <= 8192) prompt = it }, label = { Text("System prompt") },
                    minLines = 4, maxLines = 8, enabled = !busy, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ controller.savePrompt(prompt) },
                        enabled = controller.initialized && !busy && prompt.isNotBlank() && prompt != settings.prompt) {
                        Text("Save prompt")
                    }
                    TextButton({
                        if (settings.prompt == DEFAULT_DIALOGUE_PROMPT) {
                            prompt = DEFAULT_DIALOGUE_PROMPT
                        } else {
                            controller.restoreDefaultPrompt()
                        }
                    }, enabled = controller.initialized && !busy &&
                        (prompt != DEFAULT_DIALOGUE_PROMPT || settings.prompt != DEFAULT_DIALOGUE_PROMPT)) {
                        Text("Restore default prompt")
                    }
                }
                Button({ controller.load(DialogueSettings(path.trim(), threads.toInt(), prompt)) },
                    enabled = controller.initialized && !busy && path.isNotBlank() &&
                        (threads.toIntOrNull()?.let { it in 0..64 } == true) && prompt.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()) { Text(if (controller.isLoaded) "Reload model" else "Load model") }
                TextButton({ confirmClear = true }, enabled = !busy && memory.exchanges.isNotEmpty()) {
                    Text("Clear conversation")
                }
            }

            Column(Modifier.weight(1.15f).fillMaxHeight().background(Panel, Shape).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Conversation", fontWeight = FontWeight.SemiBold)
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = transcript,
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (memory.exchanges.isEmpty()) item { Text("Load a model to discuss the current game.", color = Muted) }
                    items(memory.exchanges) { turn ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(turn.question, color = Muted)
                            Text(turn.reply.dialogue)
                            Text("${turn.reply.mood} · ${turn.reply.reaction}", color = Mint, fontSize = 12.sp)
                            Divider(color = Muted.copy(alpha = .2f))
                        }
                    }
                }
                controller.status?.let {
                    Text(it, color = if (controller.failed) MaterialTheme.colors.error else Muted, fontSize = 13.sp)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(message, { if (it.length <= 4096) message = it }, label = { Text("Message") },
                        enabled = controller.isLoaded && !busy, modifier = Modifier.weight(1f), maxLines = 3)
                    if (controller.generating) TextButton(controller::cancel) { Text("Cancel") }
                    else Button({
                        sentAt = turnCount
                        controller.respond(message.trim(), player, game, events)
                    }, enabled = controller.isLoaded && !busy && message.isNotBlank()) { Text("Send") }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear this conversation?") },
            confirmButton = {
                TextButton({ confirmClear = false; controller.clear(player) }) { Text("Clear") }
            }, dismissButton = { TextButton({ confirmClear = false }) { Text("Keep") } })
    }
}
