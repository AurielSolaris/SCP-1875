package chess

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.FontHinting
import androidx.compose.ui.text.FontRasterizationSettings
import androidx.compose.ui.text.FontSmoothing
import androidx.compose.ui.text.PlatformParagraphStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.Component
import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.util.prefs.Preferences
import javax.swing.Timer
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.filechooser.FileNameExtensionFilter
import scp1875.analysis.PositionAnalysisRequest
import scp1875.analysis.PositionHistory

internal val Ink = Color(0xFFE9F0EA)
internal val Muted = Color(0xFFABBDB0)
internal val Background = Color(0xFF111915)
internal val Panel = Color(0xFF1C2922)
internal val Mint = Color(0xFFA9E3AC)
internal val Shape = RoundedCornerShape(12.dp)
private const val UCI = "UCI engine"
private enum class Screen { HOME, BOARD, LIBRARY, ATTEMPTS, TRAINING, DIALOGUE }


private val OpenSans = FontFamily(listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
    .map { weight ->
        Font("fonts/OpenSans-Variable.ttf", weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    })

@OptIn(ExperimentalTextApi::class)
private val Antialiased = PlatformTextStyle(spanStyle = null, paragraphStyle = PlatformParagraphStyle(
    fontRasterizationSettings = FontRasterizationSettings(
        smoothing = FontSmoothing.AntiAlias, hinting = FontHinting.Slight,
        subpixelPositioning = true, autoHintingForced = false,
    ),
))

private val AppTypography = Typography().run {
    fun TextStyle.appStyle() = copy(fontFamily = OpenSans, platformStyle = Antialiased)
    Typography(
        h1 = h1.appStyle(), h2 = h2.appStyle(), h3 = h3.appStyle(), h4 = h4.appStyle(),
        h5 = h5.appStyle(), h6 = h6.appStyle(), subtitle1 = subtitle1.appStyle(), subtitle2 = subtitle2.appStyle(),
        body1 = body1.appStyle(), body2 = body2.appStyle(), button = button.appStyle(),
        caption = caption.appStyle(), overline = overline.appStyle(),
    )
}

@Composable
private fun appIcon() = remember {
    val png = checkNotNull(object {}.javaClass.getResourceAsStream("/icons/chess-ception-256.png"))
        .use { it.readBytes() }
    org.jetbrains.skia.Image.makeFromEncoded(png).use { BitmapPainter(it.toComposeImageBitmap()) }
}


private data class WorkspaceData(
    val store: GameRepository,
    val games: List<Game>,
    val training: TrainingSettings?,
    val lastImportedTraining: ImportedTrainingResult?,
    val dialogueStorage: DialogueStorage,
)

fun main() {
    // Keep XWayland's render surface in sync with compositor-driven window resizes.
    if (System.getProperty("os.name").startsWith("Linux") &&
        System.getProperty("skiko.renderApi").isNullOrBlank() && System.getenv("SKIKO_RENDER_API").isNullOrBlank()) {
        System.setProperty("skiko.renderApi", "SOFTWARE")
    }
    launchDesktop()
}

private fun launchDesktop() = application {
    val preferences = remember { Preferences.userRoot().node("chess-ception/display") }
    var display by remember { mutableStateOf(runCatching { DisplaySettings.load(preferences) }.getOrDefault(DisplaySettings())) }
    var revision by remember { mutableIntStateOf(0) }
    key(revision) {
        ChessWindow(display, onQuit = ::exitApplication) { next ->
            next.save(preferences)
            display = next
            revision++
        }
    }
}

@Composable
private fun ChessWindow(display: DisplaySettings, onQuit: () -> Unit, onDisplayChange: (DisplaySettings) -> Unit) {
    val workArea = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.size }
    val size = remember(display, workArea) { display.size.fit(workArea) }
    Window(onCloseRequest = onQuit, title = "Chess Ception", icon = appIcon(), resizable = display.resizable,
        state = rememberWindowState(
            placement = if (display.size == WindowSize.MAXIMIZED) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = WindowPosition(Alignment.Center), width = size.width.dp, height = size.height.dp,
        )) {
        DisposableEffect(window) {
            window.minimumSize = Dimension(minOf(850, size.width), minOf(710, size.height))
            window.contentPane.background = java.awt.Color(0x111915)
            // Revalidate and repaint once the compositor finishes a burst of configure events.
            val redraw = Timer(90) {
                if (window.isShowing) {
                    window.validate()
                    window.contentPane.repaint()
                }
            }.apply { isRepeats = false }
            val resize = object : ComponentAdapter() {
                override fun componentResized(event: ComponentEvent) = redraw.restart()
            }
            window.addComponentListener(resize)
            onDispose {
                redraw.stop()
                window.removeComponentListener(resize)
            }
        }
        ChessContent(Path.of(System.getProperty("user.home"), ".chess-ception"), window, display, onQuit, onDisplayChange)
    }
}

