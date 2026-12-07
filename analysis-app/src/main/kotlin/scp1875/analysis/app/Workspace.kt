package scp1875.analysis.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.prefs.Preferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import scp1875.analysis.*
import scp1875.analysis.ai.*
import scp1875.analysis.store.AnalysisHistory
import scp1875.analysis.store.ReviewEntry
import scp1875.analysis.store.PositionEntry

internal class Workspace(private val scope: CoroutineScope) {
    private val folder = Path.of(System.getProperty("user.home"), ".scp-1875-analysis")
    private val engines = StockfishInstallations(folder.resolve("engines"))
    private val preferences by lazy { Preferences.userRoot().node("scp-1875/analysis") }
    private val history by lazy { AnalysisHistory(folder.resolve("history.sqlite")) }
    private var backend: UciAnalysisBackend? = null
    private var activePath: Path? = null
    private var job: Job? = null
    private var reviewId: UUID? = null
    var enginePath by mutableStateOf("")
    var status by mutableStateOf("Looking for Stockfish…")
    var engineName by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var position by mutableStateOf<PositionAnalysisResult?>(null)
        private set
    var game by mutableStateOf<GameAnalysisResult?>(null)
        private set
    var original by mutableStateOf("")
    var entries by mutableStateOf(emptyList<ReviewEntry>())
        private set
    var savedPositions by mutableStateOf(emptyList<PositionEntry>())
        private set
    var managed by mutableStateOf(emptyList<ManagedStockfish>())
        private set
    var explainedPly by mutableStateOf<ReviewedPly?>(null)
        private set
    var explanations by mutableStateOf(emptyList<String>())
        private set

    fun initialize() = task("Looking for Stockfish…") {
        val found = withContext(Dispatchers.IO) {
            val saved = preferences.get("engine", "").takeIf(String::isNotBlank)?.let(Path::of)
            saved?.let(engines::discover) ?: engines.discover()
        }
        enginePath = found?.toString().orEmpty()
        refresh()
        if (found == null) "Select an engine or install Stockfish." else "Engine found."
    }

    fun discover() = task("Looking for Stockfish…") {
        val found = withContext(Dispatchers.IO) { engines.discover() }
        if (found != null) enginePath = found.toString()
        if (found == null) "No Stockfish installation found." else "Stockfish found."
    }

    fun install() = task("Downloading and verifying the official Stockfish release…") {
        val installed = engines.installLatest()
        enginePath = installed.executable.toString()
        refresh()
        "Stockfish ${installed.version} installed."
    }

    fun remove(version: String) = task("Removing the managed engine…") {
        val installed = managed.single { it.version == version }
        if (activePath == installed.executable) {
            withContext(Dispatchers.IO) { backend?.close() }
            backend = null
            activePath = null
            engineName = null
        }
        withContext(Dispatchers.IO) { engines.remove(version) }
        if (enginePath == installed.executable.toString()) enginePath = ""
        refresh()
        "Removed Stockfish $version."
    }

    fun import(path: Path) = task("Reading PGN…") {
        original = withContext(Dispatchers.IO) { readAnalysisInput(path) }
        "PGN loaded."
    }

    fun analyse(request: PositionAnalysisRequest) = task("Analysing position…") {
        val result = ChessAnalysis(connection()).analysePosition(request)
        position = result
        game = null
        reviewId = null
        if (result.bestMove != null || result.terminal != null) {
            withContext(Dispatchers.IO) { history.savePosition(result) }
            refreshPositions()
        }
        if (result.stopped) "Search stopped." else "Position analysed."
    }

    fun review(request: GameAnalysisRequest, resume: Boolean = false) = task("Analysing game…") {
        val existing = game.takeIf { resume }
        val id = reviewId?.takeIf { resume } ?: UUID.randomUUID()
        val analysis = ChessAnalysis(connection())
        position = null
        if (!resume) game = null
        reviewId = id
        var checkpoint = existing
        try {
            val completed = analysis.analyseGame(request, existing) {
                game = it
                checkpoint = it
                status = "Analysed ${it.plies.size} of ${it.mainLine.size} plies."
                if (it.plies.size % 4 == 0) withContext(Dispatchers.IO) { history.save(id, it) }
            }
            game = completed
            checkpoint = completed
            "Game analysis complete."
        } finally {
            checkpoint?.let { snapshot ->
                withContext(Dispatchers.IO + NonCancellable) { history.save(id, snapshot) }
                withContext(NonCancellable) { refresh() }
            }
        }
    }

