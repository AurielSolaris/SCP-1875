package chess

import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal enum class Difficulty(val label: String, val depth: Int, val moveTimeMs: Int, val uciSkill: Int) {
    EASY("Easy", 1, 150, 2),
    STANDARD("Standard", 3, 800, 10),
    HARD("Hard", 4, 2000, 20),
}

internal class Training(games: TrainingGames, onImportedProgress: (Int) -> Unit = {}) : MovePreference {
    constructor(games: List<Game>, datasetUsername: String = "") :
        this(trainingGames(games, TrainingSettings(datasetUsername = datasetUsername)).limitedBy(TrainingSettings()))

    private data class ImportedSide(val white: String, val black: String, val moves: List<Move>, val side: Boolean)

    val model = MoveModel()
    var samples = 0
        private set
    var importedSamples = 0
        private set
    var humanSamples = 0
        private set
    val referenceSamples get() = samples - importedSamples - humanSamples

    init {
        val importedSides = mutableSetOf<ImportedSide>()
        fun includeImportedSide(game: Game, white: Boolean): Boolean {
            val whiteName = normalizedUsername(if (game.humanWhite) game.humanSource else game.opponent)
            val blackName = normalizedUsername(if (game.humanWhite) game.opponent else game.humanSource)
            val player = if (white) whiteName else blackName
            return (game.datasetUsername.isEmpty() || game.datasetUsername == player) &&
                importedSides.add(ImportedSide(whiteName, blackName, game.moves, white))
        }

        games.imported.forEachIndexed { index, game ->
            importedSamples += learn(game, includeImportedSide(game, true), includeImportedSide(game, false))
            onImportedProgress(index + 1)
        }
        for (game in games.human) {
            humanSamples += learn(game, game.humanWhite, !game.humanWhite)
        }
        for (game in games.reference) {
            learn(game, !game.humanWhite, game.humanWhite)
        }
    }

    private fun learn(game: Game, whiteMoves: Boolean, blackMoves: Boolean): Int {
        if (!whiteMoves && !blackMoves) return 0
        var learned = 0
        var position = Position()
        for (move in game.moves) {
            if (if (position.white) whiteMoves else blackMoves) {
                model.observe(position, move)
                learned++
            }
            position = position.play(move)
        }
        samples += learned
        return learned
    }

    override fun bonus(position: Position, move: Move, key: String) = model.bonus(position, move, key)
}

internal object ChessEngine {
    private const val MATE = 100_000
    private val values = mapOf('p' to 100, 'n' to 320, 'b' to 335, 'r' to 500, 'q' to 900)

    fun choose(position: Position, depth: Int, training: MovePreference? = null, rules: RuleSet = StandardRules,
               shouldStop: () -> Boolean = { false }): Move {
        val key = position.key()
        return ordered(position, rules.candidates(position)).maxBy { move ->
            val score = -search(rules.apply(position, move), depth - 1, -MATE, MATE, 1, rules, shouldStop)
            if (abs(score) > MATE / 2) score else score + (training?.bonus(position, move, key) ?: 0)
        }
    }

    private fun search(position: Position, depth: Int, alpha: Int, beta: Int, ply: Int, rules: RuleSet,
                       shouldStop: () -> Boolean): Int {
        if (shouldStop()) throw InterruptedException("Search stopped")
        val moves = rules.candidates(position)
        if (moves.isEmpty()) return if (position.inCheck()) -MATE + ply else 0
        if (position.halfmoves >= 100) return 0
        if (depth == 0) return evaluate(position)
        var best = -MATE
        for (move in ordered(position, moves)) {
            best = maxOf(best, -search(rules.apply(position, move), depth - 1, -beta, -maxOf(alpha, best), ply + 1, rules, shouldStop))
            if (best >= beta) break
        }
        return best
    }

    private fun ordered(position: Position, moves: List<Move>) = moves.sortedByDescending { move ->
        (values[position.board[move.to].lowercaseChar()] ?: 0) * 10 +
            (values[move.promotion] ?: 0) - (values[position.board[move.from].lowercaseChar()] ?: 0)
    }