@Composable
internal fun ChessContent(directory: Path, owner: Component, display: DisplaySettings, onQuit: () -> Unit,
                          onDisplayChange: (DisplaySettings) -> Unit) {
    val opened by produceState<Result<WorkspaceData>?>(null, directory) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                Files.createDirectories(directory)
                val store = Store(directory.resolve("games.sqlite"))
                WorkspaceData(store, store.games(), store.trainingSettings(), store.importedTrainingResult(),
                    DialogueStorage(directory.resolve("dialogue.json")))
            }
        }
    }
    MaterialTheme(colors = darkColors(primary = Mint, background = Background, surface = Panel,
        onPrimary = Background, onSurface = Ink, onBackground = Ink, error = Color(0xFFFFAAA0)),
        typography = AppTypography) {
        Surface(Modifier.fillMaxSize(), color = Background) {
            val data = opened
            if (data == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                data.fold({ Workspace(it, owner, onQuit, display, onDisplayChange) }, {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Could not open game database. ${it.message}", color = MaterialTheme.colors.error)
                    }
                })
            }
        }
    }
}

@Composable
private fun Workspace(data: WorkspaceData, owner: Component, onQuit: () -> Unit,
                      display: DisplaySettings, onDisplayChange: (DisplaySettings) -> Unit) {
    var displayPage by remember { mutableStateOf(false) }
    var analysisRequest by remember { mutableStateOf<PositionAnalysisRequest?>(null) }
    val store = data.store
    val exportScope = rememberCoroutineScope()
    val dialogue = remember(data.dialogueStorage) { DialogueController(data.dialogueStorage, exportScope) }
    DisposableEffect(dialogue) { onDispose { dialogue.close() } }
    var dialogueEvents by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var dialogueBack by remember { mutableStateOf(Screen.HOME) }
    LaunchedEffect(dialogue) { dialogue.initialize() }
    var automaticCommentary by remember { mutableStateOf(true) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var exportError by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    fun exportFile(name: String, extension: String, write: (Path) -> Unit) {
        val chooser = JFileChooser().apply {
            dialogTitle = "Export $extension"
            fileFilter = FileNameExtensionFilter("${extension.uppercase()} files", extension)
            selectedFile = java.io.File(name)
        }
        if (chooser.showSaveDialog(owner) != JFileChooser.APPROVE_OPTION) return
        val selected = chooser.selectedFile.toPath().toAbsolutePath()
        val destination = if (selected.fileName.toString().endsWith(".$extension", ignoreCase = true)) selected
            else selected.resolveSibling("${selected.fileName}.$extension")
        val replace = Files.exists(destination)
        if (replace && JOptionPane.showConfirmDialog(owner, "Replace ${destination.fileName}?",
                "Export", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return

        exporting = true
        exportMessage = null
        exportScope.launch {
            val result = runInterruptible(Dispatchers.IO) { runCatching { writeExportFile(destination, replace, write) } }
            exportError = result.isFailure
            exportMessage = result.fold({ "Saved ${destination.fileName}" }, { "Export failed. ${it.message}" })
            exporting = false
        }
    }

    fun export(name: String, extension: String, write: (Writer) -> Unit) =
        exportFile(name, extension) { path -> Files.newBufferedWriter(path).use(write) }

    var screen by remember { mutableStateOf(Screen.HOME) }
    var games by remember { mutableStateOf(data.games) }
    var attempts by remember { mutableStateOf<List<MoveAttempt>>(emptyList()) }
    var humanSource by remember { mutableStateOf(games.firstOrNull { !it.imported }?.humanSource ?: "Human") }
    var recordingAttempt by remember { mutableStateOf(false) }
    var savingGame by remember { mutableStateOf(false) }
    var attemptNotice by remember { mutableStateOf<String?>(null) }
    var active by remember { mutableStateOf(games.firstOrNull { !it.imported && it.result == null }) }
    var lastCommentaryPly by remember(active?.id) { mutableIntStateOf(0) }
    var replay by remember { mutableStateOf<Game?>(null) }
    var replayPly by remember { mutableStateOf(0) }
    val detectedEngine = remember { detectStockfish() }
    var opponent by remember { mutableStateOf(if (detectedEngine == null) BASELINE else UCI) }
    var executable by remember { mutableStateOf(detectedEngine.orEmpty()) }
    var engineDetectionMessage by remember { mutableStateOf<String?>(null) }
    var difficulty by remember { mutableStateOf(Difficulty.STANDARD) }
    var humanWhite by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var showMoveHints by remember { mutableStateOf(true) }
    var promotions by remember { mutableStateOf<List<Move>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var thinking by remember { mutableStateOf(false) }
    val completedReferenceGames = remember(games) { games.count(Game::referenceMilestoneEligible) }
    val unlocked = completedReferenceGames >= MIN_GAMES
    val datasets = remember(games) {
        games.asSequence().filter(Game::imported).map(Game::datasetUsername)
            .filter(String::isNotEmpty).distinct().sorted().toList()
    }
    var importUsername by remember { mutableStateOf("") }
    var libraryDataset by remember { mutableStateOf("") }
    var trainingSettings by remember {
        mutableStateOf(data.training ?: TrainingSettings(humanSource = humanSource))
    }
    var trainingBack by remember { mutableStateOf(Screen.HOME) }
    val gameSettings = trainingSettings.copy(datasetUsername = active?.datasetUsername ?: trainingSettings.datasetUsername)
    val gamePlan = remember(games, gameSettings) { trainingGames(games, gameSettings).limitedBy(gameSettings) }
    val automaticTraining = remember(gamePlan) { PreparedTraining(gamePlan) }
    var preparedTraining by remember { mutableStateOf<PreparedTraining?>(null) }
    var displayedTraining by remember { mutableStateOf<PreparedTraining?>(null) }
    var lastImportTraining by remember { mutableStateOf(data.lastImportedTraining) }
    var trainingNow by remember { mutableStateOf(false) }
    var trainingMessage by remember { mutableStateOf<String?>(null) }
    var trainingFailed by remember { mutableStateOf(false) }
    val gameTraining = preparedTraining?.takeIf { it.games == gamePlan } ?: automaticTraining

    fun exportEngine(settings: TrainingSettings) {
        val snapshot = games
        val cached = preparedTraining
        exportFile("chess-ception-engine.jar", "jar") { destination ->
            val plan = trainingGames(snapshot, settings).limitedBy(settings)
            val prepared = cached?.takeIf { it.games == plan }
                ?: automaticTraining.takeIf { it.games == plan }
                ?: PreparedTraining(plan)
            writeEngineJar(destination, prepared.model.model)
        }
    }

    fun openTraining() {
        trainingBack = screen
        screen = Screen.TRAINING
    }

    fun applyTrainingSettings(settings: TrainingSettings, train: Boolean) {
        val snapshot = games
        trainingNow = true
        displayedTraining = null
        trainingFailed = false
        trainingMessage = if (train) "Training…" else "Saving settings…"
        exportScope.launch {
            try {
                withContext(Dispatchers.IO) { store.saveTrainingSettings(settings) }
                trainingSettings = settings
                if (train) {
                    val plan = withContext(Dispatchers.Default) {
                        trainingGames(snapshot, settings).limitedBy(settings)
                    }
                    val prepared = preparedTraining?.takeIf { it.games == plan }
                        ?: automaticTraining.takeIf { it.games == plan }
                        ?: PreparedTraining(plan)
                    displayedTraining = prepared
                    val model = runInterruptible(Dispatchers.Default) { prepared.model }
                    if (plan.imported.isNotEmpty()) {
                        val result = ImportedTrainingResult(settings.datasetUsername,
                            prepared.importedProgress.value, model.importedSamples)
                        withContext(Dispatchers.IO) { store.saveImportedTrainingResult(result) }
                        lastImportTraining = result
                    }
                    preparedTraining = prepared
                    trainingMessage = "Trained on ${model.importedSamples} imported, " +
                        "${model.humanSamples} of your moves, and ${model.referenceSamples} reference moves."
                } else {
                    if (settings != gameSettings) preparedTraining = null
                    trainingMessage = "Training settings saved."
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                trainingFailed = true
                trainingMessage = failure.message ?: "Could not update training."
            } finally {
                displayedTraining = null
                trainingNow = false
            }
        }
    }
    var importing by remember { mutableStateOf(false) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf(false) }

    fun importGames() {
        val chooser = JFileChooser().apply {
            dialogTitle = "Import chess games"
            fileFilter = FileNameExtensionFilter("PGN or CSV games", "pgn", "csv")
        }
        if (chooser.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION) return
        val source = chooser.selectedFile.toPath()
        val username = normalizedUsername(importUsername)
        val extension = chooser.selectedFile.extension.lowercase()
        importing = true
        importMessage = null
        exportScope.launch {
            try {
                val (parsed, added) = withContext(Dispatchers.IO) {
                    val batch = when (extension) {
                        "pgn" -> {
                            var emptyGames = 0
                            val gamesWithMoves = readPgn(Files.readString(source)) { emptyGames++ }
                            val scoped = scopeImport(gamesWithMoves, username)
                            scoped.copy(skipped = scoped.skipped + emptyGames)
                        }
                        "csv" -> Files.newBufferedReader(source).use { readGameCsv(it, username) }
                        else -> error("Choose a PGN or CSV file.")
                    }
                    batch to store.importGames(batch.games)
                }
                games = added + games
                val duplicates = parsed.games.size - added.size
                if (username.isNotEmpty() && parsed.games.isNotEmpty()) libraryDataset = username
                importError = false
                importMessage = buildString {
                    append("Imported ${added.size} games.")
                    if (duplicates > 0) append(" Skipped $duplicates duplicates.")
                    if (parsed.skipped > 0) append(" Skipped ${parsed.skipped} games outside the username or format.")
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                importError = true
                importMessage = failure.message ?: "Import failed."
            } finally {
                importing = false
            }
        }
    }
    val shown = replay ?: active
    val commentaryGame = active?.takeIf { replay == null }
    val commentaryEvents = remember(dialogueEvents, commentaryGame?.id) {
        commentaryGame?.let { game -> dialogueEvents.filter { it["game_id"] == JsonPrimitive(game.id) } }.orEmpty()
    }
    val latestEngineMove = latestEngineMove(commentaryEvents)
    LaunchedEffect(screen, commentaryGame?.id, latestEngineMove, automaticCommentary, dialogue.isLoaded, dialogue.busy) {
        val game = commentaryGame ?: return@LaunchedEffect
        val move = latestEngineMove ?: return@LaunchedEffect
        if (screen == Screen.BOARD && automaticCommentary && dialogue.isLoaded && !dialogue.busy && move.ply > lastCommentaryPly) {
            lastCommentaryPly = move.ply
            dialogue.respond("I played ${move.san}. Give the player one short, warm, mischievous quip in first person. " +
                "Quote the move as ${move.san} and joke about your own grand plans or the piece's personality. " +
                "Leave out the move's route, threats, and tactical effects.",
                game.humanSource, game, commentaryEvents, commentaryMove = move)
        }
    }
    val ply = if (replay == null) shown?.moves?.size ?: 0 else replayPly
    val history = remember(shown) { shown?.positions() ?: listOf(Position()) }
    val position = history[ply]
    val legal = remember(position) { StandardRules.candidates(position) }
    val humanTurn = replay == null && active?.result == null && active?.humanWhite == position.white
    val lastMove = shown?.moves?.getOrNull(ply - 1)
    val hints = remember(position, legal, selected, showMoveHints, humanTurn) {
        if (showMoveHints && humanTurn) moveHints(position, legal, selected) else emptyMap()
    }

    fun openDialogue() {
        dialogueBack = screen
        screen = Screen.DIALOGUE
    }

    fun observeDialogue(event: () -> List<JsonObject>) {
        // An optional observer must never interfere with saving or executing a move.
        runCatching(event).onSuccess {
            dialogueEvents = (dialogueEvents + it).takeLast(DIALOGUE_EVENT_LIMIT)
        }
    }

    fun showSavedGame(saved: Game) {
        val previous = active
        observeDialogue { chessDialogueEvents(previous, saved) }
        active = saved
        games = listOf(saved) + games.filter { it.id != saved.id }
        selected = null
        promotions = emptyList()
        error = null
    }

    fun save(game: Game, expected: Game? = null) {
        savingGame = true
        exportScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    if (expected == null) store.save(game) else store.updateGame(expected, game)
                }
                showSavedGame(saved)
                if (expected == null) replay = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message
            } finally {
                savingGame = false
            }
        }
    }

    fun attempt(move: Move) {
        val game = checkNotNull(active)
        promotions = emptyList()
        recordingAttempt = true
        exportScope.launch {
            try {
                val recorded = withContext(Dispatchers.IO) { store.recordHumanAttempt(game, move) }
                val reason = recorded.attempt.violation
                if (reason == null) {
                    showSavedGame(recorded.game)
                    attemptNotice = null
                } else {
                    observeDialogue { listOf(rejectedDialogueEvent(recorded.attempt)) }
                    attemptNotice = "${reason.label}. Attempt recorded."
                }
                error = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message
            } finally {
                recordingAttempt = false
            }
        }
    }

    LaunchedEffect(active, retry) {
        val game = active ?: return@LaunchedEffect
        val current = game.positions().last()
        if (game.result != null || current.white == game.humanWhite) return@LaunchedEffect
        thinking = true
        try {
            val move = runInterruptible(if (game.opponent == UCI) Dispatchers.IO else Dispatchers.Default) {
                when (game.opponent) {
                    CUSTOM -> {
                        check(unlocked) { "Complete ten reference games first." }
                        ChessEngine.choose(current, game.difficulty.depth, gameTraining.model) { Thread.currentThread().isInterrupted }
                    }
                    UCI -> referenceMove(game.executable, game.moves, current, game.difficulty)
                    else -> ChessEngine.choose(current, game.difficulty.depth) { Thread.currentThread().isInterrupted }
                }
            }
            showSavedGame(withContext(Dispatchers.IO) { store.saveEngineMove(game, move) })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "The engine could not move."
        } finally {
            thinking = false
        }
    }

    fun openGame(game: Game) {
        replay = game.takeIf { it.imported || it.result != null }
        replayPly = game.moves.size
        selected = null
        screen = Screen.BOARD
    }

    LaunchedEffect(screen) {
        if (screen == Screen.ATTEMPTS) {
            runCatching { withContext(Dispatchers.IO) { store.attempts() } }
                .onSuccess { attempts = it }
                .onFailure { attemptNotice = it.message }
        }
    }
    if (displayPage) {
        DisplaySettingsPage(display, { displayPage = false }, onDisplayChange)
        return
    }
    if (screen == Screen.HOME) {
        Home(active?.takeIf { it.result == null }, completedReferenceGames, games.size,
            onPlay = { replay = null; screen = Screen.BOARD },
            onLibrary = { screen = Screen.LIBRARY }, onAttempts = { screen = Screen.ATTEMPTS },
            onTraining = ::openTraining, onDialogue = ::openDialogue,
            onDisplay = { displayPage = true }, onQuit = onQuit)
        return
    }
    if (screen == Screen.DIALOGUE) {
        val player = active?.humanSource ?: humanSource.trim().ifBlank { "Human" }
        val playerEvents = dialogueEvents.filter { it["player"] == JsonPrimitive(player) }
        DialogueScreen(dialogue, owner, player, active, playerEvents, onBack = { screen = dialogueBack })
        return
    }
    if (screen == Screen.TRAINING) {
        TrainingPage(
            trainingSettings, games, datasets, completedReferenceGames, trainingNow, trainingMessage, trainingFailed,
            progress = displayedTraining ?: gameTraining.takeIf { active?.opponent == CUSTOM && thinking },
            lastImportTraining = lastImportTraining,
            exporting = exporting,
            exportMessage = exportMessage,
            exportError = exportError,
            onExport = ::exportEngine,
            onBack = { screen = trainingBack },
            onLibrary = { screen = Screen.LIBRARY },
            onApply = ::applyTrainingSettings,
        )
        return
    }
    if (screen == Screen.ATTEMPTS) {
        Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton({ screen = Screen.HOME }) { Text("← Home") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("Move attempt review", fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
                Button({
                    export("chess-ception-move-attempts.csv", "csv") {
                        writeAttemptDataset(store.attempts(), it)
                    }
                }, enabled = attempts.isNotEmpty() && !exporting) { Text("Export attempts (CSV)") }
            }
            exportMessage?.let { Text(it, color = if (exportError) MaterialTheme.colors.error else Mint) }
            OutlinedTextField(humanSource, { humanSource = it }, label = { Text("Player ID for new games") },
                singleLine = true)
            attemptNotice?.let { Text(it, color = Muted) }
            val rejected = attempts.filter { it.violation != null }
            if (rejected.isEmpty()) Text("Rejected attempts will appear here.", color = Muted)
            LazyColumn {
                items(rejected, key = MoveAttempt::id) { entry ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("${entry.move} · ${entry.violation!!.label}", fontWeight = FontWeight.SemiBold)
                        Text("Game ${entry.gameId} · ${entry.source} · Ply ${entry.ply} · ${entry.review.label}",
                            color = Muted, fontSize = 13.sp)
                        Text(entry.beforeFen, color = Muted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (review in Review.entries) {
                                TextButton({
                                    exportScope.launch {
                                        runCatching { withContext(Dispatchers.IO) { store.reviewAttempt(entry.id, review) } }
                                            .onSuccess {
                                                val updated = entry.copy(review = review)
                                                attempts = attempts.map { if (it.id == entry.id) updated else it }
                                                dialogueEvents = dialogueEvents.map {
                                                    if (it["attempt_id"] == JsonPrimitive(entry.id)) {
                                                        rejectedDialogueEvent(updated)
                                                    } else it
                                                }
                                            }
                                            .onFailure { attemptNotice = it.message }
                                    }
                                }, enabled = entry.review != review) { Text(review.label) }
                            }
                        }
                        Divider(color = Muted.copy(alpha = .15f))
                    }
                }
            }
        }
        return
    }
    if (screen == Screen.LIBRARY) {
        val libraryGames = remember(games, libraryDataset) {
            if (libraryDataset.isEmpty()) games else games.filter { it.imported && it.datasetUsername == libraryDataset }
        }
        Column(Modifier.fillMaxSize().padding(28.dp)) {
            TextButton({ screen = Screen.HOME }) { Text("← Home") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("Game library", fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(::importGames, enabled = !importing) {
                        Text(if (importing) "Importing…" else "Import PGN or CSV")
                    }
                    Button({
                        val snapshot = libraryGames.toList()
                        export("chess-ception-dataset.csv", "csv") { writeDataset(snapshot, it) }
                    }, enabled = libraryGames.isNotEmpty() && !exporting) { Text("Export dataset (CSV)") }
                }
            }
            exportMessage?.let {
                Text(it, color = if (exportError) MaterialTheme.colors.error else Mint)
            }
            importMessage?.let { Text(it, color = if (importError) MaterialTheme.colors.error else Mint) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(importUsername, { importUsername = it }, label = { Text("Username for imports") },
                    placeholder = { Text("Optional") }, singleLine = true, enabled = !importing)
                if (datasets.isNotEmpty()) {
                    DatasetPicker("All games", datasets, libraryDataset) { libraryDataset = it }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (libraryDataset.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button({ applyTrainingSettings(trainingSettings.copy(datasetUsername = libraryDataset), train = true) }, enabled = !trainingNow && !importing && libraryGames.isNotEmpty()) {
                        Text("Train from $libraryDataset")
                    }
                    Text("${libraryGames.size} imported games", color = Muted, fontSize = 13.sp)
                }
            }
            ImportedTrainingProgress(displayedTraining, lastImportTraining?.takeIf {
                libraryDataset.isEmpty() || it.datasetUsername == libraryDataset
            })
            trainingMessage?.let {
                Text(it, color = if (trainingFailed) MaterialTheme.colors.error else Muted)
            }
            Spacer(Modifier.height(8.dp))
            GameList(libraryGames, ::openGame, if (exporting) null else { game ->
                export("chess-ception-game-${game.id}.pgn", "pgn", game::writePgn)
            }, showExport = true)
        }
        return
    }

    analysisRequest?.let { AnalysisDialog(it) { analysisRequest = null } }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ screen = Screen.HOME }) { Text("← Home") }
                Text("Chess Ception", fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    analysisRequest = PositionAnalysisRequest(position.fen(ply),
                        history = PositionHistory(Position().fen(0), shown?.moves?.take(ply).orEmpty().map(Move::toString)))
                }) { Text("Analyse") }
                TextButton({ displayPage = true }) { Text("Display") }
                TextButton(::openDialogue) { Text("SCP dialogue") }
                Text("TRAINING  ·  ${completedReferenceGames} / $MIN_GAMES", color = Mint, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                val status = when {
                    replay != null -> "Replay · Ply $ply / ${replay!!.moves.size}"
                    active == null -> "Start a game"
                    active?.result != null -> active!!.result!!
                    thinking -> "${active!!.opponent} thinking…"
                    humanTurn && attemptNotice != null -> attemptNotice!!
                    humanTurn -> if (position.inCheck()) "Your turn · Check" else "Your turn"
                    else -> "${active!!.opponent} to move"
                }
                val liveGame = replay == null && active?.let { it.result == null } == true
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(status, modifier = Modifier.weight(1f), fontSize = 17.sp, color = Ink,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (liveGame) {
                        Row(
                            Modifier.toggleable(value = showMoveHints, role = Role.Switch, onValueChange = { showMoveHints = it })
                                .padding(start = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Move hints", fontSize = 13.sp, color = Muted)
                            Switch(checked = showMoveHints, onCheckedChange = null)
                        }
                    }
                }
                if (liveGame) {
                    val help = when {
                        !humanTurn || !showMoveHints -> ""
                        selected == null -> "Select a piece to see its legal moves."
                        hints.isEmpty() -> "No legal moves for this piece."
                        MoveHint.CASTLE in hints.values -> "To castle, click the marked square or the rook."
                        else -> {
                            val count = hints.size
                            val destinations = if (count == 1) "1 legal destination" else "$count legal destinations"
                            if (MoveHint.CAPTURE in hints.values) "$destinations · Rings mark captures" else destinations
                        }
                    }
                    Text(help, modifier = Modifier.height(22.dp), fontSize = 13.sp, color = Muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    val commentaryHeight = if (dialogue.isLoaded) 188.dp else 108.dp
                    val boardSize = minOf(maxWidth, if (commentaryGame == null) maxHeight
                        else (maxHeight - commentaryHeight).coerceAtLeast(0.dp))
                    val chooseSquare: ((Int) -> Unit)? = if (humanTurn && !recordingAttempt && !savingGame) {
                        { index ->
                            val from = selected
                            val piece = position.board[index]
                            val owned = piece != '.' && piece.isUpperCase() == position.white
                            val castle = castleFromRookClick(position, legal, from, index)
                            if (castle != null) {
                                attempt(castle)
                            } else if (owned) {
                                selected = index.takeIf { it != from }
                                attemptNotice = null
                            } else if (from != null) {
                                val pawn = position.board[from].lowercaseChar() == 'p'
                                val promotionRank = index / 8 == if (position.white) 0 else 7
                                if (pawn && promotionRank) {
                                    promotions = "qrbn".map { Move(from, index, it) }
                                } else {
                                    attempt(Move(from, index))
                                }
                            }
                        }
                    } else null
                    Column(Modifier.width(maxOf(boardSize, minOf(maxWidth, 370.dp)))) {
                        Board(position, shown?.humanWhite ?: humanWhite, selected, hints, lastMove,
                            Modifier.size(boardSize), onClick = chooseSquare)
                        if (commentaryGame != null) {
                            Spacer(Modifier.height(8.dp))
                            BoardCommentary(dialogue, commentaryGame, commentaryEvents, automaticCommentary,
                                onAutomaticChange = { automaticCommentary = it }, onSettings = ::openDialogue)
                        }
                    }
                }
                if (replay != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ replayPly-- }, enabled = ply > 0) { Text("Previous") }
                        OutlinedButton({ replayPly++ }, enabled = ply < replay!!.moves.size) { Text("Next") }
                        TextButton({ replay = null }) { Text("Back to game") }
                    }
                }
            }
            Column(Modifier.width(320.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxWidth().background(Panel, Shape).padding(14.dp)) {
                    Text("Opponent", fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((label, value) in listOf("Reference" to BASELINE, "UCI" to UCI, "Custom" to CUSTOM)) {
                            TextButton(onClick = { opponent = value }, enabled = value != CUSTOM || unlocked) {
                                Text(label, color = if (opponent == value) Mint else if (value == CUSTOM && !unlocked)
                                    Muted.copy(alpha = .55f) else Ink)
                            }
                        }
                    }
                    if (opponent == UCI) {
                        OutlinedTextField(executable, { executable = it; engineDetectionMessage = null },
                            label = { Text("UCI executable or JAR path") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        TextButton({
                            val found = detectStockfish()
                            if (found != null) executable = found
                            engineDetectionMessage = if (found == null) "Stockfish was not found. Enter its path above." else null
                        }) { Text("Detect Stockfish") }
                        engineDetectionMessage?.let { Text(it, color = Muted, fontSize = 12.sp) }
                    }
                    if (!unlocked) Text("Custom unlocks after $MIN_GAMES completed reference games.",
                        fontSize = 12.sp, color = Muted)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Play as", color = Muted, fontSize = 13.sp)
                        TextButton({ humanWhite = true }) { Text("White", color = if (humanWhite) Mint else Ink) }
                        TextButton({ humanWhite = false }) { Text("Black", color = if (!humanWhite) Mint else Ink) }
                    }
                    if (active == null || active?.result != null) {
                        Text("Difficulty", color = Muted, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (level in Difficulty.entries) {
                                val colors = ButtonDefaults.outlinedButtonColors(
                                    backgroundColor = if (difficulty == level) Mint else Panel,
                                    contentColor = if (difficulty == level) Background else Ink,
                                )
                                OutlinedButton({ difficulty = level }, colors = colors) { Text(level.label) }
                            }
                        }
                    } else {
                        Text("Difficulty · ${active!!.difficulty.label}", color = Muted, fontSize = 13.sp)
                    }
                    if (opponent == CUSTOM) {
                        TextButton(::openTraining) { Text("Custom engine training") }
                    }
                    Button(onClick = {
                        runCatching {
                            save(Game(opponent = opponent, executable = if (opponent == UCI) executable.trim() else "",
                                humanWhite = humanWhite, difficulty = difficulty,
                                humanSource = humanSource.trim().ifBlank { "Human" },
                                datasetUsername = if (opponent == CUSTOM) trainingSettings.datasetUsername else ""))
                        }.onFailure { error = it.message }
                    }, enabled = !savingGame && (active == null || active?.result != null) &&
                        (opponent != UCI || executable.isNotBlank()) && (opponent != CUSTOM || unlocked && !trainingNow),
                        modifier = Modifier.fillMaxWidth()) { Text("New game") }
                    if (active != null && active?.result == null) {
                        TextButton({
                            runCatching {
                                val game = active!!
                                val score = if (game.humanWhite) "0-1" else "1-0"
                                save(game.copy(result = "$score · Resignation"), expected = game)
                            }.onFailure { error = it.message }
                        }, enabled = !thinking && !recordingAttempt && !savingGame) { Text("Resign") }
                    }
                    error?.let {
                        Text(it, color = MaterialTheme.colors.error, fontSize = 12.sp)
                        if (active?.result == null && active?.let { it.positions().last().white != it.humanWhite } == true) {
                            TextButton({ error = null; retry++ }) { Text("Retry engine") }
                        }
                    }
                }
                Column(Modifier.weight(1f).fillMaxWidth().background(Panel, Shape).padding(14.dp)) {
                    Text("Games", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(7.dp))
                    GameList(games, ::openGame)
                }
                if (shown != null) {
                    Text(lastMove?.let { "Last move  ${it}" } ?: "Starting position",
                        color = Muted, fontSize = 12.sp)
                }
            }
        }
    }
    if (promotions.isNotEmpty()) {
        AlertDialog(onDismissRequest = { promotions = emptyList() },
            title = { Text("Promote pawn") },
            buttons = {
                Row(Modifier.padding(10.dp)) {
                    for (move in promotions) {
                        val name = when (move.promotion) {
                            'q' -> "Queen"
                            'r' -> "Rook"
                            'b' -> "Bishop"
                            else -> "Knight"
                        }
                        TextButton({
                            attempt(move)
                        }) { Text(name) }
                    }
                }
            })
    }
}