    fun load(id: UUID) = task("Opening saved review…") {
        val result = withContext(Dispatchers.IO) { history.load(id) } ?: error("This review no longer exists.")
        game = result
        position = null
        reviewId = id
        original = result.request.pgn
        "Saved review opened."
    }

    fun loadPosition(id: UUID) = task("Opening saved position…") {
        position = withContext(Dispatchers.IO) { history.loadPosition(id) } ?: error("This position no longer exists.")
        game = null
        reviewId = null
        "Saved position opened."
    }

    fun stop() {
        scope.launch { backend?.stopAnalysis() }
    }

    fun cancel() { job?.cancel() }

    fun explain(ply: ReviewedPly, provider: AiProvider, model: String, enteredKey: String, url: String) =
        task("Streaming verified explanation…") {
            val key = enteredKey.ifBlank { System.getenv(provider.keyVariable).orEmpty() }.ifBlank { null }
            val client = StreamingText(provider, model, key, url)
            explainedPly = ply
            explanations = emptyList()
            streamExplanation(ply.explanationFacts()) { system, message -> client.stream(system, message) }
                .collect { sentence -> explanations = explanations + sentence }
            "Explanation ready."
        }

    fun explainNative(ply: ReviewedPly, executable: String, model: String) = task("Running native model…") {
        val client = NativeText(Path.of(executable), Path.of(model))
        explainedPly = ply
        explanations = emptyList()
        streamExplanation(ply.explanationFacts(), client::generate).collect { sentence -> explanations = explanations + sentence }
        "Explanation ready."
    }

    fun save(path: Path, kind: String, replace: Boolean) = task("Exporting…") {
        val review = game
        val current = position
        withContext(Dispatchers.IO) {
            val text = when (kind) {
                "json" -> if (review != null) AnalysisJson.game(review) else AnalysisJson.position(requireNotNull(current))
                "pgn" -> requireNotNull(review).annotatedPgn()
                "txt" -> requireNotNull(review).textReport()
                "svg" -> requireNotNull(review).svgGraph()
                "original" -> requireNotNull(review).request.pgn
                else -> error("Unknown report format.")
            }
            chess.writeExportFile(path, replace) { Files.writeString(it, text) }
        }
        "Saved ${path.fileName}."
    }

    fun close() {
        job?.cancel()
        val current = backend
        if (current != null) Thread(current::close, "analysis-close").start()
    }

    private suspend fun refresh() {
        val (reviews, packages) = withContext(Dispatchers.IO) { history.list() to engines.installed() }
        entries = reviews
        managed = packages
        refreshPositions()
    }

    private suspend fun refreshPositions() {
        savedPositions = withContext(Dispatchers.IO) { history.listPositions() }
    }

    private suspend fun connection(): UciAnalysisBackend {
        require(enginePath.isNotBlank()) { "Choose a UCI engine first." }
        val chosen = Path.of(enginePath.trim()).toAbsolutePath().normalize()
        if (backend == null || chosen != activePath) {
            withContext(Dispatchers.IO) { backend?.close() }
            backend = UciAnalysisBackend(chosen)
            activePath = chosen
        }
        val current = checkNotNull(backend)
        engineName = current.capabilities().name
        withContext(Dispatchers.IO) { runCatching { preferences.put("engine", chosen.toString()) } }
        return current
    }

    private fun task(message: String, operation: suspend () -> String) {
        if (busy) return
        busy = true
        status = message
        job = scope.launch {
            try { status = operation() }
            catch (cancelled: CancellationException) { status = "Cancelled. Completed plies are available."; throw cancelled }
            catch (failure: Exception) { status = failure.message ?: "Analysis failed." }
            finally { busy = false }
        }
    }
}
