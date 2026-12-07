package scp1875.analysis.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import chess.Position
import chess.fen
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.filechooser.FileNameExtensionFilter
import scp1875.analysis.*
import scp1875.analysis.ai.AiProvider

fun main() {
    if (System.getProperty("os.name") == "Linux" && System.getProperty("skiko.renderApi").isNullOrBlank() &&
        System.getenv("SKIKO_RENDER_API").isNullOrBlank()) System.setProperty("skiko.renderApi", "SOFTWARE")
    application {
        val scope = rememberCoroutineScope()
        val workspace = remember(scope) { Workspace(scope) }
        DisposableEffect(workspace) { onDispose(workspace::close) }
        LaunchedEffect(workspace) { workspace.initialize() }
        val icon = remember {
            val bytes = checkNotNull(Workspace::class.java.getResourceAsStream("/chess-ception-256.png")).use { it.readBytes() }
            org.jetbrains.skia.Image.makeFromEncoded(bytes).use { BitmapPainter(it.toComposeImageBitmap()) }
        }
        Window(title = "SCP-1875-A", onCloseRequest = ::exitApplication, icon = icon,
            state = rememberWindowState(width = 1220.dp, height = 840.dp)) {
            SideEffect { window.minimumSize = java.awt.Dimension(820, 620) }
            MaterialTheme(colors = darkColors(primary = Color(0xFFA9E3AC), background = Color(0xFF111915),
                surface = Color(0xFF1C2922), onBackground = Color(0xFFE9F0EA), onSurface = Color(0xFFE9F0EA))) {
                AnalysisScreen(workspace, window)
            }
        }
    }
}