@Composable
private fun Home(active: Game?, completed: Int, saved: Int, onPlay: () -> Unit, onLibrary: () -> Unit,
                 onAttempts: () -> Unit, onTraining: () -> Unit, onDialogue: () -> Unit, onDisplay: () -> Unit, onQuit: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 34.dp, vertical = 28.dp)) {
        val previewSize = minOf(440.dp, maxWidth * .46f, maxHeight)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(appIcon(), contentDescription = null, modifier = Modifier.size(54.dp))
                    Text("Chess Ception", fontSize = 42.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(active?.let { "In progress · ${it.opponent} · ${it.moves.size} plies" }
                    ?: "Play an engine and use your games to train your own.", color = Muted, fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Button(onPlay, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text(if (active == null) "Set up a new game" else "Resume game")
                }
                OutlinedButton(onLibrary, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text("Game library  ·  $saved")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onAttempts) { Text("Review move attempts") }
                    TextButton(onDialogue) { Text("SCP dialogue") }
                }
                Column(Modifier.fillMaxWidth().background(Panel, Shape).clickable(onClick = onTraining).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Custom engine", fontWeight = FontWeight.Bold)
                        Text("›", color = Mint)
                    }
                    LinearProgressIndicator(progress = (completed.toFloat() / MIN_GAMES).coerceAtMost(1f),
                        modifier = Modifier.fillMaxWidth())
                    Text(if (completed >= MIN_GAMES) "Unlocked · $completed completed reference games"
                        else "$completed of $MIN_GAMES reference games completed", color = Muted, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onDisplay) { Text("Display settings") }
                    TextButton(onQuit) { Text("Quit") }
                }
            }
            val preview = remember(active) { active?.positions()?.last() ?: Position() }
            Board(preview, active?.humanWhite ?: true, null, emptyMap(),
                active?.moves?.lastOrNull(), Modifier.size(previewSize))
        }
    }
}

@Composable
private fun GameList(games: List<Game>, onOpen: (Game) -> Unit,
                     onExport: ((Game) -> Unit)? = null, showExport: Boolean = false) {
    if (games.isEmpty()) Text("Your games will appear here.", color = Muted, fontSize = 13.sp)
    LazyColumn {
        items(games.sortedByDescending(Game::id), key = Game::id) { game ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { onOpen(game) }.padding(vertical = 10.dp)) {
                    val title = if (game.imported) "#${game.id} · ${game.humanSource} vs ${game.opponent}"
                        else "#${game.id} · ${game.opponent} · ${game.difficulty.label}"
                    val status = if (game.imported) {
                        val scope = game.datasetUsername.ifEmpty { "Imported" }
                        "$scope · ${game.result ?: "Unfinished"}"
                    }
                        else game.result ?: "In progress"
                    Text(title, fontSize = 14.sp)
                    Text("$status · ${game.moves.size} plies",
                        fontSize = 12.sp, color = Muted)
                }
                if (showExport) {
                    OutlinedButton({ onExport?.invoke(game) }, enabled = onExport != null) { Text("Export PGN") }
                }
            }
            Divider(color = Muted.copy(alpha = .15f))
        }
    }
}