    private fun evaluate(position: Position): Int {
        var score = 0
        for ((index, piece) in position.board.withIndex()) {
            if (piece == '.') continue
            val side = piece.isUpperCase()
            val rank = if (side) 7 - index / 8 else index / 8
            val center = 14 - abs(2 * (index % 8) - 7) - abs(2 * rank - 7)
            val kind = piece.lowercaseChar()
            val activity = when (kind) {
                'p' -> rank * 7 + center * 2
                'n', 'b' -> center * 6
                'r' -> rank * 2
                'k' -> if (rank == 0 && index % 8 in listOf(1, 2, 6)) 24 else -center * 2
                else -> center
            }
            val value = (values[kind] ?: 0) + activity
            score += if (side == position.white) value else -value
        }
        return score
    }
}

private val SkillOption = Regex(
    """option name Skill Level type spin default -?\d+ min (-?\d+) max (-?\d+)""",
    RegexOption.IGNORE_CASE,
)

internal fun referenceMove(executable: String, moves: List<Move>, position: Position,
                           difficulty: Difficulty = Difficulty.STANDARD): Move {
    val command = if (executable.endsWith(".jar", ignoreCase = true)) {
        listOf(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", executable)
    } else listOf(executable)
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val watchdog = Thread {
        if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly()
    }.apply { isDaemon = true; start() }
    try {
        process.inputStream.bufferedReader().use { input ->
            process.outputStream.bufferedWriter().use { output ->
                fun send(command: String) {
                    output.write(command)
                    output.newLine()
                    output.flush()
                }
                var skill: Int? = null
                fun await(prefix: String): String = input.lineSequence().firstOrNull { line ->
                    if (prefix == "uciok") {
                        val bounds = SkillOption.matchEntire(line.trim())?.groupValues
                        val min = bounds?.get(1)?.toIntOrNull()
                        val max = bounds?.get(2)?.toIntOrNull()
                        if (min != null && max != null && min <= max) skill = difficulty.uciSkill.coerceIn(min, max)
                    }
                    line == prefix || line.startsWith("$prefix ")
                } ?: error("UCI engine stopped or timed out")
                send("uci")
                await("uciok")
                skill?.let { send("setoption name Skill Level value $it") }
                send("isready")
                await("readyok")
                send("position startpos" + if (moves.isEmpty()) "" else " moves " + moves.joinToString(" "))
                send("go movetime ${difficulty.moveTimeMs}")
                val response = await("bestmove").split(Regex("\\s+")).getOrNull(1)
                return position.legalMoves().firstOrNull { it.toString() == response }
                    ?: error("UCI engine returned an illegal move: $response")
            }
        }
    } finally {
        process.destroyForcibly()
        watchdog.join(1000)
    }
}

internal fun detectStockfish(
    searchPath: String = System.getenv("PATH").orEmpty(),
    home: File = File(System.getProperty("user.home")),
    architecture: String = System.getProperty("os.arch"),
    operatingSystem: String = System.getProperty("os.name"),
): String? {
    val executableName = if (operatingSystem.startsWith("Windows", ignoreCase = true)) "stockfish.exe" else "stockfish"
    val pathDirectories = searchPath.split(File.pathSeparator).filter(String::isNotBlank).map(::File)
    val commonDirectories = listOf(File(home, ".local/bin"), File("/usr/local/bin"), File("/usr/games"), File("/usr/bin"))
    (pathDirectories + commonDirectories).asSequence()
        .map { File(it, executableName) }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.let { return it.absolutePath }

    if (operatingSystem != "Linux") return null
    val releaseName = when (architecture.lowercase()) {
        "amd64", "x86_64" -> "stockfish-linux-x86-64-universal"
        "aarch64", "arm64" -> "stockfish-linux-arm64-universal"
        "riscv64" -> "stockfish-linux-riscv64-universal"
        else -> null
    }
    val installs = File(home, ".local/opt").listFiles().orEmpty()
        .filter { it.isDirectory && (it.name == "stockfish" ||
            it.name.startsWith("stockfish-") && it.name.substringAfter("stockfish-").toIntOrNull() != null) }
        .sortedByDescending { it.name.substringAfter("stockfish-").toIntOrNull() ?: Int.MAX_VALUE }
    return installs.asSequence()
        .flatMap { it.walkTopDown().maxDepth(3) }
        .firstOrNull { it.isFile && it.canExecute() && (it.name == releaseName || it.name == executableName) }
        ?.absolutePath
}