@Composable
private fun AnalysisScreen(ws: Workspace, owner: java.awt.Window) {
    var fen by remember { mutableStateOf(Position().fen(0)) }
    var profile by remember { mutableStateOf("Standard") }
    var limitType by remember { mutableStateOf("Depth") }
    var limitValue by remember { mutableStateOf("16") }
    var multiPv by remember { mutableStateOf("3") }
    var threads by remember { mutableStateOf("1") }
    var hash by remember { mutableStateOf("16") }
    var syzygy by remember { mutableStateOf("") }
    var gameNumber by remember { mutableStateOf("1") }
    var pg by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(true) }
    var historyVisible by remember { mutableStateOf(false) }
    var inputError by remember { mutableStateOf<String?>(null) }

    fun selectedProfile(): AnalysisProfile {
        val config = EngineConfiguration(
            threads.takeIf(String::isNotBlank)?.let { requireNotNull(it.toIntOrNull()) { "Enter a worker count." } },
            hash.takeIf(String::isNotBlank)?.let { requireNotNull(it.toIntOrNull()) { "Enter a hash size in MiB." } },
            syzygy.takeIf(String::isNotBlank),
        )
        val preset = when (profile) {
            "Quick" -> AnalysisProfile.Quick
            "Deep" -> AnalysisProfile.Deep
            "Custom" -> {
                val value = limitValue.toLongOrNull()
                val limit = when (limitType) {
                    "Time (ms)" -> SearchLimit.Time(requireNotNull(value) { "Enter a time in milliseconds." })
                    "Nodes" -> SearchLimit.Nodes(requireNotNull(value) { "Enter a node count." })
                    else -> SearchLimit.Depth(requireNotNull(limitValue.toIntOrNull()) { "Enter a search depth." })
                }
                AnalysisProfile(limit, multiPv.toIntOrNull() ?: 3)
            }
            else -> AnalysisProfile.Standard
        }
        return preset.copy(configuration = config)
    }

    fun submit(action: () -> Unit) {
        inputError = null
        try { action() } catch (e: Exception) { inputError = e.message ?: "Invalid input." }
    }

    val review = ws.game
    var ply by remember(review?.request) { mutableIntStateOf(0) }
    val shown = review?.plies?.getOrNull(ply - 1)
    val result = shown?.analysis ?: ws.position
    val baseFen = shown?.fenBefore ?: review?.initialFen ?: result?.fen ?: initialOrDefault(fen)
    var rank by remember(baseFen, result) { mutableIntStateOf(0) }
    var linePly by remember(baseFen, result, rank) { mutableIntStateOf(0) }
    val line = result?.variations?.getOrNull(rank)?.moves.orEmpty()
    val base = remember(baseFen) { analysisFen(baseFen).position }
    val board = remember(base, linePly, line, shown) {
        if (linePly == 0 && shown != null) analysisFen(shown.fenAfter).position
        else line.take(linePly).fold(base) { position, move -> position.play(position.legalUci(move.uci)) }
    }
    val lastMove = line.getOrNull(linePly - 1)?.uci ?: shown?.played?.uci.takeIf { linePly == 0 }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colors.background).padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("SCP-1875-A", style = MaterialTheme.typography.h4)
                Text(ws.engineName ?: "Chess analysis", color = MaterialTheme.colors.primary)
            }
            Row {
                TextButton({ settings = !settings }) { Text(if (settings) "Hide setup" else "Setup") }
                TextButton({ historyVisible = !historyVisible }) { Text("History") }
                TextButton(ws::cancel, enabled = ws.busy) { Text("Cancel") }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (ws.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(inputError ?: ws.status, color = if (inputError != null) MaterialTheme.colors.error else MaterialTheme.colors.onBackground)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1.05f).verticalScroll(rememberScrollState())) {
                BoardView(board, lastMove, Modifier.fillMaxWidth().widthIn(max = 620.dp))
                if (review != null) {
                    Spacer(Modifier.height(12.dp))
                    Text("Evaluation · White perspective")
                    EvaluationGraph(review, ply, Modifier.fillMaxWidth().height(86.dp))
                    Row {
                        TextButton({ ply-- }, enabled = ply > 0) { Text("Previous move") }
                        TextButton({ ply++ }, enabled = ply < review.plies.size) { Text("Next move") }
                        Text("$ply / ${review.plies.size} analysed plies", Modifier.padding(top = 14.dp))
                    }
                }
                if (line.isNotEmpty()) {
                    Row {
                        TextButton({ linePly-- }, enabled = linePly > 0) { Text("Back in PV") }
                        TextButton({ linePly++ }, enabled = linePly < line.size) { Text("Next in PV") }
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (settings) {
                    Text("Engine", style = MaterialTheme.typography.h6)
                    OutlinedTextField(ws.enginePath, { ws.enginePath = it }, label = { Text("UCI executable") },
                        modifier = Modifier.fillMaxWidth(), enabled = !ws.busy, singleLine = true)
                    Row {
                        TextButton({ choose(owner, false, "Select engine")?.let { ws.enginePath = it.toString() } },
                            enabled = !ws.busy) { Text("Browse") }
                        TextButton(ws::discover, enabled = !ws.busy) { Text("Detect Stockfish") }
                        TextButton(ws::install, enabled = !ws.busy) { Text("Install or update") }
                    }
                    for (engine in ws.managed) Row {
                        TextButton({ ws.enginePath = engine.executable.toString() }, enabled = !ws.busy) { Text(engine.version) }
                        TextButton({ ws.remove(engine.version) }, enabled = !ws.busy) { Text("Remove") }
                    }
                    Row {
                        Choice(profile, listOf("Quick", "Standard", "Deep", "Custom"), { profile = it }, !ws.busy)
                        TextButton({ pg = !pg }) { Text(if (pg) "Use FEN" else "Use PGN") }
                    }
                    if (profile == "Custom") {
                        Choice(limitType, listOf("Depth", "Time (ms)", "Nodes"), { limitType = it }, !ws.busy)
                        OutlinedTextField(limitValue, { limitValue = it }, label = { Text(limitType) }, singleLine = true)
                        OutlinedTextField(multiPv, { multiPv = it }, label = { Text("MultiPV") }, singleLine = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(threads, { threads = it }, label = { Text("Threads") }, singleLine = true,
                            modifier = Modifier.weight(1f))
                        OutlinedTextField(hash, { hash = it }, label = { Text("Hash MiB") }, singleLine = true,
                            modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(syzygy, { syzygy = it }, label = { Text("Syzygy directory (optional)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    if (pg) {
                        TextButton({ choose(owner, false, "Open PGN", "pgn")?.let(ws::import) }, enabled = !ws.busy) {
                            Text("Import PGN")
                        }
                        OutlinedTextField(ws.original, { ws.original = it }, label = { Text("PGN source") },
                            modifier = Modifier.fillMaxWidth(), maxLines = 5)
                        OutlinedTextField(gameNumber, { gameNumber = it }, label = { Text("Game number in PGN") }, singleLine = true)
                        Button({ submit {
                            val index = requireNotNull(gameNumber.toIntOrNull()) { "Enter a game number." } - 1
                            ws.review(GameAnalysisRequest(ws.original, index, selectedProfile()))
                        } }, enabled = !ws.busy) { Text("Analyse game") }
                    } else {
                        OutlinedTextField(fen, { fen = it }, label = { Text("Position FEN") }, modifier = Modifier.fillMaxWidth(),
                            singleLine = true)
                        Row {
                            Button({ submit {
                                val p = selectedProfile()
                                ws.analyse(PositionAnalysisRequest(fen.trim(), p.limit, p.multiPv, p.configuration))
                            } }, enabled = !ws.busy) { Text("Analyse position") }
                            TextButton({ submit {
                                val p = selectedProfile()
                                ws.analyse(PositionAnalysisRequest(fen.trim(), SearchLimit.Infinite, p.multiPv,
                                    p.configuration, timeoutMillis = 900_000))
                            } }, enabled = !ws.busy) { Text("Start live search") }
                            TextButton(ws::stop, enabled = ws.busy) { Text("Stop search") }
                        }
                    }
                    Divider()
                }
                if (historyVisible) {
                    Text("Saved game reviews", style = MaterialTheme.typography.h6)
                    if (ws.entries.isEmpty()) Text("Your reviewed games will appear here.")
                    for (entry in ws.entries) TextButton({ ws.load(entry.id) }, enabled = !ws.busy) {
                        Text("${entry.title} · ${entry.reviewed}/${entry.total}")
                    }
                    if (ws.savedPositions.isNotEmpty()) Text("Saved positions", style = MaterialTheme.typography.h6)
                    for (entry in ws.savedPositions) TextButton({ ws.loadPosition(entry.id) }, enabled = !ws.busy) {
                        Text("${entry.engine} · ${entry.fen}", maxLines = 1)
                    }
                    Divider()
                }
                if (review != null) {
                    review.opening?.let { Text("${it.eco} · ${it.name}") }
                    if (!review.complete) Button({ ws.review(review.request, resume = true) }, enabled = !ws.busy) {
                        Text("Resume saved review")
                    }
                }
                if (result != null) {
                    Text("Engine lines", style = MaterialTheme.typography.h6)
                    result.evaluation?.let { Text(it.score.display() + " · ${it.bound.name.lowercase()}") }
                    result.terminal?.let { Text(it.name.lowercase().replace('_', ' ')) }
                    for ((index, candidate) in result.variations.withIndex()) {
                        val caption = candidate.moves.joinToString(" ") { it.san }
                        TextButton({ rank = index; linePly = 1 }) {
                            Text("${candidate.evaluation.score.display()} · d${candidate.depth ?: "?"} · $caption", maxLines = 2)
                        }
                    }
                    if (shown != null) {
                        Text("${shown.played.san} · ${shown.assessment.classification.name.lowercase().replace('_', ' ')}",
                            style = MaterialTheme.typography.h6)
                        Text(shown.assessment.explanation)
                        for (fact in shown.positionFacts + shown.alternatives) Text(fact.description)
                        ExplainControls(ws, shown)
                    } else {
                        val info = remember(result.fen) { analysisFen(result.fen) }
                        for (fact in remember(info) { positionFacts(info.position, info.fullmove) }.take(14)) Text(fact.description)
                    }
                }
                if (review != null || ws.position != null) {
                    val formats = if (review == null) listOf("json") else listOf("json", "pgn", "txt", "svg", "original")
                    Choice("Export", formats.map { if (it == "original") "Original PGN" else it.uppercase() }, { label ->
                        val format = if (label == "Original PGN") "original" else label.lowercase()
                        val ext = if (format == "original") "pgn" else format
                        val destination = choose(owner, true, "Export $label", ext)
                        if (destination != null) {
                            val replace = Files.exists(destination)
                            if (!replace || JOptionPane.showConfirmDialog(owner, "Replace ${destination.fileName}?",
                                    "Export analysis", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                                ws.save(destination, format, replace)
                            }
                        }
                    }, !ws.busy)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun ExplainControls(ws: Workspace, ply: ReviewedPly) {
    var expanded by remember { mutableStateOf(false) }
    val nativeLabel = "Local Granite or Qwen GGUF"
    var mode by remember { mutableStateOf(nativeLabel) }
    val provider = AiProvider.entries.firstOrNull { it.label == mode }
    var url by remember(provider) { mutableStateOf(provider?.baseUrl.orEmpty()) }
    var model by remember(provider) { mutableStateOf("") }
    var key by remember(provider) { mutableStateOf("") }
    var nativeCli by remember { mutableStateOf("inference/build/scp-infer") }
    var gguf by remember { mutableStateOf(System.getenv("CHESS_INFERENCE_MODEL").orEmpty()) }
    TextButton({ expanded = !expanded }) { Text("AI explanation settings") }
    if (expanded) {
        Choice(mode, listOf(nativeLabel) + AiProvider.entries.map { it.label }, { mode = it }, !ws.busy)
        if (provider == null) {
            OutlinedTextField(nativeCli, { nativeCli = it }, label = { Text("scp-infer executable") }, singleLine = true)
            OutlinedTextField(gguf, { gguf = it }, label = { Text("Granite or Qwen GGUF") }, singleLine = true)
            Button({ ws.explainNative(ply, nativeCli, gguf) }, enabled = !ws.busy && gguf.isNotBlank()) {
                Text("Explain with local model")
            }
        } else {
            OutlinedTextField(model, { model = it }, label = { Text("Model ID") }, singleLine = true)
            OutlinedTextField(url, { url = it }, label = { Text("API base URL") }, singleLine = true)
            OutlinedTextField(key, { key = it }, label = { Text("API key or ${provider.keyVariable}") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true)
            Text("Explain sends the selected move’s verified facts to this endpoint. API keys stay in this session.")
            Button({ ws.explain(ply, provider, model, key, url) }, enabled = !ws.busy && model.isNotBlank()) {
                Text("Explain this move")
            }
        }
        if (ws.explainedPly == ply) for (sentence in ws.explanations) Text(sentence)
    }
}

@Composable
private fun Choice(label: String, values: List<String>, select: (String) -> Unit, enabled: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ expanded = true }, enabled = enabled) { Text(label) }
        DropdownMenu(expanded, { expanded = false }) {
            for (value in values) DropdownMenuItem({ expanded = false; select(value) }) { Text(value) }
        }
    }
}

private fun initialOrDefault(fen: String) = runCatching { analysisFen(fen).fen() }.getOrElse { Position().fen(0) }

private fun choose(owner: java.awt.Window, save: Boolean, title: String, ext: String? = null): Path? {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        if (ext != null) fileFilter = FileNameExtensionFilter("${ext.uppercase()} files", ext)
        if (save) selectedFile = java.io.File("analysis.$ext")
    }
    val status = if (save) chooser.showSaveDialog(owner) else chooser.showOpenDialog(owner)
    if (status != JFileChooser.APPROVE_OPTION) return null
    val path = chooser.selectedFile.toPath().toAbsolutePath()
    return if (save && ext != null && !path.fileName.toString().endsWith(".$ext", true))
        path.resolveSibling("${path.fileName}.$ext") else path
}
